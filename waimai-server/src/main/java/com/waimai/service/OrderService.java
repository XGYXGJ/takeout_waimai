package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.waimai.client.PaymentClient;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.GeoUtil;
import com.waimai.common.util.JsonUtil;
import com.waimai.common.util.OrderNoUtil;
import com.waimai.config.RabbitMQConfig;
import com.waimai.dto.WebDTO;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import com.waimai.websocket.WsPusher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 订单核心：状态机 / Redis库存 / MQ超时取消 / 退款回滚。
 * 状态: PENDING_PAYMENT → PAID → ACCEPTED → WAITING_PICKUP → DELIVERING → DELIVERED
 *       终态: CANCELLED / REFUNDED
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    public static final String[] VALID_FINAL = {"DELIVERED", "CANCELLED", "REFUNDED"};
    /** 支付后待接单超时自动取消退款阈值（分钟） */
    public static final int ORDER_ACCEPT_TIMEOUT_MINUTES = 30;
    /** 「进行中」订单包含的全部履约中状态 */
    public static final List<String> IN_PROGRESS_STATUSES = List.of("PAID", "ACCEPTED", "WAITING_PICKUP", "DELIVERING");

    private final OrdersMapper ordersMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderStatusLogMapper statusLogMapper;
    private final MerchantMapper merchantMapper;
    private final DishMapper dishMapper;
    private final AddressMapper addressMapper;
    private final UserMapper userMapper;
    private final RiderMapper riderMapper;
    private final PaymentMapper paymentMapper;
    private final UserBehaviorMapper behaviorMapper;
    private final ReviewMapper reviewMapper;
    private final ChatSessionMapper chatSessionMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final CartService cartService;
    private final CouponService couponService;
    private final UserService userService;
    private final PricingService pricingService;
    private final NotificationService notificationService;
    private final ImService imService;
    private final WsPusher wsPusher;
    private final OrderNoUtil orderNoUtil;
    private final PaymentClient paymentClient;
    private final StringRedisTemplate redis;
    private final RabbitTemplate rabbitTemplate;
    private final ShopTrafficService shopTrafficService;
    private final SysConfigService sysConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WalletService walletService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;

    private void evictOrderCaches(Long merchantId, boolean includeDetailAndListings) {
        if (hotCache == null) return;
        if (merchantId != null) {
            hotCache.evictAfterCommit("merchant:dash:" + merchantId);
            if (includeDetailAndListings) {
                hotCache.evictAfterCommit("merchant:detail:" + merchantId);
                hotCache.evictPrefixAfterCommit("merchant:home:", "merchant:list:", "hall:");
            }
        }
        hotCache.evictPrefixAfterCommit("admin:dashboard", "admin:income:", "admin:riders:");
    }

    /* ================= 下单 ================= */

    /**
     * 下单预览：金额、按距离动态计算的配送费、可用优惠券、是否在配送范围内。
     *
     * @param addressId 用户当前选中的收货地址；为空时退回其默认地址。
     *                  配送费依赖「商家 → 地址」的距离，所以地址一变金额就要重算。
     */
    public Map<String, Object> preview(Long userId, Long merchantId, Long addressId) {
        List<Map<String, Object>> items = itemsOfCart(userId, merchantId);
        Merchant m = requireMerchant(merchantId);
        // 批量补上库存/上架状态（消除逐菜品 N+1，兼容单测仅 stub selectById 的回退）
        Set<Long> dishIds = new HashSet<>();
        for (Map<String, Object> it : items) {
            if (it.get("dishId") instanceof Number n) dishIds.add(n.longValue());
        }
        Map<Long, Dish> dishMap = com.waimai.common.util.BatchLoaders.mapById(dishMapper, dishIds, Dish::getId);
        for (Map<String, Object> it : items) {
            long did = ((Number) it.get("dishId")).longValue();
            Dish d = dishMap.get(did);
            if (d == null && dishMap.isEmpty()) d = dishMapper.selectById(did);
            if (d != null) {
                it.put("stock", d.getStock());
                it.put("dishStatus", d.getStatus());
            }
        }
        BigDecimal dishAmount = sumDishAmount(items);

        // ---- 配送费：由距离动态算出，不再是商家写死的值 ----
        Address addr = resolveAddress(userId, addressId);
        Double distanceKm = distanceOf(m, addr);
        double radius = pricingService.radiusOf(m.getDeliveryRadiusKm());
        boolean inRange = pricingService.inRange(m.getDeliveryRadiusKm(), distanceKm);
        BigDecimal deliveryFee = (addr == null || !inRange)
                ? BigDecimal.ZERO
                : pricingService.deliveryFee(distanceKm == null ? 0 : distanceKm);

        BigDecimal packageFee = m.getPackageFee() == null ? BigDecimal.ZERO : m.getPackageFee();
        PricingService.FullReductionResult fr = pricingService.calcFullReduction(m.getFullReductionJson(), dishAmount);
        BigDecimal fullReductionAmount = fr.reduceAmount();
        BigDecimal couponDiscount = BigDecimal.ZERO;
        // 默认选最优券（满足门槛的 maximum discount）
        List<Map<String, Object>> coupons = couponService.usable(userId, merchantId, dishAmount);
        if (!coupons.isEmpty()) couponDiscount = (BigDecimal) coupons.get(0).get("discountedAmount");
        BigDecimal discount = fullReductionAmount.add(couponDiscount).min(dishAmount);
        BigDecimal pay = dishAmount.add(deliveryFee).add(packageFee).subtract(discount).max(BigDecimal.valueOf(0.01));

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("items", items);
        resp.put("merchantId", m.getId());
        resp.put("merchantName", m.getShopName());
        resp.put("merchantLng", m.getLng());
        resp.put("merchantLat", m.getLat());
        resp.put("openStatus", m.getOpenStatus());
        resp.put("dishAmount", dishAmount);
        resp.put("deliveryFee", deliveryFee);
        resp.put("packageFee", packageFee);
        resp.put("fullReductionAmount", fullReductionAmount);
        resp.put("fullReductionLabel", fr.label());
        resp.put("fullReductionJson", m.getFullReductionJson());
        resp.put("couponDiscount", couponDiscount);
        resp.put("discountAmount", discount);
        resp.put("payAmount", pay);
        resp.put("minOrderAmount", m.getMinOrderAmount());
        resp.put("couponOptions", coupons);
        // 距离/范围：确认订单页据此提示「超出配送范围」，避免下单才被拒
        resp.put("hasAddress", addr != null);
        resp.put("distanceKm", distanceKm == null ? null : round(distanceKm, 3));
        resp.put("deliveryRadiusKm", radius);
        resp.put("inRange", inRange);
        if (!inRange) {
            resp.put("rangeTip", "收货地址距商家约 " + String.format("%.1f", distanceKm)
                    + "km，超出该商家的 " + trim(radius) + "km 配送范围");
        }
        return resp;
    }

    @Transactional
    public Map<String, Object> create(Long userId, WebDTO.OrderCreateReq req) {
        // ================= 幂等（防连点 / 弱网重试产生两笔订单） =================
        // 三层保护：
        //   1. client_token 唯一索引  → 数据层面绝对不会重复（最终防线）
        //   2. 先按 token 反查已有订单 → 顺序重试直接返回原单（最常见路径）
        //   3. Redis 占位锁            → 并发同 token 时挡住第二个请求，避免撞唯一键
        String token = normalizeToken(req.getClientToken());
        if (token != null) {
            Orders exist = findByIdemToken(userId, token);
            if (exist != null) {
                log.info("order idempotent hit: user={} token={} order={}", userId, token, exist.getId());
                return idemResult(exist);
            }
            if (!tryIdemLock(userId, token)) {
                // 并发同 token：可能另一请求刚提交完，再查一次；查不到就明确告诉用户别重复点
                Orders hit = findByIdemToken(userId, token);
                if (hit != null) return idemResult(hit);
                throw new BizException(ResultCode.REPEAT_SUBMIT, "订单正在提交中，请勿重复提交");
            }
        }
        boolean txSyncActive = TransactionSynchronizationManager.isSynchronizationActive();
        if (token != null && txSyncActive) {
            // 有活跃事务时，将幂等锁释放统一收口到 afterCompletion，覆盖方法内异常与 COMMIT 阶段异常
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        releaseIdemLock(userId, token);
                    }
                }
            });
            return doCreate(userId, req, token);
        }
        try {
            return doCreate(userId, req, token);
        } catch (RuntimeException ex) {
            // 无活跃事务（如非 Spring 代理单测）兜底释放占位
            releaseIdemLock(userId, token);
            throw ex;
        }
    }

    /** 幂等令牌有效期：覆盖弱网重试的时间窗口（真正的正确性由唯一索引保证） */
    private static final long IDEM_TTL_SECONDS = 30 * 60;

    /** 规范化令牌：空串视为「未传」（退化为无幂等保护），超长直接拒绝以免撑爆 VARCHAR(64) */
    private String normalizeToken(String token) {
        if (token == null) return null;
        String t = token.trim();
        if (t.isEmpty()) return null;
        if (t.length() > 64) throw new BizException(ResultCode.PARAM_ERROR, "clientToken 长度超出限制");
        return t;
    }

    private Orders findByIdemToken(Long userId, String token) {
        if (token == null) return null;
        return ordersMapper.selectOne(new QueryWrapper<Orders>()
                .eq("user_id", userId).eq("client_token", token)
                .orderByDesc("id").last("limit 1"));
    }

    private boolean tryIdemLock(Long userId, String token) {
        if (token == null || com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return true;
        try {
            Boolean ok = redis.opsForValue().setIfAbsent("order:idem:" + userId + ":" + token,
                    "1", Duration.ofSeconds(IDEM_TTL_SECONDS));
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            return Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            // Redis 不可用不能连累下单：降级为「只靠 DB 唯一索引」兜底
            log.warn("idem lock unavailable, degrade to unique index: {}", e.getMessage());
            return true;
        }
    }

    private void releaseIdemLock(Long userId, String token) {
        if (token == null || com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        try {
            redis.delete("order:idem:" + userId + ":" + token);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
        }
    }

    /** 幂等命中：把已经落库的那一单原样返回，前端据此提示「订单已提交」 */
    private Map<String, Object> idemResult(Orders o) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", o.getId());
        r.put("orderId", o.getId());
        r.put("orderNo", o.getOrderNo());
        r.put("payAmount", o.getPayAmount());
        r.put("idempotent", true);
        return r;
    }

    /** 真正下单（库存已在调用前扣好，异常时由 doCreate 负责回补） */
    private Map<String, Object> doCreate(Long userId, WebDTO.OrderCreateReq req, String clientToken) {
        Merchant m = requireMerchant(req.getMerchantId());
        if (!Integer.valueOf(1).equals(m.getOpenStatus())) throw new BizException(ResultCode.SHOP_CLOSED, "店铺已打烊");

        List<Map<String, Object>> items = itemsOfCart(userId, req.getMerchantId());
        if (items.isEmpty()) throw new BizException("购物车为空");

        Address addr = addressMapper.selectById(req.getAddressId());
        if (addr == null || !addr.getUserId().equals(userId)) throw new BizException("收货地址无效");

        // ---- 配送范围校验：超出范围一律不能下单（库存都还没扣） ----
        Double distanceKm = distanceOf(m, addr);
        if (!pricingService.inRange(m.getDeliveryRadiusKm(), distanceKm)) {
            double radius = pricingService.radiusOf(m.getDeliveryRadiusKm());
            throw new BizException(ResultCode.OUT_OF_DELIVERY_RANGE,
                    "收货地址距商家约 " + String.format("%.1f", distanceKm) + "km，超出该商家的 "
                            + trim(radius) + "km 配送范围，请更换地址或选择其他商家");
        }

        // 加入购物车之后菜品可能被下架或改价：下单前按 DB 最新菜品与规格重算单价，
        // 既挡住已下架菜品，也杜绝提前加购按历史低价结算。
        for (Map<String, Object> item : items) {
            Dish d = dishMapper.selectById(((Number) item.get("dishId")).longValue());
            if (d == null || d.getStatus() != 1) {
                throw new BizException("「" + item.get("dishName") + "」已下架，请在购物车中移除后重新下单");
            }
            String specText = item.get("specText") == null ? null : String.valueOf(item.get("specText"));
            BigDecimal specDelta = pricingService.calcSpecDelta(d.getSpecsJson(), specText);
            BigDecimal latestUnitPrice = d.getPrice().add(specDelta).setScale(2, RoundingMode.HALF_UP);
            item.put("price", latestUnitPrice);
            item.put("dishName", d.getName());
        }

        BigDecimal dishAmount = sumDishAmount(items);
        if (dishAmount.compareTo(m.getMinOrderAmount()) < 0) {
            throw new BizException("未达到起送价 " + m.getMinOrderAmount() + " 元");
        }

        // ---- Redis Lua 扣库存（按 dishId 汇总多规格数量） ----
        Map<Long, Integer> dishTotalQty = new LinkedHashMap<>();
        Map<Long, String> dishNames = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            long did = ((Number) item.get("dishId")).longValue();
            int q = ((Number) item.get("quantity")).intValue();
            dishTotalQty.merge(did, q, Integer::sum);
            dishNames.putIfAbsent(did, String.valueOf(item.get("dishName")));
        }
        List<Long> deducted = new ArrayList<>();
        List<Long> redisDeducted = new ArrayList<>();
        boolean txSyncActive = TransactionSynchronizationManager.isSynchronizationActive();
        if (txSyncActive) {
            // 关键：统一收口到 afterCompletion，仅对实际在 Redis 执行过 DECRBY 的菜品回补 Redis 库存
            // （DB 降级扣库走数据库事务自动回滚，绝不误加 Redis 导致库存虚增）
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED && !redisDeducted.isEmpty()) {
                        for (Long d : redisDeducted) {
                            restoreRedisStockOnly(d, dishTotalQty.getOrDefault(d, 0));
                        }
                    }
                }
            });
        }
        for (Map.Entry<Long, Integer> entry : dishTotalQty.entrySet()) {
            long dishId = entry.getKey();
            int qty = entry.getValue();
            long r = deductStock(dishId, qty);
            if (r < 0) {
                if (!txSyncActive) {
                    for (Long d : deducted) {
                        restoreStock(d, dishTotalQty.getOrDefault(d, 0));
                    }
                }
                throw new BizException(ResultCode.STOCK_NOT_ENOUGH,
                        "「" + dishNames.getOrDefault(dishId, "菜品") + "」库存不足");
            }
            deducted.add(dishId);
            if (r == 0L) {
                redisDeducted.add(dishId);
            }
        }

        if (txSyncActive) {
            return persistOrder(userId, req, m, addr, items, dishAmount, clientToken, distanceKm);
        }
        try {
            return persistOrder(userId, req, m, addr, items, dishAmount, clientToken, distanceKm);
        } catch (RuntimeException ex) {
            // 无活跃事务时的单测兜底回补
            for (Long d : deducted) restoreStock(d, dishTotalQty.getOrDefault(d, 0));
            throw ex;
        }
    }

    /** 扣完库存之后的落库流程（异常时由 doCreate() 负责回补 Redis 库存） */
    private Map<String, Object> persistOrder(Long userId, WebDTO.OrderCreateReq req, Merchant m,
                                             Address addr, List<Map<String, Object>> items,
                                             BigDecimal dishAmount, String clientToken, Double distanceKm) {
        // ---- 店铺满减 + 优惠券校验 ----
        PricingService.FullReductionResult fr = pricingService.calcFullReduction(m.getFullReductionJson(), dishAmount);
        BigDecimal couponDiscount = BigDecimal.ZERO;
        if (req.getUserCouponId() != null) {
            UserCouponMeta meta = loadCoupon(req.getUserCouponId(), userId, m.getId(), dishAmount);
            couponDiscount = meta.discount;
        }
        BigDecimal discount = fr.reduceAmount().add(couponDiscount).min(dishAmount);

        // ---- 距离计价 + 分账快照 ----
        BigDecimal deliveryFee = pricingService.deliveryFee(distanceKm == null ? 0 : distanceKm);
        BigDecimal packageFee = m.getPackageFee() == null ? BigDecimal.ZERO : m.getPackageFee();
        BigDecimal pay = dishAmount.add(deliveryFee).add(packageFee).subtract(discount).max(BigDecimal.valueOf(0.01));
        PricingService.IncomeSplit split = pricingService.split(dishAmount, packageFee, discount, deliveryFee);
        // 1 分钱保底时确保 merchantIncome + riderIncome + platformIncome == payAmount 严格守恒
        BigDecimal splitSum = split.merchantIncome().add(split.riderIncome()).add(split.platformIncome());
        BigDecimal adjustedPlatformIncome = pay.compareTo(splitSum) > 0
                ? split.platformIncome().add(pay.subtract(splitSum))
                : split.platformIncome();

        // ---- 落库 ----
        Orders order = new Orders();
        order.setOrderNo(orderNoUtil.next());
        order.setUserId(userId);
        order.setMerchantId(m.getId());
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("contact", addr.getContact());
        snap.put("phone", addr.getPhone());
        snap.put("detail", joinAddressNoDup(addr.getProvince(), addr.getCity(), addr.getDistrict(), addr.getDetail()));
        snap.put("lng", addr.getLng());
        snap.put("lat", addr.getLat());
        order.setAddressSnapshot(JsonUtil.toJson(snap));
        order.setDishAmount(dishAmount);
        order.setDeliveryFee(deliveryFee);
        order.setPackageFee(packageFee);
        order.setDiscountAmount(discount);
        order.setPayAmount(pay);
        order.setUserCouponId(req.getUserCouponId());
        order.setClientToken(clientToken);
        // 距离与分账：全部快照，事后改费率/改配送规则都不会篡改历史账
        order.setDistanceKm(distanceKm == null ? null : round(distanceKm, 3));
        order.setMerchantRate(split.merchantRate());
        order.setRiderRate(split.riderRate());
        order.setMerchantIncome(split.merchantIncome());
        order.setRiderIncome(split.riderIncome());
        order.setPlatformIncome(adjustedPlatformIncome);
        order.setStatus("PENDING_PAYMENT");
        order.setRemark(req.getRemark());
        ordersMapper.insert(order);

        for (Map<String, Object> item : items) {
            OrderItem oi = new OrderItem();
            oi.setOrderId(order.getId());
            oi.setDishId(((Number) item.get("dishId")).longValue());
            oi.setDishName((String) item.get("dishName"));
            oi.setImage((String) item.get("image"));
            oi.setPrice(new BigDecimal(String.valueOf(item.get("price"))));
            oi.setQuantity(((Number) item.get("quantity")).intValue());
            Object specObj = item.get("specText");
            if (specObj != null && !String.valueOf(specObj).isBlank()) {
                oi.setSpecText(String.valueOf(specObj));
            }
            orderItemMapper.insert(oi);

            // 行为埋点
            UserBehavior b = new UserBehavior();
            b.setUserId(userId);
            b.setMerchantId(m.getId());
            b.setDishId(oi.getDishId());
            b.setAction("ORDER");
            behaviorMapper.insert(b);
        }

        logStatus(order.getId(), null, "PENDING_PAYMENT", "user:" + userId);
        shopTrafficService.recordOrderConversion(order, req.getSource());

        if (req.getUserCouponId() != null) {
            couponService.useCoupon(req.getUserCouponId(), order.getId());
        }

        // ---- 事务提交后发 MQ 延迟消息 + 清空购物车 + 清理店铺详情/看板缓存 ----
        evictOrderCaches(m.getId(), true);
        final Long committedOrderId = order.getId();
        final Long committedMerchantId = m.getId();
        Runnable postCommitAction = () -> {
            // MQ 抖动或未就绪时不能阻塞下单线程：熔断期间直接跳过，
            // 兜底由 ScheduleJobs#cancelTimeoutOrders 每分钟扫描一次完成（不依赖 MQ）。
            if (rabbitTemplate != null && !com.waimai.common.cache.HotCache.MqCircuit.isOpen()) {
                try {
                    rabbitTemplate.convertAndSend(RabbitMQConfig.DELAY_EXCHANGE,
                            RabbitMQConfig.DELAY_ROUTING_KEY, String.valueOf(committedOrderId));
                    com.waimai.common.cache.HotCache.MqCircuit.recordSuccess();
                } catch (Exception e) {
                    com.waimai.common.cache.HotCache.MqCircuit.recordFailure(e);
                    log.warn("[MQ] 订单 {} 延迟消息发送失败，改由定时任务兜底自动取消：{}", committedOrderId, e.getMessage());
                }
            }
            try {
                cartService.clearMerchant(userId, committedMerchantId);
            } catch (Exception e) {
                log.warn("[Cart] 订单 {} 提交后清理购物车失败：{}", committedOrderId, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    postCommitAction.run();
                }
            });
        } else {
            postCommitAction.run();
        }
        return Map.of("id", order.getId(), "orderId", order.getId(),
                "orderNo", order.getOrderNo(), "payAmount", pay);
    }

    /** 地址拼接用：null 视为空串 */
    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    /** 取用户地址：指定 id 则校验归属；否则退回默认地址（没有则返回 null） */
    private Address resolveAddress(Long userId, Long addressId) {
        if (addressId != null) {
            Address a = addressMapper.selectById(addressId);
            if (a == null || !a.getUserId().equals(userId)) throw new BizException("收货地址无效");
            return a;
        }
        List<Address> list = addressMapper.selectList(new QueryWrapper<Address>()
                .eq("user_id", userId).orderByDesc("is_default").orderByDesc("id").last("limit 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 商家 → 收货地址的直线距离（km）。
     * 任一方缺坐标（用户只填了文字地址 / 商家没在地图上选点）返回 null，
     * 此时无法做范围判定，按「放行 + 只收起步费」处理。
     */
    private Double distanceOf(Merchant m, Address addr) {
        if (addr == null || m == null) return null;
        if (m.getLng() == null || m.getLat() == null || addr.getLng() == null || addr.getLat() == null) return null;
        if (m.getLng().doubleValue() == 0 || m.getLat().doubleValue() == 0) return null;
        if (addr.getLng().doubleValue() == 0 || addr.getLat().doubleValue() == 0) return null;
        return GeoUtil.distanceKm(m.getLng().doubleValue(), m.getLat().doubleValue(),
                addr.getLng().doubleValue(), addr.getLat().doubleValue());
    }

    private static BigDecimal round(double v, int scale) {
        return BigDecimal.valueOf(v).setScale(scale, RoundingMode.HALF_UP);
    }

    /** 去掉小数末尾多余的 0：5.00 → 5，1.50 → 1.5 */
    private static String trim(double v) {
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }

    /**
     * 支付成功后的订单侧动作（payTime 落库 + 商户新订单推送 + 用户状态推送）。
     * 由 PaymentService.handleNotify 在订单状态机迁移到 PAID 后调用（网关回调驱动）。
     */
    @Transactional
    public void afterPaid(Long orderId) {
        Orders order = ordersMapper.selectById(orderId);
        if (order == null) return;
        Orders upd = new Orders();
        upd.setId(orderId);
        upd.setPayTime(LocalDateTime.now());
        ordersMapper.updateById(upd);

        Merchant m = merchantMapper.selectById(order.getMerchantId());
        Long merchantUserId = m == null ? null : m.getUserId();
        double payAmt = order.getPayAmount() == null ? 0.0 : order.getPayAmount().doubleValue();
        if (merchantUserId != null) {
            notificationService.notify(merchantUserId, "ORDER_STATUS", "新订单",
                    "您有一笔新订单 " + order.getOrderNo() + "，实付 " + order.getPayAmount() + " 元");
        }
        evictOrderCaches(order.getMerchantId(), false);
        runAfterCommit(() -> {
            if (merchantUserId != null) {
                wsPusher.pushNewOrder(merchantUserId, orderId, order.getOrderNo(), payAmt);
            }
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), "PENDING_PAYMENT", "PAID");
        });
    }

    /** 用户取消：待支付→CANCELLED；已支付未接单→REFUNDED（自动全额退款） */
    @Transactional
    public void cancelByUser(Long userId, Long orderId) {
        cancelByUser(userId, orderId, null);
    }

    @Transactional
    public void cancelByUser(Long userId, Long orderId, String customReason) {
        Orders order = requireOwned(orderId, userId);
        String from = order.getStatus();
        String cleanReason = (customReason != null && !customReason.isBlank()) ? customReason.trim() : null;
        if ("PENDING_PAYMENT".equals(from)) {
            if (!transit(orderId, "PENDING_PAYMENT", "CANCELLED", "user:" + userId)) {
                throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更");
            }
            markCancel(orderId, cleanReason != null ? cleanReason : "用户取消", "USER");
            markPaymentClosed(orderId);
        } else if ("PAID".equals(from)) {
            if (!transit(orderId, "PAID", "REFUNDED", "user:" + userId)) {
                throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "商家已接单，无法取消");
            }
            markCancel(orderId, cleanReason != null ? cleanReason : "用户取消（自动退款）", "USER");
            markPaymentRefunded(orderId);
        } else {
            throw new BizException("当前状态不可取消");
        }
        rollback(order);
        Merchant m = merchantMapper.selectById(order.getMerchantId());
        Long merchantUserId = m == null ? null : m.getUserId();
        String toStatus = "PENDING_PAYMENT".equals(from) ? "CANCELLED" : "REFUNDED";
        if (merchantUserId != null) {
            notificationService.notify(merchantUserId, "ORDER_STATUS", "订单取消",
                    "订单 " + order.getOrderNo() + " 已被用户取消");
        }
        evictOrderCaches(order.getMerchantId(), true);
        runAfterCommit(() -> {
            wsPusher.unwatchOrder(orderId);
            wsPusher.pushOrderStatus(userId, orderId, order.getOrderNo(), from, toStatus);
            if (merchantUserId != null) {
                wsPusher.pushOrderStatus(merchantUserId, orderId, order.getOrderNo(), from, toStatus);
            }
        });
    }

    /**
     * 平台/商家售后统一原子退款入口：
     * - 严禁对未支付/已取消/已退款订单退款；
     * - 通过状态机乐观条件更新防并发重复退款与重复加库存；
     * - 同步标记支付单 REFUNDED、退优惠券、按需回补库存、清理 WS 观察者与推送通知。
     */
    @Transactional
    public void refundOrder(Long orderId, String operator, String cancelBy, String reason, boolean allowDelivered) {
        Orders order = ordersMapper.selectById(orderId);
        if (order == null) throw new BizException("订单不存在");
        String from = order.getStatus();
        Set<String> allowed = allowDelivered
                ? Set.of("PAID", "ACCEPTED", "WAITING_PICKUP", "DELIVERING", "DELIVERED")
                : Set.of("PAID", "ACCEPTED", "WAITING_PICKUP", "DELIVERING");
        if (!allowed.contains(from)) {
            throw new BizException("当前订单状态（" + from + "）不可退款");
        }
        if (!transit(orderId, from, "REFUNDED", operator)) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更，请刷新后重试");
        }
        markCancel(orderId, (reason == null || reason.isBlank()) ? "平台退款" : reason.trim(), cancelBy);
        markPaymentRefunded(orderId);
        if (!"DELIVERED".equals(from)) {
            // 未送达前取消/退款回补库存与优惠券
            rollback(order);
        } else {
            // 已送达售后退款不虚增菜品库存，仅退回优惠券（若存在）
            couponService.revertCoupon(order.getUserCouponId());
            // 管理端强制退款已送达订单时，此时 transit() 已持有 orders 行锁，与售后工单审批/补差回调保持同向锁序（orders -> wallet_account）；
            // 先按当前读计算剩余可扣额，并在 deductMerchantRefundAllowNegative 内于 wallet_account 行锁下再次校验封顶，杜绝超额双扣
            if ("ADMIN".equalsIgnoreCase(cancelBy) && walletService != null && order.getMerchantId() != null) {
                BigDecimal baseIncome = order.getMerchantIncome() != null
                        ? order.getMerchantIncome().max(BigDecimal.ZERO)
                        : BigDecimal.ZERO;
                BigDecimal already = walletService.sumRefundDeductedForOrder(order.getMerchantId(), order.getOrderNo());
                BigDecimal deduct = baseIncome.subtract(already).max(BigDecimal.ZERO);
                if (deduct.compareTo(BigDecimal.ZERO) > 0) {
                    walletService.deductMerchantRefundAllowNegative(
                            order.getMerchantId(), deduct, baseIncome, order.getId(), order.getOrderNo(),
                            "平台管理端强制退款扣款（订单 " + order.getOrderNo() + "）");
                }
            }
        }
        // 在途订单退款后，重算接单骑手 work_status 并推送取消通知，避免骑手卡在 WORK_BUSY(2)
        Long notifyRiderUserId = null;
        if (order.getRiderId() != null && !"DELIVERED".equals(from)) {
            Rider rider = riderMapper.selectById(order.getRiderId());
            if (rider != null) {
                Long remainInFlight = ordersMapper.selectCount(new QueryWrapper<Orders>()
                        .eq("rider_id", rider.getId())
                        .in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING"));
                if ((remainInFlight == null || remainInFlight == 0L)
                        && Integer.valueOf(2).equals(rider.getWorkStatus())) {
                    Rider updRider = new Rider();
                    updRider.setId(rider.getId());
                    updRider.setWorkStatus(1);
                    riderMapper.updateById(updRider);
                }
                if (rider.getUserId() != null) {
                    notifyRiderUserId = rider.getUserId();
                    notificationService.notify(rider.getUserId(), "ORDER_STATUS", "配送订单已退款取消",
                            "订单 " + order.getOrderNo() + " 已退款取消，无需继续配送");
                }
            }
        }
        Merchant refundMerchant = order.getMerchantId() == null ? null : merchantMapper.selectById(order.getMerchantId());
        Long refundMerchantUserId = refundMerchant == null ? null : refundMerchant.getUserId();
        Long finalRiderUid = notifyRiderUserId;
        notificationService.notify(order.getUserId(), "ORDER_STATUS", "订单已退款",
                "您的订单 " + order.getOrderNo() + " 已完成退款（实付 ¥" + order.getPayAmount() + "），将原路退回");
        evictOrderCaches(order.getMerchantId(), !"DELIVERED".equals(from));
        runAfterCommit(() -> {
            wsPusher.unwatchOrder(orderId);
            if (finalRiderUid != null) {
                wsPusher.pushOrderStatus(finalRiderUid, orderId, order.getOrderNo(), from, "REFUNDED");
            }
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), from, "REFUNDED");
            if (refundMerchantUserId != null) {
                wsPusher.pushOrderStatus(refundMerchantUserId, orderId, order.getOrderNo(), from, "REFUNDED");
            }
        });
    }

    /** MQ 死信 / 兜底扫描：超时未支付自动取消（对照动态 sys_config 复核，避免 MQ 固定 TTL 提前关单） */
    @Transactional
    public void cancelOnTimeout(Long orderId) {
        Orders order = ordersMapper.selectById(orderId);
        if (order == null || !"PENDING_PAYMENT".equals(order.getStatus())) return;
        int payTimeoutMinutes = sysConfigService == null
                ? RabbitMQConfig.ORDER_PAY_TIMEOUT_MINUTES
                : Math.max(1, sysConfigService.getInt("order.pay_timeout_minutes", RabbitMQConfig.ORDER_PAY_TIMEOUT_MINUTES));
        if (order.getCreatedAt() != null
                && order.getCreatedAt().plusMinutes(payTimeoutMinutes).isAfter(LocalDateTime.now())) {
            log.info("order {} not yet expired under dynamic payTimeoutMinutes={}, skip early MQ cancel",
                    orderId, payTimeoutMinutes);
            return;
        }
        if (!transit(orderId, "PENDING_PAYMENT", "CANCELLED", "SYSTEM")) return;
        markCancel(orderId, "超时未支付，系统自动取消", "SYSTEM");
        markPaymentClosed(orderId);
        rollback(order);
        Merchant timeoutMerchant = order.getMerchantId() == null ? null : merchantMapper.selectById(order.getMerchantId());
        Long timeoutMerchantUserId = timeoutMerchant == null ? null : timeoutMerchant.getUserId();
        notificationService.notify(order.getUserId(), "ORDER_STATUS", "订单已取消",
                "订单 " + order.getOrderNo() + " 超时未支付已自动取消");
        evictOrderCaches(order.getMerchantId(), true);
        runAfterCommit(() -> {
            wsPusher.unwatchOrder(orderId);
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), "PENDING_PAYMENT", "CANCELLED");
            if (timeoutMerchantUserId != null) {
                wsPusher.pushOrderStatus(timeoutMerchantUserId, orderId, order.getOrderNo(), "PENDING_PAYMENT", "CANCELLED");
            }
        });
        log.info("order {} auto cancelled by timeout", orderId);
    }

    /**
     * 定时任务：支付后「待接单（PAID）」持续超过动态配置时长无人接单，
     * 自动取消并全额原路退款，同时在客服处（AI 客服 + IM 订单消息）发送退款提示。
     */
    @Transactional
    public void cancelOnAcceptTimeout(Long orderId) {
        Orders order = ordersMapper.selectById(orderId);
        if (order == null || !"PAID".equals(order.getStatus())) return;
        if (!transit(orderId, "PAID", "REFUNDED", "SYSTEM")) return;

        int acceptTimeoutMinutes = sysConfigService == null
                ? ORDER_ACCEPT_TIMEOUT_MINUTES
                : Math.max(1, sysConfigService.getInt("order.accept_timeout_minutes", ORDER_ACCEPT_TIMEOUT_MINUTES));
        String reason = "商家超过" + acceptTimeoutMinutes + "分钟未接单，系统自动取消并退款";
        markCancel(orderId, reason, "SYSTEM");
        markPaymentRefunded(orderId);
        rollback(order);

        Merchant m = merchantMapper.selectById(order.getMerchantId());
        String shopName = (m != null && m.getShopName() != null && !m.getShopName().isBlank())
                ? m.getShopName() : "商家";
        String payAmt = order.getPayAmount() == null
                ? "0.00"
                : order.getPayAmount().setScale(2, RoundingMode.HALF_UP).toPlainString();

        String csMessage = "很抱歉，您在「" + shopName + "」的订单（订单号：" + order.getOrderNo()
                + "，实付 ¥" + payAmt + "）因待接单超过 " + acceptTimeoutMinutes
                + " 分钟商家仍未接单，系统已自动取消并为您原路全额退款，请留意支付账户到账通知。如有疑问可随时联系客服处理~";

        Long acceptTimeoutMerchantUid = m == null ? null : m.getUserId();
        notificationService.notify(order.getUserId(), "ORDER_STATUS", "超时未接单已自动退款", csMessage);
        if (acceptTimeoutMerchantUid != null) {
            notificationService.notify(acceptTimeoutMerchantUid, "ORDER_STATUS", "订单超时未接单已取消",
                    "订单 " + order.getOrderNo() + " 超过 " + acceptTimeoutMinutes + " 分钟未接单，系统已自动取消并退款");
        }
        evictOrderCaches(order.getMerchantId(), true);
        runAfterCommit(() -> {
            wsPusher.unwatchOrder(orderId);
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), "PAID", "REFUNDED");
            if (acceptTimeoutMerchantUid != null) {
                wsPusher.pushOrderStatus(acceptTimeoutMerchantUid, orderId, order.getOrderNo(), "PAID", "REFUNDED");
            }
        });

        // 在客服处推送提示：同时写入 AI 智能客服会话与 IM 消息中心（后者会实时点亮底部「客服」红点）
        try {
            pushAiServiceMessage(order.getUserId(), csMessage);
        } catch (Exception e) {
            log.warn("order {} accept-timeout ai chat push failed: {}", orderId, e.getMessage());
        }
        try {
            imService.pushSystemOrderNotice(order, csMessage);
        } catch (Exception e) {
            log.warn("order {} accept-timeout im push failed: {}", orderId, e.getMessage());
        }
        log.info("order {} auto refunded due to merchant accept timeout ({}m)", orderId, ORDER_ACCEPT_TIMEOUT_MINUTES);
    }

    /** 向用户的 AI 智能客服持久化记录中追加一条客服提示消息 */
    private void pushAiServiceMessage(Long userId, String content) {
        List<ChatSession> list = chatSessionMapper.selectList(
                new QueryWrapper<ChatSession>().eq("user_id", userId).orderByDesc("created_at").last("limit 1"));
        ChatSession session;
        if (!list.isEmpty()) {
            session = list.get(0);
        } else {
            session = new ChatSession();
            session.setUserId(userId);
            session.setTitle("在线客服");
            chatSessionMapper.insert(session);
        }
        ChatMessage am = new ChatMessage();
        am.setSessionId(session.getId());
        am.setRole("assistant");
        am.setContent(content);
        chatMessageMapper.insert(am);
    }

    /* ================= 商户侧 ================= */

    @Transactional
    public void accept(Long merchantUserId, Long orderId) {
        Orders order = requireMerchantOrder(merchantUserId, orderId);
        if (!transit(orderId, "PAID", "ACCEPTED", "merchant:" + merchantUserId)) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更");
        }
        Orders upd = new Orders();
        upd.setId(orderId);
        upd.setAcceptTime(LocalDateTime.now());
        ordersMapper.updateById(upd);
        notificationService.notify(order.getUserId(), "ORDER_STATUS", "商家已接单",
                "订单 " + order.getOrderNo() + " 商家已接单，正在备餐");
        evictOrderCaches(order.getMerchantId(), false);
        runAfterCommit(() -> {
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), "PAID", "ACCEPTED");
            wsPusher.pushOrderStatus(merchantUserId, orderId, order.getOrderNo(), "PAID", "ACCEPTED");
        });
    }

    @Transactional
    public void reject(Long merchantUserId, Long orderId, String reason) {
        Orders order = requireMerchantOrder(merchantUserId, orderId);
        if (!transit(orderId, "PAID", "REFUNDED", "merchant:" + merchantUserId)) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更");
        }
        markCancel(orderId, "商家拒单：" + (reason == null ? "" : reason) + "（自动退款）", "MERCHANT");
        markPaymentRefunded(orderId);
        rollback(order);
        notificationService.notify(order.getUserId(), "ORDER_STATUS", "订单已退款",
                "很抱歉，订单 " + order.getOrderNo() + " 商家已拒单，支付金额将自动退回");
        evictOrderCaches(order.getMerchantId(), true);
        runAfterCommit(() -> {
            wsPusher.unwatchOrder(orderId);
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), "PAID", "REFUNDED");
            wsPusher.pushOrderStatus(merchantUserId, orderId, order.getOrderNo(), "PAID", "REFUNDED");
        });
    }

    /** 备餐完成：ACCEPTED → WAITING_PICKUP（不改动 rider_id；若已有骑手抢单则同步推送出餐提醒） */
    @Transactional
    public void ready(Long merchantUserId, Long orderId) {
        Orders order = requireMerchantOrder(merchantUserId, orderId);
        if (!transit(orderId, "ACCEPTED", "WAITING_PICKUP", "merchant:" + merchantUserId)) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更");
        }
        Long riderUid = null;
        if (order.getRiderId() != null) {
            Rider rider = riderMapper.selectById(order.getRiderId());
            if (rider != null) riderUid = rider.getUserId();
        }
        Long finalRiderUid = riderUid;
        evictOrderCaches(order.getMerchantId(), false);
        runAfterCommit(() -> {
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), "ACCEPTED", "WAITING_PICKUP");
            wsPusher.pushOrderStatus(merchantUserId, orderId, order.getOrderNo(), "ACCEPTED", "WAITING_PICKUP");
            if (finalRiderUid != null) {
                wsPusher.pushOrderStatus(finalRiderUid, orderId, order.getOrderNo(), "ACCEPTED", "WAITING_PICKUP");
            }
        });
    }

    /* ================= 查询 ================= */

    public Map<String, Object> myOrders(Long userId, String status, int page, int size) {
        return myOrders(userId, status, null, page, size);
    }

    public Map<String, Object> myOrders(Long userId, String status, String keyword, int page, int size) {
        QueryWrapper<Orders> qw = new QueryWrapper<Orders>().eq("user_id", userId);
        if (status != null && !status.isBlank()) {
            String s = status.trim();
            if ("IN_PROGRESS".equalsIgnoreCase(s)) {
                qw.in("status", IN_PROGRESS_STATUSES);
            } else if ("UNREVIEWED".equalsIgnoreCase(s)) {
                qw.eq("status", "DELIVERED")
                  .notInSql("id", "SELECT order_id FROM review WHERE user_id = " + userId);
            } else if ("REFUND_AFTER_SALE".equalsIgnoreCase(s)) {
                qw.in("status", List.of("CANCELLED", "REFUNDED"));
            } else if (s.contains(",")) {
                List<String> list = Arrays.stream(s.split(","))
                        .map(String::trim)
                        .filter(x -> !x.isEmpty())
                        .toList();
                if (!list.isEmpty()) qw.in("status", list);
            } else {
                qw.eq("status", s);
            }
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            List<Long> matchedMerchantIds = merchantMapper.selectList(
                    new QueryWrapper<Merchant>().like("shop_name", kw).select("id"))
                    .stream().map(Merchant::getId).toList();
            List<Long> matchedOrderIds = orderItemMapper.selectList(
                    new QueryWrapper<OrderItem>().like("dish_name", kw).select("order_id"))
                    .stream().map(OrderItem::getOrderId).distinct().toList();
            qw.and(w -> {
                w.like("order_no", kw);
                if (!matchedMerchantIds.isEmpty()) w.or().in("merchant_id", matchedMerchantIds);
                if (!matchedOrderIds.isEmpty()) w.or().in("id", matchedOrderIds);
            });
        }
        qw.orderByDesc("created_at");
        return pageWithDetail(qw, page, size);
    }

    public Map<String, Object> merchantOrders(Long merchantUserId, String status, int page, int size) {
        return merchantOrders(merchantUserId, status, null, page, size);
    }

    public Map<String, Object> merchantOrders(Long merchantUserId, String status, String keyword, int page, int size) {
        Merchant m = merchantOfUser(merchantUserId);
        QueryWrapper<Orders> qw = new QueryWrapper<Orders>().eq("merchant_id", m.getId());
        if (status != null && !status.isBlank()) {
            String s = status.trim();
            if (s.contains(",")) {
                List<String> list = Arrays.stream(s.split(","))
                        .map(String::trim).filter(x -> !x.isEmpty()).toList();
                if (!list.isEmpty()) qw.in("status", list);
            } else {
                qw.eq("status", s);
            }
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            qw.and(w -> w.like("order_no", kw).or().like("remark", kw).or().like("address_snapshot", kw));
        }
        qw.orderByDesc("created_at");
        return pageWithDetail(qw, page, size);
    }

    /**
     * 能否查看 / 上报该订单的骑手位置。
     *
     * <p>WebSocket 的 SUBSCRIBE_ORDER 与 LOCATION_REPORT 都必须过这一关。
     * 原来这两条通道不做任何校验，等于「登录即可订阅任意订单看他人骑手坐标」，
     * 且「任意账号可往任意订单注入假坐标」。HTTP 的 POST /api/rider/location 同理。
     *
     * <p>口径与 {@link #detail} 一致：下单用户 / 该店商家 / 该单骑手 / 管理员。
     */
    public boolean canTrack(Long userId, Long orderId) {
        if (userId == null || orderId == null) return false;
        Orders o = ordersMapper.selectById(orderId);
        if (o == null) return false;
        User u = userMapper.selectById(userId);
        if (u == null) return false;
        if (Objects.equals(o.getUserId(), userId)) return true;
        if ("ADMIN".equals(u.getRole())) return true;
        if ("MERCHANT".equals(u.getRole())) {
            Merchant m = mOf(userId);
            return m != null && Objects.equals(m.getId(), o.getMerchantId());
        }
        if ("RIDER".equals(u.getRole())) {
            Rider r = riderOfUser(userId);
            return r != null && Objects.equals(o.getRiderId(), r.getId());
        }
        return false;
    }

    public Map<String, Object> detail(Long userId, Long orderId) {
        Orders order = ordersMapper.selectById(orderId);
        if (order == null) throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        // 越权校验：用户本人 / 商家本人 / 骑手本人 / 管理员
        User u = userMapper.selectById(userId);
        String role = u == null ? null : u.getRole();
        boolean ok = order.getUserId().equals(userId)
                || ("MERCHANT".equals(role) && mOf(u.getId()) != null && mOf(u.getId()).getId().equals(order.getMerchantId()))
                || ("RIDER".equals(role) && order.getRiderId() != null
                    && riderOfUser(userId) != null && order.getRiderId().equals(riderOfUser(userId).getId()))
                || "ADMIN".equals(role);
        if (!ok) throw new BizException(ResultCode.FORBIDDEN, "无权查看该订单");

        Map<String, Object> vo = toVo(order);
        vo.put("items", orderItemMapper.selectList(new QueryWrapper<OrderItem>().eq("order_id", orderId)));
        vo.put("reviewed", reviewMapper.selectCount(new QueryWrapper<Review>().eq("order_id", orderId)) > 0);
        vo.put("statusLogs", statusLogMapper.selectList(
                new QueryWrapper<OrderStatusLog>().eq("order_id", orderId).orderByAsc("created_at")));
        Merchant m = merchantMapper.selectById(order.getMerchantId());
        if (m != null) {
            vo.put("merchantName", m.getShopName());
            Map<String, Object> mm = new LinkedHashMap<>();
            mm.put("id", m.getId());
            mm.put("shopName", m.getShopName());
            mm.put("phone", m.getPhone());
            mm.put("address", m.getAddress());
            mm.put("lng", m.getLng());
            mm.put("lat", m.getLat());
            vo.put("merchant", mm);
        }
        // 容错解析地址快照（兼容非 JSON 历史脏数据，并自动折叠重复省市区前缀）
        vo.put("address", parseAddressSnapshot(order.getAddressSnapshot()));
        if (order.getRiderId() != null) {
            Rider r = riderMapper.selectById(order.getRiderId());
            if (r != null) {
                Map<String, Object> rm = new LinkedHashMap<>();
                rm.put("realName", r.getRealName());
                rm.put("phone", r.getPhone());
                rm.put("vehicle", r.getVehicle());
                vo.put("rider", rm);
            }
        }
        return vo;
    }

    /* ================= 骑手侧状态推进（由 RiderService 调用） ================= */

    @Transactional(rollbackFor = Exception.class)
    public void grabOrder(Long orderId, Long riderId) {
        Orders before = ordersMapper.selectById(orderId);
        if (before == null) {
            throw new BizException(ResultCode.GRAB_FAILED, "订单不存在或已取消");
        }
        String prevStatus = before.getStatus();
        // 解耦商家备餐状态与骑手抢单：仅原子绑定 rider_id，不强行跳态到 WAITING_PICKUP，避免打断商家「备餐完成」按钮
        int rows = ordersMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Orders>()
                        .set("rider_id", riderId)
                        .eq("id", orderId)
                        .isNull("rider_id")
                        .in("status", "ACCEPTED", "WAITING_PICKUP"));
        if (rows == 0) {
            throw new BizException(ResultCode.GRAB_FAILED, "手慢了，订单已被其他骑手接取或已取消");
        }
        logStatus(orderId, prevStatus, prevStatus, "rider:" + riderId);
        Long grabMerchantUid = resolveMerchantUserId(before.getMerchantId());
        notificationService.notify(before.getUserId(), "ORDER_STATUS", "骑手已接单",
                "订单 " + before.getOrderNo() + " 已有骑手接单");
        runAfterCommit(() -> {
            wsPusher.pushOrderStatus(before.getUserId(), orderId, before.getOrderNo(), prevStatus, prevStatus);
            if (grabMerchantUid != null) {
                wsPusher.pushOrderStatus(grabMerchantUid, orderId, before.getOrderNo(), prevStatus, prevStatus);
            }
        });
    }

    @Transactional(rollbackFor = Exception.class)
    public void pickup(Long orderId, Long riderId) {
        Orders order = requireRiderOrder(orderId, riderId);
        String fromStatus = order.getStatus();
        // 兼容商家已点「备餐完成」(WAITING_PICKUP) 与商家忘点但骑手已到店拿到餐 (ACCEPTED) 两种情况，单条 SQL 原子推进
        int rows = ordersMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Orders>()
                        .set("status", "DELIVERING")
                        .set("pickup_time", LocalDateTime.now())
                        .eq("id", orderId)
                        .eq("rider_id", riderId)
                        .in("status", "ACCEPTED", "WAITING_PICKUP"));
        if (rows == 0) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更");
        }
        if ("ACCEPTED".equals(fromStatus)) {
            logStatus(orderId, "ACCEPTED", "WAITING_PICKUP", "rider:" + riderId + "(auto-ready)");
            logStatus(orderId, "WAITING_PICKUP", "DELIVERING", "rider:" + riderId);
        } else {
            logStatus(orderId, fromStatus == null ? "WAITING_PICKUP" : fromStatus, "DELIVERING", "rider:" + riderId);
        }
        String fromVal = fromStatus == null ? "WAITING_PICKUP" : fromStatus;
        Long pickupMerchantUid = resolveMerchantUserId(order.getMerchantId());
        runAfterCommit(() -> {
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), fromVal, "DELIVERING");
            if (pickupMerchantUid != null) {
                wsPusher.pushOrderStatus(pickupMerchantUid, orderId, order.getOrderNo(), fromVal, "DELIVERING");
            }
        });
    }

    @Transactional(rollbackFor = Exception.class)
    public void deliver(Long orderId, Long riderId) {
        Orders order = requireRiderOrder(orderId, riderId);
        if (!transit(orderId, "DELIVERING", "DELIVERED", "rider:" + riderId)) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更");
        }
        order.setStatus("DELIVERED");
        Orders upd = new Orders();
        upd.setId(orderId);
        upd.setDeliveredTime(LocalDateTime.now());
        ordersMapper.updateById(upd);
        // 销量原子累加（禁止全字段 updateById，避免覆盖并发下单刚扣减的 dish.stock）
        merchantMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Merchant>()
                        .setSql("monthly_sales = IFNULL(monthly_sales, 0) + 1")
                        .eq("id", order.getMerchantId()));
        for (OrderItem oi : orderItemMapper.selectList(new QueryWrapper<OrderItem>().eq("order_id", orderId))) {
            int qty = oi.getQuantity() == null ? 0 : oi.getQuantity();
            if (qty > 0) {
                dishMapper.update(null,
                        new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Dish>()
                                .setSql("monthly_sales = IFNULL(monthly_sales, 0) + " + qty)
                                .eq("id", oi.getDishId()));
            }
        }
        // 原子累加骑手今日接单数
        if (riderId != null) {
            riderMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Rider>()
                            .setSql("today_orders = IFNULL(today_orders, 0) + 1")
                            .eq("id", riderId));
        }
        // 订单送达自动将商家经营收入与骑手配送收入结算入统一钱包（幂等防重）
        if (walletService != null) {
            walletService.settleOrderIncome(order);
        }
        Long deliverMerchantUid = resolveMerchantUserId(order.getMerchantId());
        notificationService.notify(order.getUserId(), "ORDER_STATUS", "订单已送达",
                "订单 " + order.getOrderNo() + " 已送达，欢迎评价");
        evictOrderCaches(order.getMerchantId(), true);
        runAfterCommit(() -> {
            wsPusher.pushOrderStatus(order.getUserId(), orderId, order.getOrderNo(), "DELIVERING", "DELIVERED");
            if (deliverMerchantUid != null) {
                wsPusher.pushOrderStatus(deliverMerchantUid, orderId, order.getOrderNo(), "DELIVERING", "DELIVERED");
            }
        });
    }

    /** 若存在活跃事务，则将副作用（WS 推送 / Redis 回补）延迟至事务提交后执行，避免前端读旧快照或回滚产生脏推 */
    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        action.run();
                    } catch (Exception e) {
                        log.warn("[OrderTx] afterCommit callback failed: {}", e.getMessage());
                    }
                }
            });
        } else {
            action.run();
        }
    }

    private Long resolveMerchantUserId(Long merchantId) {
        if (merchantId == null) return null;
        Merchant m = merchantMapper.selectById(merchantId);
        return m == null ? null : m.getUserId();
    }

    /* ================= 内部工具 ================= */

    /** 库存 Lua：返回0成功；-1不足；-2缓存未初始化（先加载再重试） */
    private static final DefaultRedisScript<Long> STOCK_SCRIPT = new DefaultRedisScript<>(
            "local s = tonumber(redis.call('GET', KEYS[1])) " +
            "if s == nil then return -2 end " +
            "if s < tonumber(ARGV[1]) then return -1 end " +
            "redis.call('DECRBY', KEYS[1], ARGV[1]) return 0", Long.class);

    /** 库存回补 Lua：仅当缓存 Key 存在时自增，避免未缓存/已过期时凭空建出一个只有回补量的脏 Key */
    private static final DefaultRedisScript<Long> RESTORE_STOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('EXISTS', KEYS[1]) == 1 then " +
            "  return redis.call('INCRBY', KEYS[1], ARGV[1]) " +
            "end " +
            "return -1", Long.class);

    /**
     * 扣减库存：返回 0 表示 Redis+DB 均已扣减；返回 1 表示 Redis 离线已降级仅扣 DB；返回 -1 表示库存不足。
     */
    private long deductStock(long dishId, int qty) {
        String key = "dish:stock:" + dishId;
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            return deductStockDbOnly(dishId, qty);
        }
        Long r;
        try {
            // 若该菜品在 Redis 离线期间发生过 DB 库存变动，先清掉可能滞留的旧库存键令其从 DB 权威重载
            if (com.waimai.common.cache.HotCache.consumeStockDirty(dishId)) {
                redis.delete(key);
            }
            r = redis.execute(STOCK_SCRIPT, List.of(key), String.valueOf(qty));
            if (r != null && r == -2) {
                Dish d = dishMapper.selectById(dishId);
                if (d == null) return -1;
                // 用 setIfAbsent + 30 分钟 TTL 避免并发冷加载覆盖与长期滞留
                redis.opsForValue().setIfAbsent(key, String.valueOf(d.getStock()), Duration.ofMinutes(30));
                r = redis.execute(STOCK_SCRIPT, List.of(key), String.valueOf(qty));
            }
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            if (com.waimai.common.cache.HotCache.RedisCircuit.isConnectionFailure(e)) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                log.warn("[Stock] Redis 不可用，降级为 MySQL 原子 CAS 扣库存 dishId={} qty={}", dishId, qty);
                return deductStockDbOnly(dishId, qty);
            }
            throw e;
        }
        if (r != null && r == 0) {
            // 标记该菜品处于活跃扣库存事务中，防止定时库存对账在提交前把 Redis 覆写回旧高值
            try {
                redis.opsForValue().set("dish:stock:busy:" + dishId, "1", Duration.ofSeconds(10));
            } catch (Exception ignored) { }
            // Redis 扣成功，CAS 同步扣 DB：WHERE stock >= qty 防止 Redis/DB 不一致时 DB 层超卖
            int affected = dishMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Dish>()
                    .setSql("stock = stock - " + qty)
                    .eq("id", dishId)
                    .ge("stock", qty));
            if (affected == 0) {
                // DB 库存已不足（Redis 与 DB 出现偏差），回补 Redis 并返回失败
                try {
                    redis.execute(RESTORE_STOCK_SCRIPT, List.of(key), String.valueOf(qty));
                } catch (Exception ignored) { }
                log.warn("[Stock] DB stock insufficient after Redis deduct, dishId={}, qty={}", dishId, qty);
                return -1;
            }
        }
        return r == null ? -1 : r;
    }

    /** Redis 离线时的权威降级：直接走 MySQL 原子条件更新 WHERE stock >= qty，绝不超卖；返回 1 表示仅扣 DB */
    private long deductStockDbOnly(long dishId, int qty) {
        int affected = dishMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Dish>()
                        .setSql("stock = stock - " + qty)
                        .eq("id", dishId)
                        .ge("stock", qty));
        if (affected > 0) {
            com.waimai.common.cache.HotCache.markStockDirty(dishId);
            return 1L;
        }
        return -1L;
    }

    public void restoreStock(long dishId, int qty) {
        // 先回补 DB，再在事务提交后同步 Redis（若离线期扣过库则删键令其从 DB 重载，避免虚增库存）
        dishMapper.update(null,
            new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Dish>()
                .setSql("stock = stock + " + qty)
                .eq("id", dishId));
        runAfterCommit(() -> restoreRedisStockOnly(dishId, qty));
    }

    /** 仅回补 Redis 缓存库存（用于事务回滚/撤单回调：MySQL 库存已由数据库处理，绝不重复加 DB） */
    private void restoreRedisStockOnly(long dishId, int qty) {
        if (qty <= 0) return;
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            com.waimai.common.cache.HotCache.markStockDirty(dishId);
            return;
        }
        String key = "dish:stock:" + dishId;
        try {
            if (com.waimai.common.cache.HotCache.consumeStockDirty(dishId)) {
                // 离线期间 DB 已变动过，直接删除旧 Redis 键让下次下单懒加载 DB 最新值，杜绝 INCRBY 虚增
                redis.delete(key);
            } else {
                redis.execute(RESTORE_STOCK_SCRIPT, List.of(key), String.valueOf(qty));
            }
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            com.waimai.common.cache.HotCache.markStockDirty(dishId);
            log.warn("[Stock] 事务回滚回补 Redis 库存失败 dishId={} qty={} err={}", dishId, qty, e.getMessage());
        }
    }

    /** 取消/拒单/退款统一回滚：回补库存 + 释放优惠券 */
    private void rollback(Orders order) {
        for (OrderItem oi : orderItemMapper.selectList(new QueryWrapper<OrderItem>().eq("order_id", order.getId()))) {
            restoreStock(oi.getDishId(), oi.getQuantity());
        }
        if (order.getUserCouponId() != null) couponService.revertCoupon(order.getUserCouponId());
    }

    private void markCancel(Long orderId, String reason, String by) {
        Orders upd = new Orders();
        upd.setId(orderId);
        upd.setCancelReason(reason);
        upd.setCancelBy(by);
        ordersMapper.updateById(upd);
    }

    /** 条件状态迁移（乐观锁），成功返回 true */
    public boolean transit(Long orderId, String from, String to, String operator) {
        int rows = ordersMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Orders>()
                        .set("status", to)
                        .eq("id", orderId)
                        .eq("status", from));
        if (rows > 0) {
            logStatus(orderId, from, to, operator);
            return true;
        }
        return false;
    }

    private void logStatus(Long orderId, String from, String to, String operator) {
        OrderStatusLog logRow = new OrderStatusLog();
        logRow.setOrderId(orderId);
        logRow.setFromStatus(from);
        logRow.setToStatus(to);
        logRow.setOperator(operator);
        statusLogMapper.insert(logRow);
    }

    private String getStatus(Long orderId) {
        return ordersMapper.selectById(orderId).getStatus();
    }

    /**
     * 退款落库：订单迁移到 REFUNDED 后，通过 {@link PaymentClient#refund} 发起渠道退款并更新支付单（幂等）。
     * 无 SUCCESS 支付单时静默返回（兼容历史订单）。
     */
    private void markPaymentRefunded(Long orderId) {
        Payment p = paymentMapper.selectOne(new QueryWrapper<Payment>()
                .eq("order_id", orderId)
                .eq("status", "SUCCESS")
                .orderByDesc("id")
                .last("LIMIT 1"));
        if (p == null || "REFUNDED".equals(p.getStatus())) return;
        PaymentClient.RefundResult res = paymentClient.refund(p);
        if (res == null || !res.success()) {
            String msg = res == null ? "网关未返回结果" : res.message();
            throw new BizException("支付网关退款失败：" + msg);
        }
        p.setStatus("REFUNDED");
        p.setRefundNo(res.refundNo());
        p.setRefundAmount(p.getAmount());
        p.setRefundTime(LocalDateTime.now());
        paymentMapper.updateById(p);
        log.info("[Pay] 退款落库 orderId={} refundNo={}", orderId, p.getRefundNo());
    }

    /** 订单超时取消后，把未支付的 CREATED 支付单置为 CLOSED（与网关回调的迟到通知互斥兜底） */
    private void markPaymentClosed(Long orderId) {
        Payment p = paymentMapper.selectOne(new QueryWrapper<Payment>()
                .eq("order_id", orderId)
                .eq("status", "CREATED")
                .orderByDesc("id")
                .last("LIMIT 1"));
        if (p == null) return;
        p.setStatus("CLOSED");
        p.setFailReason("订单超时未支付，系统自动取消");
        paymentMapper.updateById(p);
    }

    private List<Map<String, Object>> itemsOfCart(Long userId, Long merchantId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> item : cartService.listItems(userId)) {
            if (String.valueOf(item.get("merchantId")).equals(String.valueOf(merchantId))) {
                result.add(item);
            }
        }
        return result;
    }

    private int qtyOf(List<Map<String, Object>> items, Long dishId) {
        for (Map<String, Object> item : items) {
            if (((Number) item.get("dishId")).longValue() == dishId) {
                return ((Number) item.get("quantity")).intValue();
            }
        }
        return 1;
    }

    private BigDecimal sumDishAmount(List<Map<String, Object>> items) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Map<String, Object> item : items) {
            BigDecimal price = new BigDecimal(String.valueOf(item.get("price")));
            sum = sum.add(price.multiply(BigDecimal.valueOf(((Number) item.get("quantity")).intValue())));
        }
        return sum;
    }

    private record UserCouponMeta(BigDecimal discount) { }

    private UserCouponMeta loadCoupon(Long userCouponId, Long userId, Long merchantId, BigDecimal dishAmount) {
        var ucs = couponService.usable(userId, merchantId, dishAmount);
        for (Map<String, Object> c : ucs) {
            if (String.valueOf(c.get("userCouponId")).equals(String.valueOf(userCouponId))) {
                return new UserCouponMeta((BigDecimal) c.get("discountedAmount"));
            }
        }
        throw new BizException(ResultCode.COUPON_INVALID, "优惠券不可用");
    }

    private Merchant requireMerchant(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null || !Integer.valueOf(1).equals(m.getAuditStatus())) throw new BizException("商家不存在或未过审");
        return m;
    }

    private Merchant merchantOfUser(Long merchantUserId) {
        Merchant m = mOf(merchantUserId);
        if (m == null) throw new BizException(ResultCode.FORBIDDEN, "非商户账号");
        return m;
    }

    private Merchant mOf(Long userId) {
        return merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", userId));
    }

    private Rider riderOfUser(Long userId) {
        return riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", userId));
    }

    public Orders requireOwned(Long orderId, Long userId) {
        Orders o = ordersMapper.selectById(orderId);
        if (o == null || !o.getUserId().equals(userId)) throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        return o;
    }

    /** 带行锁的归属校验（用于并发 precreate 串行化，防止同订单创建多张 CREATED 支付单） */
    public Orders requireOwnedForUpdate(Long orderId, Long userId) {
        Orders o = ordersMapper.selectOne(new QueryWrapper<Orders>()
                .eq("id", orderId)
                .last("FOR UPDATE"));
        if (o == null) o = ordersMapper.selectById(orderId);
        if (o == null || !o.getUserId().equals(userId)) throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        return o;
    }

    private Orders requireMerchantOrder(Long merchantUserId, Long orderId) {
        Merchant m = merchantOfUser(merchantUserId);
        Orders o = ordersMapper.selectById(orderId);
        if (o == null || !o.getMerchantId().equals(m.getId())) throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        return o;
    }

    private Orders requireRiderOrder(Long orderId, Long riderId) {
        Orders o = ordersMapper.selectById(orderId);
        if (o == null || o.getRiderId() == null || !o.getRiderId().equals(riderId)) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        return o;
    }

    private Map<String, Object> pageWithDetail(QueryWrapper<Orders> qw, int page, int size) {
        Page<Orders> p = ordersMapper.selectPage(new Page<>(page, size), qw);
        List<Orders> rows = p.getRecords();
        List<Map<String, Object>> records = new ArrayList<>();
        if (rows.isEmpty()) {
            return Map.of("records", records, "total", p.getTotal(), "pages", p.getPages());
        }

        // 批量取商家，避免 N+1（订单列表页要显示店铺名）
        Set<Long> merchantIds = new HashSet<>();
        for (Orders o : rows) if (o.getMerchantId() != null) merchantIds.add(o.getMerchantId());
        Map<Long, Merchant> merchantMap = com.waimai.common.util.BatchLoaders.mapById(
                merchantMapper, merchantIds, Merchant::getId);

        // 一次性把订单商品捞出来（按 orderId 分组），同时批量补充菜品实拍图供用户端订单卡片展示
        Set<Long> orderIds = new HashSet<>();
        for (Orders o : rows) orderIds.add(o.getId());
        Map<Long, List<OrderItem>> itemsByOrder = new HashMap<>();
        Map<Long, Integer> itemCount = new HashMap<>();
        Set<Long> dishIds = new HashSet<>();
        for (OrderItem oi : orderItemMapper.selectList(
                new QueryWrapper<OrderItem>().in("order_id", orderIds).orderByAsc("id"))) {
            itemsByOrder.computeIfAbsent(oi.getOrderId(), k -> new ArrayList<>()).add(oi);
            int q = oi.getQuantity() == null ? 1 : oi.getQuantity();
            itemCount.merge(oi.getOrderId(), q, Integer::sum);
            if (oi.getDishId() != null) dishIds.add(oi.getDishId());
        }
        Map<Long, String> dishImages = new HashMap<>();
        if (!dishIds.isEmpty()) {
            for (Dish d : dishMapper.selectBatchIds(dishIds)) {
                if (d.getImage() != null && !d.getImage().isBlank()) {
                    dishImages.put(d.getId(), d.getImage());
                }
            }
        }

        // 批量判断「是否已评价」：仅投影 order_id 一列，减少回表数据传输
        Set<Long> reviewed = new HashSet<>();
        for (Review r : reviewMapper.selectList(new QueryWrapper<Review>().select("order_id").in("order_id", orderIds))) {
            reviewed.add(r.getOrderId());
        }

        for (Orders o : rows) {
            Map<String, Object> vo = toVo(o);
            Merchant m = merchantMap.get(o.getMerchantId());
            vo.put("merchantName", m != null ? m.getShopName() : null);
            vo.put("merchantLogo", m != null ? m.getLogo() : null);
            vo.put("merchantRating", m != null ? m.getRating() : null);
            vo.put("reviewed", reviewed.contains(o.getId()));
            vo.put("itemCount", itemCount.getOrDefault(o.getId(), 0));
            // 地址快照是 JSON，容错解析并输出可读文本，防止单条脏数据拖垮整个订单列表
            Map<String, Object> addr = parseAddressSnapshot(o.getAddressSnapshot());
            if (addr != null) {
                vo.put("address", addr);
                vo.put("addressText", addr.get("detail") == null ? "" : String.valueOf(addr.get("detail")));
            }
            List<OrderItem> oItems = itemsByOrder.getOrDefault(o.getId(), List.of());
            List<Map<String, Object>> enrichedItems = new ArrayList<>(oItems.size());
            List<String> previewImages = new ArrayList<>();
            for (OrderItem oi : oItems) {
                Map<String, Object> im = new LinkedHashMap<>();
                im.put("dishId", oi.getDishId());
                im.put("dishName", oi.getDishName());
                im.put("price", oi.getPrice());
                im.put("quantity", oi.getQuantity());
                im.put("specText", oi.getSpecText());
                String img = dishImages.get(oi.getDishId());
                im.put("image", img);
                if (img != null && previewImages.size() < 3) previewImages.add(img);
                enrichedItems.add(im);
            }
            vo.put("items", enrichedItems);
            vo.put("previewImages", previewImages);
            vo.put("coverImage", !previewImages.isEmpty() ? previewImages.get(0) : (m != null ? m.getLogo() : null));
            records.add(vo);
        }
        return Map.of("records", records, "total", p.getTotal(), "pages", p.getPages());
    }

    private Map<String, Object> toVo(Orders o) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", o.getId());
        vo.put("orderNo", o.getOrderNo());
        vo.put("userId", o.getUserId());
        vo.put("merchantId", o.getMerchantId());
        vo.put("riderId", o.getRiderId());
        vo.put("dishAmount", o.getDishAmount());
        vo.put("deliveryFee", o.getDeliveryFee());
        vo.put("packageFee", o.getPackageFee());
        vo.put("discountAmount", o.getDiscountAmount());
        vo.put("payAmount", o.getPayAmount());
        // 距离与分账：商家/骑手端看配送距离，管理端看收入构成
        vo.put("distanceKm", o.getDistanceKm());
        vo.put("merchantIncome", o.getMerchantIncome());
        vo.put("riderIncome", o.getRiderIncome());
        vo.put("platformIncome", o.getPlatformIncome());
        vo.put("status", o.getStatus());
        vo.put("remark", o.getRemark());
        vo.put("payTime", o.getPayTime());
        vo.put("acceptTime", o.getAcceptTime());
        vo.put("pickupTime", o.getPickupTime());
        vo.put("deliveredTime", o.getDeliveredTime());
        vo.put("cancelReason", o.getCancelReason());
        vo.put("createdAt", o.getCreatedAt());
        // 待支付订单的支付截止时间：支付页倒计时用。
        // 与 MQ 延迟队列的 TTL 共用同一个常量，避免两边对不上。
        if ("PENDING_PAYMENT".equals(o.getStatus()) && o.getCreatedAt() != null) {
            int payTimeoutMinutes = Math.max(1, sysConfigService.getInt("order.pay_timeout_minutes", RabbitMQConfig.ORDER_PAY_TIMEOUT_MINUTES));
            LocalDateTime deadline = o.getCreatedAt().plusMinutes(payTimeoutMinutes);
            vo.put("payDeadline", deadline);
            vo.put("payRemainSeconds",
                    Math.max(0, Duration.between(LocalDateTime.now(), deadline).getSeconds()));
        }
        return vo;
    }

    /** 容错解析地址快照 JSON 并折叠重复行政区前缀；非 JSON 脏数据安全降级不抛异常 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseAddressSnapshot(String snap) {
        if (snap == null || snap.isBlank()) return null;
        try {
            Map<String, Object> parsed = JsonUtil.fromJson(snap, Map.class);
            if (parsed == null) return null;
            Map<String, Object> copy = new LinkedHashMap<>(parsed);
            Object d = copy.get("detail");
            if (d != null) {
                copy.put("detail", AdminService.dedupRegionPrefix(String.valueOf(d)));
            }
            return copy;
        } catch (Exception e) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("detail", AdminService.dedupRegionPrefix(snap));
            return fallback;
        }
    }

    /** 拼接省市区与详细地址：逐级从左到右剥离 detail 开头已包含的省/市/区片段，彻底杜绝直辖市/区名/空市重复拼接 */
    static String joinAddressNoDup(String province, String city, String district, String detail) {
        String p = province == null ? "" : province.trim();
        String c = city == null ? "" : city.trim();
        String d = district == null ? "" : district.trim();
        String dt = detail == null ? "" : detail.trim();

        // 构造去重后的有序行政区段（处理直辖市 province == city）
        List<String> segs = new ArrayList<>(3);
        if (!p.isEmpty()) segs.add(p);
        if (!c.isEmpty() && !segs.contains(c)) segs.add(c);
        if (!d.isEmpty() && !segs.contains(d)) segs.add(d);

        // 逐级剥离 detail 开头重复出现的省/市/区片段
        String rest = dt;
        boolean stripped = true;
        while (stripped && !rest.isEmpty()) {
            stripped = false;
            for (String seg : segs) {
                if (rest.startsWith(seg)) {
                    rest = rest.substring(seg.length()).trim();
                    stripped = true;
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String seg : segs) sb.append(seg);
        sb.append(rest);
        return AdminService.dedupRegionPrefix(sb.toString());
    }
}
