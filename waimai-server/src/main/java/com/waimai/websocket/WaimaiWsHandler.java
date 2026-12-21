package com.waimai.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.service.OrderService;
import com.waimai.service.TrackService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WebSocket 消息协议：
 * 客户端→服务端: PING / SUBSCRIBE_ORDER / UNSUBSCRIBE_ORDER / LOCATION_REPORT(骑手)
 * 服务端→客户端: PONG / ORDER_STATUS / NEW_ORDER / RIDER_LOCATION / NOTIFICATION / ERROR
 */
@Slf4j
@Component
public class WaimaiWsHandler extends TextWebSocketHandler {

    private static final ObjectMapper STATIC_MAPPER = new ObjectMapper();
    private static volatile WsPusher activeWsPusher;

    private final ObjectMapper mapper = new ObjectMapper();
    private final TrackService trackService;
    private final OrderService orderService;
    private final WsPusher wsPusher;

    public WaimaiWsHandler(TrackService trackService, OrderService orderService, WsPusher wsPusher) {
        this.trackService = trackService;
        this.orderService = orderService;
        this.wsPusher = wsPusher;
        activeWsPusher = wsPusher;
    }

    // userId -> session（一个用户一处登录，重复登录顶号）
    public static final Map<Long, WebSocketSession> USER_SESSIONS = new ConcurrentHashMap<>();
    // orderId -> 订阅该订单骑手位置的用户集合
    public static final Map<Long, java.util.Set<Long>> ORDER_SUBSCRIBERS = new ConcurrentHashMap<>();

    /**
     * 主动踢出指定用户的在线 WebSocket 会话（如账号被管理员封禁时立即切断实时推送与上行）：
     * 1) 先下发 FORCE_LOGOUT 消息帧通知前端立即清空登录态并跳回登录页；
     * 2) 清理订单订阅与 WsPusher 观察者登记，避免提前 remove 导致 afterConnectionClosed 漏清；
     * 3) 以 POLICY_VIOLATION (1008 / "account banned") 关闭连接兜底。
     */
    public static void kickUser(Long userId, String reason) {
        if (userId == null) return;
        WebSocketSession s = USER_SESSIONS.remove(userId);
        ORDER_SUBSCRIBERS.forEach((orderId, set) -> {
            set.remove(userId);
            if (set.isEmpty()) ORDER_SUBSCRIBERS.remove(orderId, set);
        });
        WsPusher pusher = activeWsPusher;
        if (pusher != null) {
            try {
                pusher.unwatchAll(userId);
            } catch (Exception ignored) { }
        }
        if (s != null && s.isOpen()) {
            String msgText = (reason == null || reason.isBlank()) ? "账号已被管理员封禁" : reason;
            try {
                synchronized (s) {
                    if (s.isOpen()) {
                        s.sendMessage(new TextMessage(STATIC_MAPPER.writeValueAsString(
                                Map.of("type", "FORCE_LOGOUT", "reason", msgText))));
                    }
                }
            } catch (Exception ignored) { }
            try {
                s.close(CloseStatus.POLICY_VIOLATION.withReason("account banned"));
            } catch (Exception ignored) { }
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Long userId = (Long) session.getAttributes().get("userId");
        WebSocketSession old = USER_SESSIONS.put(userId, session);
        if (old != null && old.isOpen()) {
            try { old.close(CloseStatus.POLICY_VIOLATION); } catch (Exception ignored) { }
        }
        log.info("ws connected: userId={}", userId);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        Long userId = (Long) session.getAttributes().get("userId");
        JsonNode node;
        try {
            node = mapper.readTree(message.getPayload());
        } catch (Exception e) {
            send(session, Map.of("type", "ERROR", "msg", "消息格式错误"));
            return;
        }
        String type = node.path("type").asText("");
        switch (type) {
            case "PING" -> send(session, Map.of("type", "PONG"));
            case "SUBSCRIBE_ORDER" -> {
                long orderId = node.path("orderId").asLong();
                // 归属校验：不给「登录就能订阅任意订单」留口子，
                // 否则任何账号都能收到别人订单的骑手实时坐标（隐私 + 越权）。
                if (!orderService.canTrack(userId, orderId)) {
                    send(session, Map.of("type", "ERROR", "msg", "无权查看该订单"));
                    return;
                }
                ORDER_SUBSCRIBERS.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(userId);
            }
            case "UNSUBSCRIBE_ORDER" -> {
                long orderId = node.path("orderId").asLong();
                java.util.Set<Long> set = ORDER_SUBSCRIBERS.get(orderId);
                if (set != null) {
                    set.remove(userId);
                    // 清掉空集合：订单 id 单调递增，不删就是无上限的 key 泄漏
                    if (set.isEmpty()) ORDER_SUBSCRIBERS.remove(orderId, set);
                }
            }
            case "LOCATION_REPORT" -> {
                // 仅允许骑手角色上报位置，避免普通用户借 canTrack 向骑手轨迹注入假坐标
                String role = (String) session.getAttributes().get("role");
                if (!"RIDER".equals(role)) {
                    send(session, Map.of("type", "ERROR", "msg", "仅骑手允许上报实时位置"));
                    return;
                }
                JsonNode lngNode = node.get("lng");
                JsonNode latNode = node.get("lat");
                if (lngNode == null || latNode == null || !lngNode.isNumber() || !latNode.isNumber()) {
                    send(session, Map.of("type", "ERROR", "msg", "定位坐标格式非法"));
                    return;
                }
                double lng = lngNode.asDouble();
                double lat = latNode.asDouble();
                if (!Double.isFinite(lng) || !Double.isFinite(lat)
                        || lng < -180.0 || lng > 180.0
                        || lat < -90.0 || lat > 90.0
                        || (Math.abs(lng) < 1e-6 && Math.abs(lat) < 1e-6)) {
                    send(session, Map.of("type", "ERROR", "msg", "定位坐标超出合法范围"));
                    return;
                }
                long rawOrderId = node.path("orderId").asLong(0);
                Long orderId = rawOrderId > 0 ? rawOrderId : null;
                // 带有效 orderId 时校验归属；大厅未接单（orderId==null）放行上报自身位置
                if (orderId != null && !orderService.canTrack(userId, orderId)) {
                    send(session, Map.of("type", "ERROR", "msg", "无权上报该订单位置"));
                    return;
                }
                trackService.report(userId, lng, lat, orderId);
            }
            default -> send(session, Map.of("type", "ERROR", "msg", "未知消息类型: " + type));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Long userId = (Long) session.getAttributes().get("userId");
        if (userId != null && USER_SESSIONS.get(userId) == session) {
            USER_SESSIONS.remove(userId);
            // 顺带清掉退订后变空的集合。原来只 remove(userId) 不删 key，
            // 而每次断开都要遍历所有订阅过的订单 —— 演示一天下来会明显变慢。
            ORDER_SUBSCRIBERS.forEach((orderId, set) -> {
                set.remove(userId);
                if (set.isEmpty()) ORDER_SUBSCRIBERS.remove(orderId, set);
            });
            wsPusher.unwatchAll(userId);
        }
        log.info("ws closed: userId={}, status={}", userId, status);
    }

    private void send(WebSocketSession session, Object payload) {
        try {
            synchronized (session) {
                if (session.isOpen()) session.sendMessage(new TextMessage(mapper.writeValueAsString(payload)));
            }
        } catch (Exception e) {
            log.warn("ws send fail: {}", e.getMessage());
        }
    }
}
