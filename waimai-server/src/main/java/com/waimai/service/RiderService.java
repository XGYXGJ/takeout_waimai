package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.client.AmapClient;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.GeoUtil;
import com.waimai.common.util.JsonUtil;
import com.waimai.entity.Merchant;
import com.waimai.entity.OrderItem;
import com.waimai.entity.Orders;
import com.waimai.entity.Rider;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.OrderItemMapper;
import com.waimai.mapper.OrdersMapper;
import com.waimai.mapper.RiderMapper;
import com.waimai.websocket.WaimaiWsHandler;
import com.waimai.websocket.WsPusher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 骑手端（L1~L3 弹性）：抢单大厅、我的配送、骑手身份解析、位置上报。
 * 骑手端是可裁剪模块：L1 只做抢单+状态确认，L2 加地图，L3 加实时定位。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RiderService {

    private final RiderMapper riderMapper;
    private final OrdersMapper ordersMapper;
    private final OrderItemMapper orderItemMapper;
    private final MerchantMapper merchantMapper;
    private final TrackService trackService;
    private final OrderService orderService;
    private final WsPusher wsPusher;
    private final AmapClient amapClient;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final AsyncTaskExecutor applicationTaskExecutor;

    /** rider.work_status：0 休息 / 1 空闲 / 2 配送中 */
    public static final int WORK_REST = 0;
    public static final int WORK_IDLE = 1;
    public static final int WORK_BUSY = 2;

    /** 抢单大厅最大接单半径（km）：骑手已上报定位时过滤掉超距/跨城订单，避免阳江骑手刷到广州/北京单 */
    public static final double MAX_GRAB_RADIUS_KM = 15.0;

    /** 单骑手同时允许的最大在途单数上限（默认 5 单，可通过 sys_config rider.max_in_flight_orders 调整） */
    public static final int DEFAULT_MAX_IN_FLIGHT_ORDERS = 5;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SysConfigService sysConfigService;

    /** 根据登录 userId 获取 rider 表主键 id */
    public Long riderIdOf(Long userId) {
        Rider r = riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", userId));
        if (r == null) throw new BizException(ResultCode.FORBIDDEN, "当前账号不是骑手");
        return r.getId();
    }

    public Rider riderOf(Long userId) {
        Rider r = riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", userId));
        if (r == null) throw new BizException(ResultCode.FORBIDDEN, "当前账号不是骑手");
        return r;
    }

    /**
     * 抢单大厅：待接订单（已接单/待取餐状态且无骑手）。
     *
     * <p>排序：优先按「骑手当前位置 → 商家」的直线距离由近到远；骑手从未上报过位置时
     * 退回按下单时间倒序（距离为 null 的排在有距离的之后，不会因为没定位就看不到单）。
     */
    public List<Map<String, Object>> grabHall(Long userId) {
        Rider r = riderOf(userId);
        if (r.getAuditStatus() == null || r.getAuditStatus() != 1) {
            throw new BizException(ResultCode.FORBIDDEN, "骑手资质尚未审核通过，暂不可进入抢单大厅");
        }
        List<Orders> list = ordersMapper.selectList(new QueryWrapper<Orders>()
                .isNull("rider_id")
                .in("status", "ACCEPTED", "WAITING_PICKUP")
                .orderByDesc("created_at").last("limit 200"));
        // 抢单大厅隐藏客户隐私（姓名、手机号、详细地址），仅展示同城/附近（<=15km）商家信息、距离、配送费与备注
        return brief(list, riderPoint(userId), false);
    }

    /** 我的进行中配送订单（含商家备餐中、待取餐与配送中，已送达归入历史订单） */
    public List<Map<String, Object>> myDeliveries(Long riderId) {
        return deliveries(riderId, List.of("ACCEPTED", "WAITING_PICKUP", "DELIVERING"));
    }

    /**
     * 历史订单：只含已送达。
     *
     * <p>原先「进行中」和「历史」都调 myDeliveries（状态集合含 DELIVERED），
     * 两个 tab 渲染出完全相同的内容 —— 在途单出现在历史里、已送达单出现在进行中里。
     */
    public List<Map<String, Object>> myHistory(Long riderId) {
        return deliveries(riderId, List.of("DELIVERED"), false);
    }

    private List<Map<String, Object>> deliveries(Long riderId, List<String> statuses) {
        return deliveries(riderId, statuses, true);
    }

    private List<Map<String, Object>> deliveries(Long riderId, List<String> statuses, boolean needLiveOrigin) {
        List<Orders> list = ordersMapper.selectList(new QueryWrapper<Orders>()
                .eq("rider_id", riderId)
                .in("status", statuses)
                .orderByDesc("updated_at").last("limit 50"));
        double[] origin = needLiveOrigin ? riderPointByRiderId(riderId) : null;
        return brief(list, origin, true);
    }

    /**
     * 骑手位置上报（HTTP 通道，与 WS 共用 TrackService）。
     *
     * <p>orderId 可空（大厅里还没接单时也要能上报自己的位置）。带了 orderId 就必须校验
     * 归属 —— 否则任何骑手都能把坐标写到别人订单的追踪视图里。
     */
    public void reportLocation(Long userId, double lng, double lat, Long orderId) {
        if (!TrackService.isValidCoord(lng, lat)) {
            throw new BizException(ResultCode.PARAM_ERROR, "定位坐标非法");
        }
        Rider r = riderOf(userId);
        if (!Integer.valueOf(1).equals(r.getAuditStatus())) {
            throw new BizException(ResultCode.FORBIDDEN, "骑手资质尚未审核通过，暂不可上报定位");
        }
        if (orderId != null && !orderService.canTrack(userId, orderId)) {
            throw new BizException(ResultCode.FORBIDDEN, "无权上报该订单位置");
        }
        trackService.report(userId, lng, lat, orderId);
    }

    /**
     * 接单：登记商家为位置观察者，立刻推一次当前位置。
     *
     * <p>{@code work_status} 由 {@link #refreshWorkStatus} 按「手上有几个在途单」重算，
     * 而不是在这里硬编码 —— 硬编码会在「同时接两单、送完其中一单」时误判为空闲。
     * <p>加事务并 {@code FOR UPDATE} 锁定骑手行，串行化同一骑手的并发抢单，防止突破 {@code max_in_flight_orders} 上限。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void grab(Long userId, Long orderId) {
        Rider r = riderOf(userId);
        Long riderId = r.getId();
        Rider locked = riderMapper.selectOne(new QueryWrapper<Rider>()
                .eq("id", riderId)
                .last("FOR UPDATE"));
        if (locked != null) {
            r = locked;
        }
        if (r.getAuditStatus() == null || r.getAuditStatus() != 1) {
            throw new BizException(ResultCode.FORBIDDEN, "骑手资质尚未审核通过，暂不可抢单");
        }
        if (r.getWorkStatus() == null || r.getWorkStatus() == WORK_REST) {
            throw new BizException(ResultCode.FORBIDDEN, "当前处于休息状态，请先上线后再抢单");
        }
        int maxInFlight = sysConfigService == null
                ? DEFAULT_MAX_IN_FLIGHT_ORDERS
                : Math.max(1, sysConfigService.getInt("rider.max_in_flight_orders", DEFAULT_MAX_IN_FLIGHT_ORDERS));
        Long inFlightCount = ordersMapper.selectCount(new QueryWrapper<Orders>()
                .eq("rider_id", riderId)
                .in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING"));
        if (inFlightCount != null && inFlightCount >= maxInFlight) {
            throw new BizException(ResultCode.GRAB_FAILED,
                    "当前同时配送单量已达上限（" + maxInFlight + " 单），请先完成手头订单");
        }
        Orders preOrder = ordersMapper.selectById(orderId);
        if (preOrder != null && preOrder.getMerchantId() != null) {
            Merchant preMerchant = merchantMapper.selectById(preOrder.getMerchantId());
            double[] origin = riderPointByRiderId(riderId);
            if (origin != null && preMerchant != null && preMerchant.getLng() != null && preMerchant.getLat() != null) {
                double km = GeoUtil.distanceKm(origin[0], origin[1],
                        preMerchant.getLng().doubleValue(), preMerchant.getLat().doubleValue());
                if (km > MAX_GRAB_RADIUS_KM) {
                    throw new BizException(ResultCode.PARAM_ERROR,
                            String.format("超出接单范围（距商家 %.1fkm，上限 %.0fkm），无法跨区抢单", km, MAX_GRAB_RADIUS_KM));
                }
            }
        }
        orderService.grabOrder(orderId, riderId);
        refreshWorkStatus(riderId);
        // 商家从此也能看到骑手位置（接单即登记，之后每次广播都会推给它）
        Orders order = ordersMapper.selectById(orderId);
        Long merchantUserId = null;
        if (order != null && order.getMerchantId() != null) {
            Merchant merchant = merchantMapper.selectById(order.getMerchantId());
            if (merchant != null && merchant.getUserId() != null) {
                merchantUserId = merchant.getUserId();
            }
        }
        final Long watchMerchantUserId = merchantUserId;
        final Orders orderForRoute = order;
        final Long orderIdForRoute = orderId;
        Runnable afterCommitAction = () -> {
            if (watchMerchantUserId != null) {
                wsPusher.watchRiderLocation(orderIdForRoute, watchMerchantUserId);
            }
            announceLocation(userId, orderIdForRoute);
            // 异步规划骑行路线（商家→收货地址），交由 Spring 托管线程池执行，结果缓存 Redis 供前端模拟骑行使用
            applicationTaskExecutor.execute(() -> planRouteAsync(orderIdForRoute, orderForRoute));
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            afterCommitAction.run();
                        }
                    });
        } else {
            afterCommitAction.run();
        }
    }

    /** Redis key 格式：delivery:route:{orderId}，TTL 4 小时 */
    public static final String ROUTE_KEY_PREFIX = "delivery:route:";

    /**
     * 异步调用高德骑行路径规划并将路线点存入 Redis。
     * 由 grab() 提交给 applicationTaskExecutor 异步执行，完全降级安全。
     */
    public void planRouteAsync(Long orderId, Orders order) {
        if (order == null) return;
        try {
            // 商家坐标（起点）
            Merchant merchant = merchantMapper.selectById(order.getMerchantId());
            if (merchant == null || merchant.getLng() == null || merchant.getLat() == null) return;
            // 收货地址坐标（终点）：从 addressSnapshot JSON 中取 lng/lat
            double toLng, toLat;
            String snap = order.getAddressSnapshot();
            if (snap != null && !snap.isBlank()) {
                JsonNode node = objectMapper.readTree(snap);
                JsonNode lngNode = node.get("lng");
                JsonNode latNode = node.get("lat");
                if (lngNode != null && latNode != null && !lngNode.isNull() && !latNode.isNull()) {
                    toLng = lngNode.asDouble();
                    toLat = latNode.asDouble();
                } else {
                    // 快照无坐标，降级地理编码
                    String detail = node.path("detail").asText("");
                    if (detail.isBlank()) return;
                    double[] dest = amapClient.geocode(detail);
                    if (dest == null) return;
                    toLng = dest[0]; toLat = dest[1];
                }
            } else {
                return;
            }
            double fromLng = merchant.getLng().doubleValue();
            double fromLat = merchant.getLat().doubleValue();
            List<double[]> points = amapClient.bikingRoute(fromLng, fromLat, toLng, toLat);
            if (points.isEmpty()) return;
            String json = objectMapper.writeValueAsString(points);
            if (redis != null && !com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
                redis.opsForValue().set(ROUTE_KEY_PREFIX + orderId, json, 4, TimeUnit.HOURS);
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            }
            log.info("[Route] 路线规划成功 orderId={} points={}", orderId, points.size());
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("[Route] 路线规划失败 orderId={}: {}", orderId, e.getMessage());
        }
    }

    /** 取餐：先原子校验并推进订单状态，成功后再归档轨迹（TrackService 按 acceptTime 裁剪，不会因 pickupTime 过滤取餐前轨迹） */
    public void pickup(Long userId, Long orderId) {
        Long riderId = riderIdOf(userId);
        Orders order = ordersMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getRiderId(), riderId)) {
            throw new BizException(ResultCode.FORBIDDEN, "无权操作该订单");
        }
        if (!"ACCEPTED".equals(order.getStatus()) && !"WAITING_PICKUP".equals(order.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更，无法取餐");
        }
        orderService.pickup(orderId, riderId);
        trackService.archive(riderId, orderId);
        refreshWorkStatus(riderId);
        announceLocation(userId, orderId);
    }

    /** 送达：归档完整轨迹并先广播最终位置，最后再释放该订单的位置观察登记 */
    public void deliver(Long userId, Long orderId) {
        Long riderId = riderIdOf(userId);
        orderService.deliver(orderId, riderId);
        refreshWorkStatus(riderId);
        trackService.archive(riderId, orderId);
        announceLocation(userId, orderId);
        wsPusher.unwatchOrder(orderId);
    }

    /**
     * 按「在途订单数」重算 work_status：0 休息 / 1 空闲 / 2 配送中。
     *
     * <p>不能只按最后一次动作硬编码：骑手可能同时接了多单，送完一单并不代表他空闲了。
     * 管理端「骑手上线 / 空闲 / 配送中」三个数都依赖这个字段准确。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;

    private void refreshWorkStatus(Long riderId) {
        Long inFlight = ordersMapper.selectCount(new QueryWrapper<Orders>()
                .eq("rider_id", riderId)
                .in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING"));
        int target = inFlight != null && inFlight > 0 ? WORK_BUSY : WORK_IDLE;
        // 仅更新 work_status 单列，避免并发覆盖 deliver() 累加的 today_orders 或管理端修改的 audit_status
        riderMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Rider>()
                .set("work_status", target)
                .eq("id", riderId));
        if (hotCache != null) {
            hotCache.evictPrefixAfterCommit("admin:dashboard", "admin:riders:");
        }
    }

    /**
     * 立刻把骑手当前位置推给订阅该订单的用户 + 该订单的商家。
     *
     * <p>取餐 / 送达这两个节点要求「状态一变，位置立刻更新」，所以这里主动推一次；
     * 骑行过程中的 5 分钟节流广播由 {@code ScheduleJobs.broadcastRiderLocations()} 负责。
     */
    private void announceLocation(Long userId, Long orderId) {
        Map<String, Object> loc = trackService.latest(riderIdOf(userId));
        if (loc == null) return;
        Object lng = loc.get("lng");
        Object lat = loc.get("lat");
        if (lng == null || lat == null) return;
        try {
            wsPusher.pushRiderLocation(orderId,
                    Double.parseDouble(String.valueOf(lng)),
                    Double.parseDouble(String.valueOf(lat)));
        } catch (NumberFormatException e) {
            log.warn("[骑手端] 位置广播跳过，无法解析：{}", loc);
        }
    }

    /**
     * 骑手身份信息（附带派生统计：在线数、今日单数）。
     *
     * <p>{@code online} 用 WS 在线 + 在途订单数派生，而不是直接读 work_status：
     * 自助注册的骑手 work_status 停在默认值 0（「休息」），若把「上线」等同于
     * {@code work_status >= 1}，这类骑手会永远不计入，管理端那个数又变成死的。
     */
    public Map<String, Object> riderProfile(Long userId) {
        Long riderId = riderIdOf(userId);
        Rider r = riderOf(userId);
        Long inFlight = ordersMapper.selectCount(new QueryWrapper<Orders>()
                .eq("rider_id", riderId)
                .in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING"));
        Long today = ordersMapper.selectCount(new QueryWrapper<Orders>()
                .eq("rider_id", riderId)
                .in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING", "DELIVERED")
                .ge("created_at", LocalDate.now().atStartOfDay()));
        boolean wsOnline = WaimaiWsHandler.isUserOnline(userId);

        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", r.getId());
        vo.put("userId", r.getUserId());
        vo.put("realName", r.getRealName());
        vo.put("phone", r.getPhone());
        vo.put("vehicle", r.getVehicle());
        vo.put("auditStatus", r.getAuditStatus());
        vo.put("workStatus", r.getWorkStatus());
        vo.put("todayOrders", today == null ? 0 : today.intValue());
        vo.put("inFlightOrders", inFlight == null ? 0 : inFlight.intValue());
        vo.put("wsOnline", wsOnline);
        // 上线接单状态仅由 work_status（1 空闲 / 2 配送中）或存在在途订单决定，
        // 不能混入 wsOnline（只要打开页面 WebSocket 就连着，否则会导致前端开关永远锁死在 true）
        vo.put("online", (r.getWorkStatus() != null && r.getWorkStatus() >= WORK_IDLE)
                || (inFlight != null && inFlight > 0));
        vo.put("createdAt", r.getCreatedAt());
        return vo;
    }

    /** 上下班切换：休息(0) ⇄ 空闲(1)。加行锁串行化与 grab() 的并发，在途有单时不允许切到休息 */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void setOnline(Long userId, boolean online) {
        Long riderId = riderIdOf(userId);
        Rider r = riderMapper.selectOne(new QueryWrapper<Rider>()
                .eq("id", riderId)
                .last("FOR UPDATE"));
        if (r == null) r = riderMapper.selectById(riderId);
        if (r == null) throw new BizException(ResultCode.FORBIDDEN, "当前账号不是骑手");
        if (online && (r.getAuditStatus() == null || r.getAuditStatus() != 1)) {
            throw new BizException(ResultCode.FORBIDDEN, "骑手资质尚未审核通过，暂不可上线接单");
        }
        Long inFlight = ordersMapper.selectCount(new QueryWrapper<Orders>()
                .eq("rider_id", riderId)
                .in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING"));
        int targetStatus;
        if (!online) {
            if (inFlight != null && inFlight > 0) {
                throw new BizException("还有 " + inFlight + " 单在配送中，请先完成再下线");
            }
            targetStatus = WORK_REST;
        } else {
            targetStatus = (inFlight != null && inFlight > 0) ? WORK_BUSY : WORK_IDLE;
        }
        riderMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Rider>()
                .set("work_status", targetStatus)
                .eq("id", riderId));
        if (hotCache != null) {
            hotCache.evictPrefixAfterCommit("admin:dashboard", "admin:riders:");
        }
    }

    /**
     * 组装骑手端订单卡片。
     *
     * @param origin              骑手最近一次上报的位置 {@code [lng, lat]}；null 表示没有定位
     * @param includeCustomerInfo 是否返回客户隐私信息（接单后为 true，抢单大厅为 false）
     */
    private List<Map<String, Object>> brief(List<Orders> list, double[] origin, boolean includeCustomerInfo) {
        if (list.isEmpty()) return List.of();

        // 商家信息一次性 selectBatchIds 批量取，消除逐单 selectById 的 N+1
        Set<Long> merchantIds = list.stream()
                .map(Orders::getMerchantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Merchant> merchants = merchantIds.isEmpty() ? Collections.emptyMap()
                : merchantMapper.selectBatchIds(merchantIds).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(Merchant::getId, Function.identity(), (a, b) -> a));

        // 批量取商品件数与首个商品名称摘要
        List<Long> orderIds = list.stream().map(Orders::getId).toList();
        Map<Long, Integer> qtyMap = new LinkedHashMap<>();
        Map<Long, String> firstItemMap = new LinkedHashMap<>();
        for (OrderItem oi : orderItemMapper.selectList(
                new QueryWrapper<OrderItem>().in("order_id", orderIds).orderByAsc("id"))) {
            qtyMap.merge(oi.getOrderId(), oi.getQuantity() == null ? 1 : oi.getQuantity(), Integer::sum);
            firstItemMap.putIfAbsent(oi.getOrderId(), oi.getDishName());
        }

        List<Map<String, Object>> out = new ArrayList<>(list.size());
        for (Orders o : list) {
            Map<String, Object> card = briefOne(o, merchants.get(o.getMerchantId()), origin, includeCustomerInfo,
                    qtyMap.getOrDefault(o.getId(), 0), firstItemMap.get(o.getId()));
            // 抢单大厅在骑手已有定位时，过滤掉取餐距离超过 MAX_GRAB_RADIUS_KM 的跨城/超距单
            if (!includeCustomerInfo && origin != null) {
                Object pd = card.get("pickupDistanceKm");
                if (pd instanceof BigDecimal bd && bd.doubleValue() > MAX_GRAB_RADIUS_KM) {
                    continue;
                }
            }
            out.add(card);
        }
        if (!includeCustomerInfo) {
            Comparator<Map<String, Object>> byDistance = Comparator
                    .comparing((Map<String, Object> m) -> m.get("pickupDistanceKm") == null ? 1 : 0)
                    .thenComparing(m -> (BigDecimal) m.get("pickupDistanceKm"),
                            Comparator.nullsLast(Comparator.naturalOrder()));
            out.sort(byDistance);
        }
        return out;
    }

    private Map<String, Object> briefOne(Orders o, Merchant m, double[] origin, boolean includeCustomerInfo,
                                         int itemCount, String firstDishName) {
        Map<String, Object> addr = parseAddress(o.getAddressSnapshot());
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("orderId", o.getId());
        vo.put("orderNo", o.getOrderNo());
        vo.put("status", o.getStatus());

        vo.put("merchantId", o.getMerchantId());
        vo.put("merchantName", m == null ? "" : nullToEmpty(m.getShopName()));
        vo.put("merchantAddress", m == null ? "" : nullToEmpty(m.getAddress()));
        vo.put("merchantLng", m == null ? null : m.getLng());
        vo.put("merchantLat", m == null ? null : m.getLat());
        if (includeCustomerInfo) {
            vo.put("merchantPhone", m == null ? "" : nullToEmpty(m.getPhone()));
            // 地址快照是下单时写下的 JSON 文本，拆成结构化字段给前端直接展示（不要把原文丢给前端）
            vo.put("contact", str(addr.get("contact")));
            vo.put("phone", str(addr.get("phone")));
            vo.put("addressText", str(addr.get("detail")));
            vo.put("lng", addr.get("lng"));
            vo.put("lat", addr.get("lat"));
        }

        vo.put("remark", nullToEmpty(o.getRemark()));
        vo.put("itemCount", itemCount);
        vo.put("itemsSummary", firstDishName == null ? "" : (itemCount > 1 ? firstDishName + " 等 " + itemCount + " 件" : firstDishName));

        vo.put("payAmount", o.getPayAmount());
        vo.put("deliveryFee", o.getDeliveryFee());   // 该单配送费（用户实付的那部分）
        vo.put("riderIncome", o.getRiderIncome());   // 该单骑手实收 = 配送费 × (1 − 骑手抽成)
        BigDecimal deliveryKm = o.getDistanceKm();
        // 仅待接单/待取餐阶段使用实时定位计算到店距离；已取餐/已送达订单直接使用落库配送里程，避免里程随实时位置漂移
        boolean beforePickup = "ACCEPTED".equals(o.getStatus()) || "WAITING_PICKUP".equals(o.getStatus());
        BigDecimal pickupKm = beforePickup ? pickupDistance(origin, m) : null;
        BigDecimal totalKm;
        if (pickupKm != null && deliveryKm != null) {
            totalKm = pickupKm.add(deliveryKm).setScale(2, RoundingMode.HALF_UP);
        } else {
            totalKm = deliveryKm != null ? deliveryKm : pickupKm;
        }
        vo.put("distanceKm", deliveryKm);            // 商家 → 收货地址（下单时快照）
        vo.put("pickupDistanceKm", pickupKm);        // 骑手当前位置 → 商家（仅取餐前实时算）
        vo.put("totalDistanceKm", totalKm);          // 配送里程（取餐前=到店+配送；送达历史=落库里程）
        vo.put("pickupTime", o.getPickupTime());     // 历史页要显示送达/取餐时间
        vo.put("deliveredTime", o.getDeliveredTime());
        vo.put("createdAt", o.getCreatedAt());
        return vo;
    }

    /** 骑手当前位置 → 商家 的直线距离（km，2 位小数）；任一坐标缺失返回 null */
    private BigDecimal pickupDistance(double[] origin, Merchant m) {
        if (origin == null || m == null || m.getLng() == null || m.getLat() == null) return null;
        double km = GeoUtil.distanceKm(origin[0], origin[1],
                m.getLng().doubleValue(), m.getLat().doubleValue());
        return BigDecimal.valueOf(km).setScale(2, RoundingMode.HALF_UP);
    }

    /** 骑手最近一次上报的位置 {@code [lng, lat]}；从未上报过返回 null */
    private double[] riderPoint(Long userId) {
        return riderPointByRiderId(riderIdOf(userId));
    }

    private double[] riderPointByRiderId(Long riderId) {
        Map<String, Object> loc = trackService.latest(riderId);
        if (loc == null) return null;
        Object lng = loc.get("lng");
        Object lat = loc.get("lat");
        if (lng == null || lat == null) return null;
        try {
            return new double[]{ Double.parseDouble(String.valueOf(lng)),
                                 Double.parseDouble(String.valueOf(lat)) };
        } catch (NumberFormatException e) {
            log.warn("[骑手端] 骑手位置解析失败：{}", loc);
            return null;
        }
    }

    /**
     * 解析 address_snapshot（下单时写入的 JSON 文本）。
     * 解析失败时降级为「把原文当地址展示」，不抛异常 —— 一条脏数据不该让整个大厅 500。
     */
    private Map<String, Object> parseAddress(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) return Map.of();
        try {
            Map<String, Object> parsed = JsonUtil.fromJson(snapshot, Map.class);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            log.warn("[骑手端] address_snapshot 解析失败，降级为原文展示：{}", snapshot);
            return Map.of("detail", snapshot);
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /**
     * 查询订单的骑行路线规划（支持传入骑手实时位置，返回分段规划与预计用时）：
     * <ul>
     *   <li>{@code merchantToCustomer}：商家 → 客户（优先读 Redis 缓存，未命中时即时规划并缓存）</li>
     *   <li>{@code riderToMerchant}：骑手 → 商家（传入骑手坐标且商家有坐标时规划）</li>
     *   <li>{@code riderToCustomer}：骑手 → 客户（配送中阶段传入骑手坐标时规划）</li>
     *   <li>顶层保留 {@code points} / {@code source} 兼容旧调用</li>
     * </ul>
     */
    public Map<String, Object> getRoute(Long orderId) {
        return getRoute(orderId, null, null);
    }

    public Map<String, Object> getRoute(Long userId, Long orderId, Double fromLng, Double fromLat) {
        if (userId != null && !orderService.canTrack(userId, orderId)) {
            throw new BizException(ResultCode.FORBIDDEN, "无权查看该订单配送路线");
        }
        return getRoute(orderId, fromLng, fromLat);
    }

    public Map<String, Object> getRoute(Long orderId, Double fromLng, Double fromLat) {
        Map<String, Object> resp = new LinkedHashMap<>();
        Orders order = ordersMapper.selectById(orderId);
        Merchant merchant = order == null ? null : merchantMapper.selectById(order.getMerchantId());
        double[] dest = extractDestCoords(order);
        double[] shop = (merchant != null && merchant.getLng() != null && merchant.getLat() != null
                && merchant.getLng().doubleValue() != 0 && merchant.getLat().doubleValue() != 0)
                ? new double[]{merchant.getLng().doubleValue(), merchant.getLat().doubleValue()}
                : null;

        // 1) 商家 → 客户主路线（优先 Redis 缓存，未命中时即时调高德规划并缓存）
        Map<String, Object> m2c = loadOrPlanMerchantToCustomer(orderId, shop, dest);
        resp.put("merchantToCustomer", m2c);
        resp.put("points", m2c.get("points"));
        resp.put("source", m2c.get("source"));
        resp.put("distanceMeters", m2c.get("distanceMeters"));
        resp.put("durationSeconds", m2c.get("durationSeconds"));

        // 2) 若前端传了骑手当前位置，规划当前阶段对应的实时骑行路线
        boolean hasOrigin = fromLng != null && fromLat != null
                && Math.abs(fromLng) > 1e-6 && Math.abs(fromLat) > 1e-6;
        if (hasOrigin && shop != null) {
            resp.put("riderToMerchant", planSegment(fromLng, fromLat, shop[0], shop[1]));
        }
        if (hasOrigin && dest != null) {
            resp.put("riderToCustomer", planSegment(fromLng, fromLat, dest[0], dest[1]));
        }
        return resp;
    }

    private double[] extractDestCoords(Orders order) {
        if (order == null || order.getAddressSnapshot() == null || order.getAddressSnapshot().isBlank()) return null;
        try {
            JsonNode node = objectMapper.readTree(order.getAddressSnapshot());
            JsonNode lngNode = node.get("lng");
            JsonNode latNode = node.get("lat");
            if (lngNode != null && latNode != null && !lngNode.isNull() && !latNode.isNull()) {
                double lng = lngNode.asDouble();
                double lat = latNode.asDouble();
                if (lng != 0 && lat != 0) return new double[]{lng, lat};
            }
        } catch (Exception ignored) {
            // ignore
        }
        return null;
    }

    private Map<String, Object> loadOrPlanMerchantToCustomer(Long orderId, double[] shop, double[] dest) {
        String json = null;
        if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            try {
                json = redis.opsForValue().get(ROUTE_KEY_PREFIX + orderId);
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            } catch (Exception e) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            }
        }
        if (json != null && !json.isBlank()) {
            try {
                List<?> pts = objectMapper.readValue(json, List.class);
                if (pts != null && pts.size() > 1) {
                    int distM = estimatePolylineMeters(pts);
                    int durS = Math.max(60, (int) Math.round(distM / 4.2));
                    Map<String, Object> seg = new LinkedHashMap<>();
                    seg.put("points", pts);
                    seg.put("source", "amap");
                    seg.put("distanceMeters", distM);
                    seg.put("durationSeconds", durS);
                    return seg;
                }
            } catch (Exception e) {
                log.warn("[Route] 路线 JSON 解析失败 orderId={}: {}", orderId, e.getMessage());
            }
        }
        if (shop != null && dest != null) {
            Map<String, Object> seg = planSegment(shop[0], shop[1], dest[0], dest[1]);
            if ("amap".equals(seg.get("source")) && !com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
                try {
                    redis.opsForValue().set(ROUTE_KEY_PREFIX + orderId,
                            objectMapper.writeValueAsString(seg.get("points")), 4, TimeUnit.HOURS);
                    com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                } catch (Exception e) {
                    com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                }
            }
            return seg;
        }
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("points", null);
        empty.put("source", "none");
        empty.put("distanceMeters", 0);
        empty.put("durationSeconds", 0);
        return empty;
    }

    private Map<String, Object> planSegment(double fromLng, double fromLat, double toLng, double toLat) {
        AmapClient.BikingPlan plan = amapClient.bikingRouteDetail(fromLng, fromLat, toLng, toLat);
        Map<String, Object> seg = new LinkedHashMap<>();
        if (plan != null && !plan.isEmpty()) {
            seg.put("points", plan.points());
            seg.put("source", "amap");
            int distM = plan.distanceMeters() > 0 ? plan.distanceMeters()
                    : (int) Math.round(GeoUtil.distanceKm(fromLng, fromLat, toLng, toLat) * 1000);
            int durS = plan.durationSeconds() > 0 ? plan.durationSeconds()
                    : Math.max(60, (int) Math.round(distM / 4.2));
            seg.put("distanceMeters", distM);
            seg.put("durationSeconds", durS);
            return seg;
        }
        // 高德 Key 未配或接口失败时降级为直线插值，保证地图上仍有清晰路径与预估距离/时间
        List<double[]> linear = new ArrayList<>();
        int steps = 12;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            linear.add(new double[]{
                    BigDecimal.valueOf(fromLng + (toLng - fromLng) * t).setScale(6, RoundingMode.HALF_UP).doubleValue(),
                    BigDecimal.valueOf(fromLat + (toLat - fromLat) * t).setScale(6, RoundingMode.HALF_UP).doubleValue()
            });
        }
        int distM = (int) Math.round(GeoUtil.distanceKm(fromLng, fromLat, toLng, toLat) * 1000);
        int durS = Math.max(60, (int) Math.round(distM / 4.0));
        seg.put("points", linear);
        seg.put("source", "linear");
        seg.put("distanceMeters", distM);
        seg.put("durationSeconds", durS);
        return seg;
    }

    @SuppressWarnings("unchecked")
    private int estimatePolylineMeters(List<?> pts) {
        double totalKm = 0;
        double[] prev = null;
        for (Object item : pts) {
            if (!(item instanceof List<?> pair) || pair.size() < 2) continue;
            double lng = ((Number) pair.get(0)).doubleValue();
            double lat = ((Number) pair.get(1)).doubleValue();
            if (prev != null) {
                totalKm += GeoUtil.distanceKm(prev[0], prev[1], lng, lat);
            }
            prev = new double[]{lng, lat};
        }
        return (int) Math.round(totalKm * 1000);
    }
}
