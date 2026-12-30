package com.waimai.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.common.exception.BizException;
import com.waimai.dto.WebDTO;
import com.waimai.entity.ImMessage;
import com.waimai.entity.ImSession;
import com.waimai.entity.ImTicket;
import com.waimai.entity.Merchant;
import com.waimai.entity.Orders;
import com.waimai.entity.OrderItem;
import com.waimai.entity.Rider;
import com.waimai.entity.User;
import com.waimai.mapper.ImMessageMapper;
import com.waimai.mapper.ImSessionMapper;
import com.waimai.mapper.ImTicketMapper;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.OrderItemMapper;
import com.waimai.mapper.OrdersMapper;
import com.waimai.mapper.RiderMapper;
import com.waimai.mapper.UserMapper;
import com.waimai.websocket.WsPusher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 订单会话（用户 + 商家 + 骑手三方）与售后工单。
 *
 * 会话以订单为单位（im_session.order_id 唯一），会话内消息分四类：
 * TEXT 文本 / IMAGE 图片 / ORDER 订单卡片 / TICKET 工单卡片。
 *
 * <p>三方能力边界：
 * <ul>
 *   <li>用户：发文本 / 图片，可在会话内带出订单卡片，发起售后工单</li>
 *   <li>商家：发文本 / 图片，可发工单卡片、答复工单（处理动作）</li>
 *   <li>骑手：发文本 / 图片（只读工单，不参与资金处置）</li>
 * </ul>
 *
 * <p>会话有效期：从订单支付（待接单/接单/配送中）到<b>送达后 15 天</b>，历史记录永久保存。
 * 超过 15 天后会话进入只读态，仅禁止继续发言，聊天记录仍可随时回看。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImService {

    private final ImSessionMapper sessionMapper;
    private final ImMessageMapper messageMapper;
    private final ImTicketMapper ticketMapper;
    private final OrdersMapper ordersMapper;
    private final OrderItemMapper orderItemMapper;
    private final MerchantMapper merchantMapper;
    private final RiderMapper riderMapper;
    private final UserMapper userMapper;
    private final NotificationService notificationService;
    private final WsPusher wsPusher;
    private final SysConfigService sysConfigService;
    private final org.springframework.beans.factory.ObjectProvider<OrderService> orderServiceProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WalletService walletService;

    private int chatKeepDays() {
        int days = sysConfigService.getInt("im.close_after_delivered_days", CHAT_KEEP_DAYS_AFTER_DELIVERED);
        return Math.max(1, Math.min(365, days));
    }

    private final ObjectMapper om = new ObjectMapper();

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Set<String> MSG_TYPES = Set.of("TEXT", "IMAGE", "ORDER", "TICKET");
    private static final Set<String> TICKET_TYPES = Set.of("REFUND", "COMPENSATE", "REISSUE", "OTHER");
    private static final Set<String> TICKET_ACTIONS = Set.of("PROCESSING", "APPROVED", "REJECTED", "CLOSED");

    /** 三方角色 */
    public static final String SIDE_USER = "USER";
    public static final String SIDE_MERCHANT = "MERCHANT";
    public static final String SIDE_RIDER = "RIDER";

    /** 送达后会话保留时长（天）：送达后 15 天内可继续沟通反馈售后，超期只读保留历史记录 */
    public static final int CHAT_KEEP_DAYS_AFTER_DELIVERED = 15;

    /** 各方可发送的消息类型。骑手不参与资金处置，因此不能发 ORDER / TICKET 卡片 */
    private static final Map<String, Set<String>> ALLOWED_TYPES = Map.of(
            SIDE_USER, Set.of("TEXT", "IMAGE", "ORDER"),
            SIDE_MERCHANT, Set.of("TEXT", "IMAGE", "TICKET"),
            SIDE_RIDER, Set.of("TEXT", "IMAGE"));

    private static final Map<String, String> TICKET_TYPE_TEXT = Map.of(
            "REFUND", "退款", "COMPENSATE", "餐损补偿", "COMPENSATION", "餐损补偿", "REISSUE", "补发", "OTHER", "其他");
    private static final Map<String, String> TICKET_STATUS_TEXT = Map.of(
            "PENDING", "待处理", "PROCESSING", "处理中", "APPROVED", "已同意", "REJECTED", "已驳回", "CLOSED", "已关闭");

    /* ==================== 用户端 ==================== */

    /**
     * 按订单开启会话（幂等：已有则直接返回）。
     *
     * <p>订单未接单时也允许建会话（用户可能想先问一句），但此时 chatOpen=false，
     * 前端会把输入框置灰并说明原因 —— 校验放在 {@link #ensureChatOpen}，前端只是提示层。
     */
    public Map<String, Object> openSession(Long userId, Long orderId) {
        if (orderId == null) throw new BizException("订单 ID 不能为空");
        Orders order = ordersMapper.selectById(orderId);
        if (order == null) throw new BizException("订单不存在");
        if (!Objects.equals(order.getUserId(), userId)) throw new BizException("无权访问该订单");
        ImSession s = getOrCreate(order);
        syncRider(s);
        return sessionVo(s, SIDE_USER);
    }

    public List<Map<String, Object>> mySessions(Long userId) {
        return sessionMapper.selectList(new QueryWrapper<ImSession>()
                        .eq("user_id", userId).orderByDesc("updated_at"))
                .stream().map(s -> {
                    syncRider(s);
                    return sessionVo(s, SIDE_USER);
                }).collect(Collectors.toList());
    }

    /** 用户端一键清除所有 IM 会话未读红点 */
    public void markAllUserRead(Long userId) {
        List<ImSession> list = sessionMapper.selectList(
                new QueryWrapper<ImSession>().eq("user_id", userId).gt("user_unread", 0));
        for (ImSession s : list) {
            s.setUserUnread(0);
            sessionMapper.updateById(s);
        }
    }

    /** 系统主动向该订单的三方会话写入通知消息（如：待接单超时自动取消退款），并推送未读红点 */
    public void pushSystemOrderNotice(Orders order, String content) {
        if (order == null || content == null || content.isBlank()) return;
        ImSession s = getOrCreate(order);
        ImMessage m = insertMessage(s, "SYSTEM", "TEXT", content, null);
        touchSession(s, content);
        s.setUserUnread((s.getUserUnread() == null ? 0 : s.getUserUnread()) + 1);
        sessionMapper.updateById(s);
        try {
            wsPusher.pushImMessage(s.getId(), messageVo(m), receiverUserIds(s));
        } catch (Exception e) {
            log.warn("system order notice ws push failed: {}", e.getMessage());
        }
    }

    /**
     * 拉取消息。sinceId 用于增量轮询；进入会话时顺带把本侧未读清零。
     *
     * @param side       调用方角色 USER / MERCHANT / RIDER
     * @param operatorId 用户端传 userId，商户端传 merchantId，骑手端传 riderId，用于越权校验
     */
    public Map<String, Object> messages(Long sessionId, Long sinceId, String side, Long operatorId) {
        ImSession s = requireSession(sessionId);
        syncRider(s);
        checkOwner(s, side, operatorId);
        QueryWrapper<ImMessage> q = new QueryWrapper<ImMessage>().eq("session_id", s.getId());
        if (sinceId != null && sinceId > 0) q.gt("id", sinceId);
        q.orderByAsc("id").last("limit 500");
        List<ImMessage> list = messageMapper.selectList(q);

        clearUnread(s, side);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session", sessionVo(s, side));
        out.put("records", list.stream().map(this::messageVo).collect(Collectors.toList()));
        out.put("lastId", list.isEmpty() ? (sinceId == null ? 0L : sinceId)
                : list.get(list.size() - 1).getId());
        return out;
    }

    /**
     * 发消息：side = USER / MERCHANT / RIDER。
     *
     * <p>会话有效期之外直接拒绝 —— 「送达后 15 天」的约定必须由服务端兜住，
     * 只在前端隐藏入口的话，改一下前端就能继续发言。
     */
    public Map<String, Object> send(Long sessionId, String side, Long operatorId, WebDTO.ImSendReq req) {
        ImSession s = requireSession(sessionId);
        syncRider(s);
        checkOwner(s, side, operatorId);
        ensureChatOpen(s);
        if (req == null) throw new BizException("请求参数不能为空");

        String type = req.getMsgType() == null || req.getMsgType().isBlank()
                ? "TEXT" : req.getMsgType().trim().toUpperCase();
        if (!MSG_TYPES.contains(type)) throw new BizException("不支持的消息类型：" + type);
        Set<String> allowed = ALLOWED_TYPES.getOrDefault(side, Set.of("TEXT"));
        if (!allowed.contains(type)) {
            throw new BizException(sideLabel(side) + "不能发送该类型的消息");
        }

        Map<String, Object> payload = null;
        String content = req.getContent() == null ? "" : req.getContent().trim();

        if ("IMAGE".equals(type)) {
            List<String> images = req.getImages() == null ? List.of()
                    : req.getImages().stream().filter(Objects::nonNull)
                            .map(String::trim)
                            .filter(x -> !x.isEmpty()).collect(Collectors.toList());
            if (images.isEmpty()) throw new BizException("请先选择图片");
            if (images.size() > 9) throw new BizException("单次最多发送 9 张图片");
            for (String imgUrl : images) {
                if (!isSafeImageUrl(imgUrl)) {
                    throw new BizException("图片地址不合法，仅支持站内 /uploads/ 或 http(s) 图片链接");
                }
            }
            payload = Map.of("images", images);
            if (content.isEmpty()) content = "[图片]";
        } else if ("ORDER".equals(type)) {
            payload = orderSnapshot(s.getOrderId());
            if (content.isEmpty()) content = "[订单]";
        } else if ("TICKET".equals(type)) {
            // 商家发工单卡片：复用已有工单，缺省取该会话最新一张
            payload = latestTicketPayload(s);
            if (content.isEmpty()) content = "[工单]";
        } else {
            if (content.isEmpty()) throw new BizException("消息内容不能为空");
            if (content.length() > 1000) content = content.substring(0, 1000);
        }

        ImMessage m = insertMessage(s, side, type, content, payload);
        // 原子合并更新会话打开状态、最新消息预览与对侧未读数，彻底消除并发收发/清未读引起的未读漂移
        touchAndIncrUnreadAtomic(s, side, content);

        // WS 秒达三方；轮询作为兜底保留
        try {
            wsPusher.pushImMessage(s.getId(), messageVo(m), receiverUserIds(s));
        } catch (Exception e) {
            log.warn("im ws push failed: {}", e.getMessage());
        }

        // 对方不在会话页时给一条站内通知
        try {
            notifyOthers(s, side, content);
        } catch (Exception e) {
            log.warn("im notify failed: {}", e.getMessage());
        }
        return messageVo(m);
    }

    /** 商家发工单卡片时带上最近一张工单的完整信息 */
    private Map<String, Object> latestTicketPayload(ImSession s) {
        ImTicket t = ticketMapper.selectOne(new QueryWrapper<ImTicket>()
                .eq("session_id", s.getId()).orderByDesc("id").last("limit 1"));
        if (t == null) throw new BizException("当前会话还没有售后工单");
        return ticketPayload(t, fromJsonList(t.getImages()));
    }

    /** 会话三方对应的登录 userId（骑手可能还没接单，此时为 null） */
    private List<Long> receiverUserIds(ImSession s) {
        List<Long> ids = new ArrayList<>();
        if (s.getUserId() != null) ids.add(s.getUserId());
        Long mu = merchantUserId(s.getMerchantId());
        if (mu != null) ids.add(mu);
        if (s.getRiderId() != null) {
            Rider r = riderMapper.selectById(s.getRiderId());
            if (r != null && r.getUserId() != null) ids.add(r.getUserId());
        }
        return ids;
    }

    /** 给「除发送方之外」的另外两方发站内通知 */
    private void notifyOthers(ImSession s, String side, String content) {
        String title = switch (side) {
            case SIDE_USER -> "顾客发来新消息";
            case SIDE_MERCHANT -> "商家回复了你";
            case SIDE_RIDER -> "骑手发来新消息";
            default -> "订单有新消息";
        };
        if (!SIDE_USER.equals(side) && s.getUserId() != null) {
            notificationService.notify(s.getUserId(), "IM", title, content);
        }
        if (!SIDE_MERCHANT.equals(side)) {
            Long mu = merchantUserId(s.getMerchantId());
            if (mu != null) notificationService.notify(mu, "IM", title, content);
        }
        if (!SIDE_RIDER.equals(side) && s.getRiderId() != null) {
            Rider r = riderMapper.selectById(s.getRiderId());
            if (r != null && r.getUserId() != null) {
                notificationService.notify(r.getUserId(), "IM", title, content);
            }
        }
    }

    /** 用户在会话内发起售后工单（加事务与订单行锁防并发重复创建进行中工单） */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public Map<String, Object> createTicket(Long userId, Long sessionId, WebDTO.ImTicketReq req) {
        ImSession s = requireSession(sessionId);
        if (!Objects.equals(s.getUserId(), userId)) throw new BizException("无权操作该会话");
        ensureChatOpen(s);
        if (req == null) throw new BizException("参数为空");

        // 行级锁订单记录，串行化同订单的并发工单提交，彻底防止绕过 activeTicketCount 校验
        Orders order = ordersMapper.selectOne(new QueryWrapper<Orders>()
                .eq("id", s.getOrderId())
                .last("FOR UPDATE"));
        if (order == null) order = ordersMapper.selectById(s.getOrderId());
        if (order == null) throw new BizException("关联订单不存在");

        // 同订单存在未结案工单时阻止重复提交，避免多次审批/退款冲突
        Long activeTicketCount = ticketMapper.selectCount(new QueryWrapper<ImTicket>()
                .eq("order_id", s.getOrderId())
                .in("status", "PENDING", "PROCESSING"));
        if (activeTicketCount != null && activeTicketCount > 0) {
            throw new BizException("该订单已有处理中的售后工单，请耐心等待商家回复");
        }

        String type = req.getType() == null ? "OTHER" : req.getType().trim().toUpperCase();
        if ("COMPENSATION".equals(type)) type = "COMPENSATE";
        if (!TICKET_TYPES.contains(type)) throw new BizException("工单类型不支持：" + type);
        if ("REFUND".equals(type) && List.of("PENDING_PAYMENT", "CANCELLED", "REFUNDED").contains(order.getStatus())) {
            throw new BizException("当前订单状态不支持发起退款工单");
        }
        if ("COMPENSATE".equals(type) && !"DELIVERED".equals(order.getStatus())) {
            throw new BizException("仅已送达订单支持发起餐损赔付工单，未送达订单请直接申请退款或取消");
        }
        String reason = req.getReason() == null ? "" : com.waimai.common.util.SensitiveWordUtil.filter(req.getReason().trim());
        if (reason.isEmpty()) throw new BizException("请填写申请原因");
        if (reason.length() > 500) reason = reason.substring(0, 500);
        BigDecimal amount = req.getAmount() == null ? BigDecimal.ZERO : req.getAmount();
        if (amount.compareTo(BigDecimal.ZERO) < 0) throw new BizException("金额不能为负");
        BigDecimal maxPay = order.getPayAmount() == null ? BigDecimal.ZERO : order.getPayAmount();
        if (amount.compareTo(maxPay) > 0) {
            throw new BizException("申请金额不能超过订单实付金额 ¥" + maxPay);
        }
        // REFUND 为整单全额退款（含支付单全额退与退券），部分金额请走 COMPENSATE 赔付，避免商家只扣小额却整单全退
        if ("REFUND".equals(type) && amount.compareTo(BigDecimal.ZERO) > 0
                && maxPay.compareTo(BigDecimal.ZERO) > 0 && amount.compareTo(maxPay) < 0) {
            throw new BizException("整单退款不支持部分金额；如需部分金额赔付，请选择「申请赔付」工单类型");
        }

        List<String> images = req.getImages() == null ? List.of()
                : req.getImages().stream().filter(Objects::nonNull)
                        .filter(x -> !x.isBlank()).collect(Collectors.toList());

        ImTicket t = new ImTicket();
        t.setSessionId(s.getId());
        t.setOrderId(s.getOrderId());
        t.setUserId(userId);
        t.setMerchantId(s.getMerchantId());
        t.setType(type);
        t.setAmount(amount);
        t.setReason(reason);
        t.setImages(toJson(images));
        t.setStatus("PENDING");
        ticketMapper.insert(t);

        // 会话内同步展示一张工单卡片
        Map<String, Object> payload = ticketPayload(t, images);
        ImMessage m = insertMessage(s, "USER", "TICKET",
                "[工单] " + TICKET_TYPE_TEXT.getOrDefault(type, type) + " ¥" + amount, payload);
        touchSession(s, m.getContent());
        incrUnread(s, "USER");
        try {
            wsPusher.pushImMessage(s.getId(), messageVo(m), receiverUserIds(s));
        } catch (Exception e) {
            log.warn("ticket ws push failed: {}", e.getMessage());
        }

        try {
            Long merchantUserId = merchantUserId(s.getMerchantId());
            if (merchantUserId != null) {
                wsPusher.pushTicketUpdate(merchantUserId, t.getId(), s.getOrderId(), t.getStatus());
                notificationService.notify(merchantUserId, "TICKET", "新的售后工单",
                        TICKET_TYPE_TEXT.getOrDefault(type, type) + " ¥" + amount + "：" + reason);
            }
        } catch (Exception e) {
            log.warn("ticket notify failed: {}", e.getMessage());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ticket", ticketVo(t));
        out.put("message", messageVo(m));
        return out;
    }

    public List<Map<String, Object>> myTickets(Long userId) {
        return ticketMapper.selectList(new QueryWrapper<ImTicket>()
                        .eq("user_id", userId).orderByDesc("created_at"))
                .stream().map(this::ticketVo).collect(Collectors.toList());
    }

    /** 工单详情：只允许工单所属用户查看（原先缺少归属校验，可枚举 id 越权读取） */
    public Map<String, Object> ticketDetail(Long ticketId, Long userId) {
        ImTicket t = ticketMapper.selectById(ticketId);
        if (t == null) throw new BizException("工单不存在");
        if (!Objects.equals(t.getUserId(), userId)) throw new BizException("无权查看该工单");
        return ticketVo(t);
    }

    /* ==================== 商户端 ==================== */

    /** 由登录用户 ID 解析其商家 ID */
    public Long merchantIdOf(Long userId) {
        Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", userId));
        if (m == null) throw new BizException("当前账号未绑定商家");
        return m.getId();
    }

    public List<Map<String, Object>> merchantSessions(Long userId) {
        Long merchantId = merchantIdOf(userId);
        return sessionMapper.selectList(new QueryWrapper<ImSession>()
                        .eq("merchant_id", merchantId).orderByDesc("updated_at"))
                .stream().map(s -> {
                    syncRider(s);
                    return sessionVo(s, SIDE_MERCHANT);
                }).collect(Collectors.toList());
    }

    /** 商户端一键清除全部未读红点 */
    public void markAllMerchantRead(Long userId) {
        Long merchantId = merchantIdOf(userId);
        List<ImSession> list = sessionMapper.selectList(
                new QueryWrapper<ImSession>().eq("merchant_id", merchantId).gt("merchant_unread", 0));
        for (ImSession s : list) {
            s.setMerchantUnread(0);
            sessionMapper.updateById(s);
        }
    }

    /* ==================== 骑手端 ==================== */

    /** 骑手可见的会话：自己配送过的全部订单会话（15 天内可继续发言，超期只读保留历史记录） */
    public List<Map<String, Object>> riderSessions(Long userId) {
        Long riderId = riderIdOf(userId);
        // 先取该骑手接过的全部订单，再反查会话 —— 会话可能在接单前就已由用户创建，
        // 那时 rider_id 还是空，用 im_session.rider_id 直接查会漏掉。
        List<Long> orderIds = ordersMapper.selectList(new QueryWrapper<Orders>()
                        .eq("rider_id", riderId).select("id"))
                .stream().map(Orders::getId).toList();
        if (orderIds.isEmpty()) return List.of();
        return sessionMapper.selectList(new QueryWrapper<ImSession>()
                        .in("order_id", orderIds).orderByDesc("updated_at"))
                .stream().map(s -> {
                    syncRider(s);
                    return sessionVo(s, SIDE_RIDER);
                }).collect(Collectors.toList());
    }

    /** 骑手端一键清除全部未读红点 */
    public void markAllRiderRead(Long userId) {
        Long riderId = riderIdOf(userId);
        List<ImSession> list = sessionMapper.selectList(
                new QueryWrapper<ImSession>().eq("rider_id", riderId).gt("rider_unread", 0));
        for (ImSession s : list) {
            s.setRiderUnread(0);
            sessionMapper.updateById(s);
        }
    }

    /** 骑手 ID（按登录用户解析） */
    public Long riderIdOf(Long userId) {
        Rider r = riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", userId));
        if (r == null) throw new BizException("当前账号不是骑手");
        return r.getId();
    }

    /** 骑手按订单开启会话（接单后才有意义，越权校验走订单的 rider_id） */
    public Map<String, Object> riderOpenSession(Long userId, Long orderId) {
        if (orderId == null) throw new BizException("订单 ID 不能为空");
        Orders order = ordersMapper.selectById(orderId);
        if (order == null) throw new BizException("订单不存在");
        Long riderId = riderIdOf(userId);
        if (!Objects.equals(order.getRiderId(), riderId)) throw new BizException("该订单不由你配送");
        ImSession s = getOrCreate(order);
        syncRider(s);
        return sessionVo(s, SIDE_RIDER);
    }

    /** 骑手可读的工单列表（只读：工单涉及资金，由商家处置） */
    public List<Map<String, Object>> riderTickets(Long userId) {
        Long riderId = riderIdOf(userId);
        List<Long> orderIds = ordersMapper.selectList(new QueryWrapper<Orders>()
                        .eq("rider_id", riderId).select("id"))
                .stream().map(Orders::getId).toList();
        if (orderIds.isEmpty()) return List.of();
        return ticketMapper.selectList(new QueryWrapper<ImTicket>()
                        .in("order_id", orderIds).orderByDesc("created_at"))
                .stream().map(this::ticketVo).collect(Collectors.toList());
    }

    public List<Map<String, Object>> merchantTickets(Long userId, String status) {
        Long merchantId = merchantIdOf(userId);
        QueryWrapper<ImTicket> q = new QueryWrapper<ImTicket>()
                .eq("merchant_id", merchantId);
        if (status != null && !status.isBlank()) q.eq("status", status.trim().toUpperCase());
        q.orderByDesc("created_at");
        return ticketMapper.selectList(q).stream().map(this::ticketVo).collect(Collectors.toList());
    }

    /** 商家处理工单：处理中 / 同意 / 驳回 / 关闭（事务 + 行锁 + 终态 CAS 防止双击重复扣款） */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public Map<String, Object> handleTicket(Long userId, Long ticketId, WebDTO.ImTicketHandleReq req) {
        ImTicket t = ticketMapper.selectOne(new QueryWrapper<ImTicket>()
                .eq("id", ticketId)
                .last("FOR UPDATE"));
        if (t == null) throw new BizException("工单不存在");
        Long merchantId = merchantIdOf(userId);
        if (!Objects.equals(t.getMerchantId(), merchantId)) throw new BizException("无权处理该工单");

        String action = req == null || req.getAction() == null ? "" : req.getAction().trim().toUpperCase();
        if (!TICKET_ACTIONS.contains(action)) throw new BizException("处理动作不支持：" + action);
        // 终态工单禁止被反复改写状态
        if (Set.of("APPROVED", "REJECTED", "CLOSED").contains(t.getStatus())) {
            throw new BizException("该售后工单已处理完成，不可重复操作");
        }
        String reply = req.getReply() == null ? "" : com.waimai.common.util.SensitiveWordUtil.filter(req.getReply().trim());
        if (reply.length() > 500) reply = reply.substring(0, 500);
        if (("APPROVED".equals(action) || "REJECTED".equals(action)) && reply.isEmpty()) {
            throw new BizException("请填写处理意见");
        }

        // 商家同意退款或赔付工单时：先按 im_ticket -> orders(FOR UPDATE) 锁定订单（与 OrderService.refundOrder / handleNotify 保持统一锁序），
        // 避免与管理端强退并发导致 AB-BA 死锁或超额双扣；余额不足时返回 needMakeup=true 及扫码补缴差额交易单。
        if ("APPROVED".equals(action) && t.getOrderId() != null) {
            Orders ord = ordersMapper.selectOne(new QueryWrapper<Orders>()
                    .eq("id", t.getOrderId())
                    .last("FOR UPDATE"));
            if (ord == null || !Objects.equals(ord.getId(), t.getOrderId())) {
                ord = ordersMapper.selectById(t.getOrderId());
            }
            boolean isRefund = "REFUND".equals(t.getType());
            boolean isCompensate = "COMPENSATE".equals(t.getType()) || "COMPENSATION".equals(t.getType());
            if ((isRefund || isCompensate) && ord != null
                    && Set.of("REFUNDED", "CANCELLED", "PENDING_PAYMENT").contains(ord.getStatus())) {
                throw new BizException("关联订单已退款或已取消，无法再同意退赔工单");
            }
            BigDecimal deductAmt = BigDecimal.ZERO;
            BigDecimal orderRefundCap = null;
            if (isRefund && ord != null && "DELIVERED".equals(ord.getStatus())) {
                // 整单退款统一按商家实际入账 merchantIncome 扣回（与 OrderService.refundOrder 口径一致），
                // 锁外仅做非锁定预判，最终封顶裁剪收口在 wallet_account 行锁内的 current-read 中完成
                BigDecimal baseIncome = ord.getMerchantIncome() != null
                        ? ord.getMerchantIncome().max(BigDecimal.ZERO)
                        : BigDecimal.ZERO;
                orderRefundCap = baseIncome;
                BigDecimal already = walletService != null
                        ? walletService.sumRefundDeductedForOrder(merchantId, ord.getOrderNo())
                        : BigDecimal.ZERO;
                deductAmt = baseIncome.subtract(already).max(BigDecimal.ZERO);
            } else if (isCompensate && t.getAmount() != null && t.getAmount().compareTo(BigDecimal.ZERO) > 0) {
                // 赔付同样受订单实付/商家实收累计封顶约束，扣除历史已赔/已退金额后不得超额扣减商家钱包
                BigDecimal reqAmt = t.getAmount();
                if (ord != null) {
                    BigDecimal maxCap = computeOrderRefundCap(ord);
                    orderRefundCap = maxCap;
                    BigDecimal already = walletService != null
                            ? walletService.sumRefundDeductedForOrder(merchantId, ord.getOrderNo())
                            : BigDecimal.ZERO;
                    BigDecimal remaining = maxCap.subtract(already).max(BigDecimal.ZERO);
                    if (reqAmt.compareTo(remaining) > 0) {
                        throw new BizException("该订单累计退赔金额不能超过上限 ¥" + maxCap
                                + "（已退赔 ¥" + already + "，当前最多可赔付 ¥" + remaining + "）");
                    }
                }
                deductAmt = reqAmt;
            }

            if (deductAmt.compareTo(BigDecimal.ZERO) > 0 && walletService != null) {
                // 先释放该工单先前遗留的未支付补缴冻结单，避免充值后再点同意时已冻结额未退回导致误判余额不足
                walletService.closePendingMakeupTradesForTicket(merchantId, t.getId(), "商家重新审批工单，释放旧补缴冻结");
                String orderNo = ord != null ? ord.getOrderNo() : ("T" + t.getId());
                String reasonDesc = (isRefund ? "售后退款工单通过扣款" : "售后赔付工单通过扣款")
                        + "（订单 " + orderNo + "）";
                boolean deducted = orderRefundCap != null
                        ? walletService.tryDeductMerchantRefund(
                                merchantId, deductAmt, orderRefundCap, isCompensate, t.getId(), orderNo, reasonDesc)
                        : walletService.tryDeductMerchantRefund(
                                merchantId, deductAmt, t.getId(), orderNo, reasonDesc);
                if (!deducted) {
                    Map<String, Object> makeupTrade = walletService.createRefundMakeupTrade(
                            merchantId, userId, t.getId(), orderNo, deductAmt, reply);
                    Map<String, Object> resp = new LinkedHashMap<>();
                    resp.put("needMakeup", true);
                    resp.put("ticketId", t.getId());
                    resp.put("orderNo", orderNo);
                    resp.put("walletBalance", makeupTrade.getOrDefault("walletDeductAmount", BigDecimal.ZERO));
                    resp.put("deductAmount", deductAmt);
                    resp.put("trade", makeupTrade);
                    return resp;
                }
            }

            if (isRefund && ord != null && !Set.of("REFUNDED", "CANCELLED", "PENDING_PAYMENT").contains(ord.getStatus())) {
                orderServiceProvider.getObject().refundOrder(t.getOrderId(), "merchant:" + userId, "MERCHANT",
                        "售后退款工单通过：" + reply, true);
            }
        } else if (walletService != null && ("REJECTED".equals(action) || "CLOSED".equals(action))) {
            // 商家驳回或关闭工单时立即关闭并解冻此前生成的未完成补缴单，防止冻结资金长期滞留
            walletService.closePendingMakeupTradesForTicket(merchantId, t.getId(), "售后工单已" + ("REJECTED".equals(action) ? "驳回" : "关闭"));
        }

        return finalizeTicket(t, action, reply);
    }

    /**
     * 供钱包补差回调在锁定 wallet_account 之前先按 im_ticket -> orders 顺序加 FOR UPDATE 锁，
     * 与 OrderService.refundOrder(orders -> wallet_account) 及 handleTicket(im_ticket -> orders -> wallet_account)
     * 保持严格一致的加锁偏序，彻底消灭 AB-BA 死锁；同时校验工单非终态且关联订单仍可退赔。
     */
    public boolean lockAndCheckTicketRefundable(Long ticketId) {
        if (ticketId == null) return false;
        ImTicket t = ticketMapper.selectOne(new QueryWrapper<ImTicket>()
                .eq("id", ticketId)
                .last("FOR UPDATE"));
        if (t == null || Set.of("APPROVED", "REJECTED", "CLOSED").contains(t.getStatus())) {
            return false;
        }
        String type = t.getType() == null ? "" : t.getType().trim().toUpperCase();
        if (("REFUND".equals(type) || "COMPENSATE".equals(type) || "COMPENSATION".equals(type))
                && t.getOrderId() != null) {
            Orders ord = ordersMapper.selectOne(new QueryWrapper<Orders>()
                    .eq("id", t.getOrderId())
                    .last("FOR UPDATE"));
            if (ord == null || !Objects.equals(ord.getId(), t.getOrderId())) {
                ord = ordersMapper.selectById(t.getOrderId());
            }
            if (ord == null || Set.of("REFUNDED", "CANCELLED", "PENDING_PAYMENT").contains(ord.getStatus())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 供钱包补差回调在获取 wallet_account 行锁之后（im_ticket 与 orders 均已在 lockAndCheckTicketRefundable 中锁定），
     * 复核订单状态并通过当前读校验累计退赔上限，不再回头对 orders 加锁，杜绝 AB-BA 死锁与并发双扣。
     */
    public boolean lockOrderAndCheckTicketRefundCap(Long ticketId, BigDecimal requestedDeduct) {
        if (ticketId == null) return false;
        ImTicket t = ticketMapper.selectById(ticketId);
        if (t == null || Set.of("APPROVED", "REJECTED", "CLOSED").contains(t.getStatus())) {
            return false;
        }
        if (t.getOrderId() == null) return false;
        Orders ord = ordersMapper.selectById(t.getOrderId());
        if (ord == null || Set.of("REFUNDED", "CANCELLED", "PENDING_PAYMENT").contains(ord.getStatus())) {
            return false;
        }
        if (requestedDeduct == null || requestedDeduct.compareTo(BigDecimal.ZERO) <= 0) {
            return true;
        }
        if (!"DELIVERED".equals(ord.getStatus())) {
            return true;
        }
        BigDecimal maxCap = computeOrderRefundCap(ord);
        BigDecimal alreadyDeducted = walletService.sumRefundDeductedForOrderLocked(ord.getMerchantId(), ord.getOrderNo());
        BigDecimal remaining = maxCap.subtract(alreadyDeducted).max(BigDecimal.ZERO);
        return remaining.compareTo(requestedDeduct) >= 0;
    }

    /**
     * 供钱包补差回调在扣款前复核：当前补缴扣除金额是否仍在关联订单的剩余可退赔额度内，
     * 防止扫码前管理员已强退整单导致同一订单累计扣款超过 merchantIncome。
     */
    public boolean isTicketWithinOrderRefundCap(Long ticketId, BigDecimal requestedDeduct) {
        if (ticketId == null) return false;
        if (requestedDeduct == null || requestedDeduct.compareTo(BigDecimal.ZERO) <= 0) return true;
        ImTicket t = ticketMapper.selectById(ticketId);
        if (t == null || t.getOrderId() == null) return false;
        Orders ord = ordersMapper.selectById(t.getOrderId());
        if (ord == null) return false;
        if (!"DELIVERED".equals(ord.getStatus())) {
            return !"REFUNDED".equals(ord.getStatus()) && !"CANCELLED".equals(ord.getStatus());
        }
        BigDecimal maxCap = computeOrderRefundCap(ord);
        BigDecimal alreadyDeducted = walletService.sumRefundDeductedForOrder(ord.getMerchantId(), ord.getOrderNo());
        BigDecimal remaining = maxCap.subtract(alreadyDeducted == null ? BigDecimal.ZERO : alreadyDeducted).max(BigDecimal.ZERO);
        return remaining.compareTo(requestedDeduct) >= 0;
    }

    /** 统一计算单笔订单的累计退赔扣款上限（与 handleTicket 和补差回调保持严格一致） */
    BigDecimal computeOrderRefundCap(Orders ord) {
        if (ord == null) return BigDecimal.ZERO;
        BigDecimal payCap = ord.getPayAmount() == null ? null : ord.getPayAmount().max(BigDecimal.ZERO);
        if (ord.getMerchantIncome() != null) {
            BigDecimal incomeCap = ord.getMerchantIncome().max(BigDecimal.ZERO);
            return payCap == null ? incomeCap : incomeCap.min(payCap);
        }
        return payCap == null ? BigDecimal.ZERO : payCap;
    }

    /** 供钱包补差回调在扣款前判断工单是否仍处于可审批的非终态 */
    public boolean isTicketTerminal(Long ticketId) {
        if (ticketId == null) return true;
        ImTicket t = ticketMapper.selectById(ticketId);
        return t == null || Set.of("APPROVED", "REJECTED", "CLOSED").contains(t.getStatus());
    }

    /**
     * 钱包余额不足、商家通过扫码补缴差额成功后由 WalletService 回调自动完结售后工单与退款。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public Map<String, Object> completeApprovedTicketAfterMakeup(Long ticketId, Long merchantUserId,
                                                                 String reply, String tradeNo) {
        ImTicket t = ticketMapper.selectOne(new QueryWrapper<ImTicket>()
                .eq("id", ticketId)
                .last("FOR UPDATE"));
        if (t == null) throw new BizException("工单不存在");
        if (Set.of("APPROVED", "REJECTED", "CLOSED").contains(t.getStatus())) {
            throw new BizException("售后工单已处理或已关闭，无法重复完成退款");
        }
        String finalReply = (reply == null || reply.isBlank()) ? "已扫码补足差额并同意售后处理" : reply.trim();
        if ("REFUND".equals(t.getType()) && t.getOrderId() != null) {
            Orders ord = ordersMapper.selectById(t.getOrderId());
            if (ord == null || Set.of("REFUNDED", "CANCELLED", "PENDING_PAYMENT").contains(ord.getStatus())) {
                throw new BizException("关联订单已退款或已取消，拒绝重复扣款");
            }
            orderServiceProvider.getObject().refundOrder(t.getOrderId(), "merchant:" + merchantUserId, "MERCHANT",
                    "售后退款工单通过（扫码补差 " + tradeNo + "）：" + finalReply, true);
        }
        return finalizeTicket(t, "APPROVED", finalReply);
    }

    private Map<String, Object> finalizeTicket(ImTicket t, String action, String reply) {
        String normalizedReply = reply.isEmpty() ? null : reply;
        int updated = ticketMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImTicket>()
                .set("status", action)
                .set("merchant_reply", normalizedReply)
                .eq("id", t.getId())
                .notIn("status", "APPROVED", "REJECTED", "CLOSED"));
        if (updated == 0) {
            throw new BizException("该售后工单已处理完成，不可重复操作");
        }
        t.setStatus(action);
        t.setMerchantReply(normalizedReply);

        // 结果同步到会话，用户能直接看到
        ImSession s = sessionMapper.selectById(t.getSessionId());
        if (s != null) {
            Map<String, Object> payload = ticketPayload(t, fromJsonList(t.getImages()));
            ImMessage m = insertMessage(s, "SYSTEM", "TICKET",
                    "[工单结果] " + TICKET_STATUS_TEXT.getOrDefault(action, action)
                            + (reply.isEmpty() ? "" : "：" + reply), payload);
            touchSession(s, m.getContent());
            incrUnread(s, "MERCHANT");
            try {
                wsPusher.pushImMessage(s.getId(), messageVo(m), receiverUserIds(s));
                Long merchantUserId = merchantUserId(t.getMerchantId());
                if (merchantUserId != null) {
                    wsPusher.pushTicketUpdate(merchantUserId, t.getId(), t.getOrderId(), action);
                }
            } catch (Exception e) {
                log.warn("ticket result ws push failed: {}", e.getMessage());
            }
            try {
                notificationService.notify(t.getUserId(), "TICKET", "售后工单有新的处理进展",
                        TICKET_STATUS_TEXT.getOrDefault(action, action)
                                + (reply.isEmpty() ? "" : "：" + reply));
            } catch (Exception e) {
                log.warn("ticket result notify failed: {}", e.getMessage());
            }
        }
        return ticketVo(t);
    }

    /* ==================== 内部方法 ==================== */

    private ImSession getOrCreate(Orders order) {
        ImSession s = sessionMapper.selectOne(new QueryWrapper<ImSession>()
                .eq("order_id", order.getId()));
        if (s != null) return s;

        s = new ImSession();
        s.setOrderId(order.getId());
        s.setUserId(order.getUserId());
        s.setMerchantId(order.getMerchantId());
        s.setRiderId(order.getRiderId());   // 骑手接单后建的会话直接带上；接单前建的后续由 syncRider 回填
        s.setStatus("OPEN");
        s.setUserUnread(0);
        s.setMerchantUnread(0);
        s.setRiderUnread(0);
        sessionMapper.insert(s);

        // 开会话时自动带出一张订单卡片，双方都不用重复描述订单
        insertMessage(s, "SYSTEM", "ORDER", "[订单]", orderSnapshot(order.getId()));
        touchSession(s, "[订单]");
        return s;
    }

    /** 越权校验：三方各自比对会话里对应的那一列 */
    private void checkOwner(ImSession s, String side, Long operatorId) {
        if (operatorId == null) throw new BizException("未登录");
        Long expect = switch (side) {
            case SIDE_USER -> s.getUserId();
            case SIDE_MERCHANT -> s.getMerchantId();
            case SIDE_RIDER -> s.getRiderId();
            default -> throw new BizException("未知的会话角色");
        };
        if (expect == null) {
            if (SIDE_RIDER.equals(side)) throw new BizException("该订单还没有骑手接单");
            throw new BizException("无权访问该会话");
        }
        if (!Objects.equals(expect, operatorId)) throw new BizException("无权访问该会话");
    }

    /**
     * 会话有效期校验：订单开始（商家接单）到送达后 {@value #CHAT_KEEP_MINUTES_AFTER_DELIVERED} 分钟。
     *
     * <p>送达时间以订单快照为准，不用会话表里的 close_at，避免两处时间不一致。
     *
     * <p>判定顺序很重要：先「订单是否已结束」→ 再「送达后 15 天窗口」→ 最后「已支付/配送中」。
     * 之前用 {@code acceptTime == null && 状态不在白名单} 判「未开单」，产生两种误判：
     * <ul>
     *   <li>DELIVERED 但 accept_time 为空的历史 / 导入数据被当成「商家还没接单」而拒掉；</li>
     *   <li>PAID→REFUNDED、PENDING_PAYMENT→CANCELLED 也报「商家接单后才可以沟通」，
     *       掩盖了真实原因（订单已结束）。</li>
     * </ul>
     */
    private void ensureChatOpen(ImSession s) {
        Orders o = ordersMapper.selectById(s.getOrderId());
        if (o == null) throw new BizException("订单不存在");

        // 1) 订单已结束：取消 / 退款（历史消息仍可查看，仅禁止继续发言）
        if ("CANCELLED".equals(o.getStatus()) || "REFUNDED".equals(o.getStatus())) {
            throw new BizException("订单已结束，沟通已关闭，如需帮助请联系客服");
        }

        // 2) 已送达：送达后 15 天内均可继续沟通与反馈售后
        if ("DELIVERED".equals(o.getStatus()) || o.getDeliveredTime() != null) {
            LocalDateTime delivered = o.getDeliveredTime();
            if (delivered == null) return;   // 状态已是送达但缺时间戳：按刚送达处理，不额外拦
            int keepDays = chatKeepDays();
            LocalDateTime deadline = delivered.plusDays(keepDays);
            if (LocalDateTime.now().isAfter(deadline)) {
                throw new BizException("订单已送达超过 "
                        + keepDays + " 天，沟通已关闭，如需帮助请联系客服");
            }
            return;
        }

        // 3) 已支付待接单 / 备餐中 / 待取餐 / 配送中：均正常开放沟通
        if ("PAID".equals(o.getStatus())
                || "ACCEPTED".equals(o.getStatus())
                || "WAITING_PICKUP".equals(o.getStatus())
                || "DELIVERING".equals(o.getStatus())) {
            return;
        }

        // 4) 待支付尚未付款
        throw new BizException("完成支付后即可联系商家");
    }

    /** 返回关闭原因；若当前允许沟通则返回 null */
    private String closeReasonOf(ImSession s) {
        try {
            ensureChatOpen(s);
            return null;
        } catch (BizException e) {
            return e.getMessage();
        }
    }

    /** 会话是否处于可沟通状态（前端用来决定入口是否可点） */
    public boolean chatOpen(Long sessionId) {
        return closeReasonOf(requireSession(sessionId)) == null;
    }

    private static boolean isSafeImageUrl(String url) {
        if (url == null || url.isEmpty() || url.length() > 512) return false;
        if (url.contains("\r") || url.contains("\n") || url.contains(" ")) return false;
        if (url.startsWith("/uploads/")) return !url.contains("..");
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    /**
     * 回填会话里的骑手：接单发生在会话创建之后，所以每次读会话都要看一眼订单上的
     * rider_id 有没有新值。使用条件字段更新避免覆写并发修改的未读数与最新消息。
     */
    private void syncRider(ImSession s) {
        Orders o = ordersMapper.selectById(s.getOrderId());
        if (o == null || o.getRiderId() == null) return;
        if (Objects.equals(s.getRiderId(), o.getRiderId())) return;
        int affected = sessionMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImSession>()
                .set("rider_id", o.getRiderId())
                .setSql("rider_unread = IFNULL(rider_unread, 0)")
                .eq("id", s.getId())
                .isNull("rider_id"));
        if (affected > 0 || s.getRiderId() == null) {
            s.setRiderId(o.getRiderId());
            if (s.getRiderUnread() == null) s.setRiderUnread(0);
        }
    }

    private static String sideLabel(String side) {
        return switch (side) {
            case SIDE_USER -> "用户";
            case SIDE_MERCHANT -> "商家";
            case SIDE_RIDER -> "骑手";
            default -> "该角色";
        };
    }

    private ImSession requireSession(Long sessionId) {
        if (sessionId == null) throw new BizException("会话 ID 不能为空");
        ImSession s = sessionMapper.selectById(sessionId);
        if (s == null) throw new BizException("会话不存在");
        return s;
    }

    private ImMessage insertMessage(ImSession s, String role, String type, String content,
                                    Map<String, Object> payload) {
        ImMessage m = new ImMessage();
        m.setSessionId(s.getId());
        m.setSenderRole(role);
        m.setMsgType(type);
        m.setContent(content);
        m.setPayload(payload == null ? null : toJson(payload));
        messageMapper.insert(m);
        return m;
    }

    /** 原子更新会话最后消息、时间及对侧未读数（单条 SQL 避免整行 updateById 并发覆盖未读数） */
    private void touchAndIncrUnreadAtomic(ImSession s, String senderRole, String preview) {
        String safePreview = preview == null ? "" : (preview.length() > 100 ? preview.substring(0, 100) : preview);
        LocalDateTime now = LocalDateTime.now();
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImSession> uw =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImSession>()
                        .set("last_msg", safePreview)
                        .set("last_msg_at", now)
                        .eq("id", s.getId());
        if ("CLOSED".equals(s.getStatus())) {
            uw.set("status", "OPEN");
            s.setStatus("OPEN");
        }
        if (!SIDE_MERCHANT.equals(senderRole)) {
            uw.setSql("merchant_unread = IFNULL(merchant_unread, 0) + 1");
            s.setMerchantUnread((s.getMerchantUnread() == null ? 0 : s.getMerchantUnread()) + 1);
        }
        if (!SIDE_USER.equals(senderRole)) {
            uw.setSql("user_unread = IFNULL(user_unread, 0) + 1");
            s.setUserUnread((s.getUserUnread() == null ? 0 : s.getUserUnread()) + 1);
        }
        if (!SIDE_RIDER.equals(senderRole) && s.getRiderId() != null) {
            uw.setSql("rider_unread = IFNULL(rider_unread, 0) + 1");
            s.setRiderUnread((s.getRiderUnread() == null ? 0 : s.getRiderUnread()) + 1);
        }
        s.setLastMsg(safePreview);
        s.setLastMsgAt(now);
        sessionMapper.update(null, uw);
    }

    private void touchSession(ImSession s, String preview) {
        String safePreview = preview == null ? "" : (preview.length() > 100 ? preview.substring(0, 100) : preview);
        LocalDateTime now = LocalDateTime.now();
        s.setLastMsg(safePreview);
        s.setLastMsgAt(now);
        sessionMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImSession>()
                .set("last_msg", safePreview)
                .set("last_msg_at", now)
                .eq("id", s.getId()));
    }

    /** 发件方的对侧未读 +1（原子增量更新） */
    private void incrUnread(ImSession s, String senderRole) {
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImSession> uw =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImSession>()
                        .eq("id", s.getId());
        boolean any = false;
        if (!SIDE_MERCHANT.equals(senderRole)) {
            uw.setSql("merchant_unread = IFNULL(merchant_unread, 0) + 1");
            s.setMerchantUnread((s.getMerchantUnread() == null ? 0 : s.getMerchantUnread()) + 1);
            any = true;
        }
        if (!SIDE_USER.equals(senderRole)) {
            uw.setSql("user_unread = IFNULL(user_unread, 0) + 1");
            s.setUserUnread((s.getUserUnread() == null ? 0 : s.getUserUnread()) + 1);
            any = true;
        }
        if (!SIDE_RIDER.equals(senderRole) && s.getRiderId() != null) {
            uw.setSql("rider_unread = IFNULL(rider_unread, 0) + 1");
            s.setRiderUnread((s.getRiderUnread() == null ? 0 : s.getRiderUnread()) + 1);
            any = true;
        }
        if (any) {
            sessionMapper.update(null, uw);
        }
    }

    private void clearUnread(ImSession s, String side) {
        String col = switch (side) {
            case SIDE_USER -> "user_unread";
            case SIDE_MERCHANT -> "merchant_unread";
            case SIDE_RIDER -> "rider_unread";
            default -> null;
        };
        if (col == null) return;
        sessionMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ImSession>()
                .set(col, 0)
                .eq("id", s.getId())
                .gt(col, 0));
        switch (side) {
            case SIDE_USER -> s.setUserUnread(0);
            case SIDE_MERCHANT -> s.setMerchantUnread(0);
            case SIDE_RIDER -> s.setRiderUnread(0);
            default -> { }
        }
    }

    /** 订单快照：订单号、金额、状态、菜品摘要 */
    private Map<String, Object> orderSnapshot(Long orderId) {
        Orders o = ordersMapper.selectById(orderId);
        Map<String, Object> snap = new LinkedHashMap<>();
        if (o == null) return snap;
        snap.put("orderId", o.getId());
        snap.put("orderNo", o.getOrderNo());
        snap.put("status", o.getStatus());
        snap.put("payAmount", o.getPayAmount());
        snap.put("createdAt", o.getCreatedAt() == null ? null : FMT.format(o.getCreatedAt()));
        Merchant merchant = merchantMapper.selectById(o.getMerchantId());
        if (merchant != null) {
            snap.put("merchantId", merchant.getId());
            snap.put("merchantName", merchant.getShopName());
            snap.put("merchantLogo", merchant.getLogo());
        }
        List<OrderItem> items = orderItemMapper.selectList(
                new QueryWrapper<OrderItem>().eq("order_id", o.getId()));
        snap.put("items", items.stream().map(it -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dishName", it.getDishName());
            m.put("quantity", it.getQuantity());
            m.put("price", it.getPrice());
            m.put("image", it.getImage());
            m.put("specText", it.getSpecText());
            return m;
        }).collect(Collectors.toList()));
        return snap;
    }

    private Map<String, Object> ticketPayload(ImTicket t, List<String> images) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("ticketId", t.getId());
        p.put("type", t.getType());
        p.put("typeText", TICKET_TYPE_TEXT.getOrDefault(t.getType(), t.getType()));
        p.put("amount", t.getAmount());
        p.put("reason", t.getReason());
        p.put("images", images == null ? List.of() : images);
        p.put("status", t.getStatus());
        p.put("statusText", TICKET_STATUS_TEXT.getOrDefault(t.getStatus(), t.getStatus()));
        p.put("merchantReply", t.getMerchantReply());
        return p;
    }

    private Long merchantUserId(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        return m == null ? null : m.getUserId();
    }

    /* ---------- VO ---------- */

    private Map<String, Object> sessionVo(ImSession s, String side) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", s.getId());
        v.put("orderId", s.getOrderId());
        v.put("userId", s.getUserId());
        v.put("merchantId", s.getMerchantId());
        v.put("riderId", s.getRiderId());
        v.put("status", s.getStatus());
        v.put("lastMsg", s.getLastMsg());
        v.put("lastMsgAt", s.getLastMsgAt() == null ? null : FMT.format(s.getLastMsgAt()));
        v.put("userUnread", s.getUserUnread());
        v.put("merchantUnread", s.getMerchantUnread());
        v.put("riderUnread", s.getRiderUnread());
        v.put("unread", switch (side == null ? SIDE_USER : side) {
            case SIDE_MERCHANT -> s.getMerchantUnread();
            case SIDE_RIDER -> s.getRiderUnread();
            default -> s.getUserUnread();
        });
        // 各方可发的消息类型：前端据此决定「发订单卡片 / 发工单」的按钮显不显示
        v.put("allowedTypes", new ArrayList<>(ALLOWED_TYPES.getOrDefault(
                side == null ? SIDE_USER : side, Set.of("TEXT"))));
        Orders o = ordersMapper.selectById(s.getOrderId());
        if (o != null) {
            v.put("orderNo", o.getOrderNo());
            v.put("payAmount", o.getPayAmount());
            v.put("orderStatus", o.getStatus());
            // 送达后 15 天：前端据此提示沟通有效期
            if (o.getDeliveredTime() != null) {
                v.put("chatDeadline", FMT.format(o.getDeliveredTime()
                        .plusDays(chatKeepDays())));
            }
        }
        String closeReason = closeReasonOf(s);
        v.put("chatOpen", closeReason == null);
        v.put("chatCloseReason", closeReason);
        Merchant merchant = merchantMapper.selectById(s.getMerchantId());
        if (merchant != null) {
            v.put("merchantName", merchant.getShopName());
            v.put("merchantLogo", merchant.getLogo());
        }
        if (s.getRiderId() != null) {
            Rider r = riderMapper.selectById(s.getRiderId());
            if (r != null) {
                v.put("riderName", r.getRealName());
                v.put("riderPhone", r.getPhone());
            }
        }
        if (s.getUserId() != null) {
            User u = userMapper.selectById(s.getUserId());
            if (u != null) {
                String nick = (u.getNickname() != null && !u.getNickname().isBlank())
                        ? u.getNickname() : ("顾客 #" + u.getId());
                v.put("customerName", nick);
                v.put("customerAvatar", u.getAvatar());
            }
        }
        return v;
    }

    private Map<String, Object> messageVo(ImMessage m) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", m.getId());
        v.put("sessionId", m.getSessionId());
        v.put("senderRole", m.getSenderRole());
        v.put("msgType", m.getMsgType());
        v.put("content", m.getContent());
        v.put("createdAt", m.getCreatedAt() == null ? null : FMT.format(m.getCreatedAt()));
        if (m.getPayload() != null && !m.getPayload().isBlank()) {
            try {
                v.put("payload", om.readTree(m.getPayload()));
            } catch (Exception e) {
                v.put("payload", null);
            }
        } else {
            v.put("payload", null);
        }
        return v;
    }

    private Map<String, Object> ticketVo(ImTicket t) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", t.getId());
        v.put("sessionId", t.getSessionId());
        v.put("orderId", t.getOrderId());
        v.put("userId", t.getUserId());
        v.put("merchantId", t.getMerchantId());
        v.put("type", t.getType());
        v.put("typeText", TICKET_TYPE_TEXT.getOrDefault(t.getType(), t.getType()));
        v.put("amount", t.getAmount());
        v.put("reason", t.getReason());
        v.put("images", fromJsonList(t.getImages()));
        v.put("status", t.getStatus());
        v.put("statusText", TICKET_STATUS_TEXT.getOrDefault(t.getStatus(), t.getStatus()));
        v.put("merchantReply", t.getMerchantReply());
        v.put("createdAt", t.getCreatedAt() == null ? null : FMT.format(t.getCreatedAt()));
        v.put("updatedAt", t.getUpdatedAt() == null ? null : FMT.format(t.getUpdatedAt()));
        Orders o = ordersMapper.selectById(t.getOrderId());
        if (o != null) v.put("orderNo", o.getOrderNo());
        return v;
    }

    private String toJson(Object o) {
        try {
            return om.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> fromJsonList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            JsonNode node = om.readTree(json);
            List<String> out = new ArrayList<>();
            if (node.isArray()) {
                for (JsonNode n : node) out.add(n.asText());
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }
}
