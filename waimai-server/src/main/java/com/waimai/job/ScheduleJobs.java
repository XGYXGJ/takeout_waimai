package com.waimai.job;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.ai.engine.BehaviorStatsService;
import com.waimai.config.RabbitMQConfig;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import com.waimai.service.BidHallService;
import com.waimai.service.OrderService;
import com.waimai.service.SysConfigService;
import com.waimai.service.TrackService;
import com.waimai.websocket.WsPusher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 定时任务：ItemCF 相似度、用户画像、销量日聚合、竞价日预算重置、优惠券过期、
 * 超时未支付订单兜底取消（MQ 不可用时的最后防线）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduleJobs {

    private final UserBehaviorMapper userBehaviorMapper;
    private final DishMapper dishMapper;
    private final DishSalesDailyMapper dishSalesDailyMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrdersMapper ordersMapper;
    private final BidCampaignMapper bidCampaignMapper;
    private final UserCouponMapper userCouponMapper;
    private final CouponMapper couponMapper;
    private final StringRedisTemplate redis;
    private final OrderService orderService;
    private final TrackService trackService;
    private final BidHallService bidHallService;
    private final WsPusher wsPusher;
    private final BehaviorStatsService behaviorStatsService;
    private final SysConfigService sysConfigService;

    /* ---------- ItemCF 相似度（每日 3:00 兜底刷新；启动与每小时批处理亦会同步更新） ---------- */

    @Scheduled(cron = "0 0 3 * * ?")
    public void computeItemSimilarity() {
        log.info("[job] ItemCF similarity start");
        int dishes = behaviorStatsService.computeItemSimilarityBatch();
        log.info("[job] ItemCF similarity done, dishes={}", dishes);
    }

    /* ---------- UserCF 协同过滤与用户画像（每小时整点） ---------- */

    @Scheduled(cron = "0 0 * * * ?")
    public void runUserCfHourly() {
        try {
            behaviorStatsService.runUserCfBatch();
        } catch (Exception e) {
            log.warn("[job] UserCF 定时批处理失败：{}", e.getMessage());
        }
    }

    /* ---------- 销量日聚合（每日 1:00） ---------- */

    @Scheduled(cron = "0 0 1 * * ?")
    public void aggregateDailySales() {
        log.info("[job] daily sales aggregate start");
        LocalDate yesterday = LocalDate.now().minusDays(1);
        // 昨日完成的订单（使用 delivered_time 而非 updated_at，避免历史单修改字段后重复计入昨日销量）
        List<Orders> orders = ordersMapper.selectList(new QueryWrapper<Orders>()
                .eq("status", "DELIVERED")
                .ge("delivered_time", yesterday.atStartOfDay())
                .lt("delivered_time", LocalDate.now().atStartOfDay()));
        Map<Long, int[]> agg = new HashMap<>(); // dishId -> [qty, amount(分)]
        for (Orders o : orders) {
            for (OrderItem oi : orderItemMapper.selectList(
                    new QueryWrapper<OrderItem>().eq("order_id", o.getId()))) {
                int[] v = agg.computeIfAbsent(oi.getDishId(), k -> new int[2]);
                v[0] += oi.getQuantity();
                v[1] += oi.getPrice().multiply(java.math.BigDecimal.valueOf(oi.getQuantity()))
                        .multiply(java.math.BigDecimal.valueOf(100)).intValue();
            }
        }
        for (Map.Entry<Long, int[]> e : agg.entrySet()) {
            Dish d = dishMapper.selectById(e.getKey());
            if (d == null) continue;
            java.math.BigDecimal amt = java.math.BigDecimal.valueOf(e.getValue()[1])
                    .divide(java.math.BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP);
            DishSalesDaily exist = dishSalesDailyMapper.selectOne(new QueryWrapper<DishSalesDaily>()
                    .eq("dish_id", e.getKey()).eq("stat_date", yesterday));
            if (exist != null) {
                exist.setQuantity(e.getValue()[0]);
                exist.setAmount(amt);
                dishSalesDailyMapper.updateById(exist);
            } else {
                DishSalesDaily s = new DishSalesDaily();
                s.setMerchantId(d.getMerchantId());
                s.setDishId(e.getKey());
                s.setStatDate(yesterday);
                s.setQuantity(e.getValue()[0]);
                s.setAmount(amt);
                dishSalesDailyMapper.insert(s);
            }
        }
        log.info("[job] daily sales aggregate done, dishes={}", agg.size());
    }

    /* ---------- 竞价日预算重置（每日 0:00） ---------- */

    @Scheduled(cron = "0 0 0 * * ?")
    public void resetBidBudget() {
        // 包含生效与暂停的所有计划：当日暂停次日恢复时同样应归零今日消耗
        int rows = bidCampaignMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<BidCampaign>()
                        .set("today_spent", java.math.BigDecimal.ZERO)
                        .gt("today_spent", java.math.BigDecimal.ZERO));
        log.info("[job] bid budget reset done, campaigns={}", rows);
    }

    /* ---------- 优惠券过期（每日 4:00） ---------- */

    @Scheduled(cron = "0 0 4 * * ?")
    public void expireCoupons() {
        LocalDateTime now = LocalDateTime.now();
        List<UserCoupon> list = userCouponMapper.selectList(
                new QueryWrapper<UserCoupon>().eq("status", 0));
        int cnt = 0;
        for (UserCoupon uc : list) {
            Coupon c = couponMapper.selectById(uc.getCouponId());
            if (c == null || c.getEndTime() == null) continue;
            if (c.getEndTime().isBefore(now)) {
                uc.setStatus(2);
                userCouponMapper.updateById(uc);
                cnt++;
            }
        }
        log.info("[job] expire coupons done, expired={}", cnt);
    }

    /* ---------- 骑手位置节流广播（每 5 分钟） ---------- */

    /**
     * 配送中订单的骑手位置，每 5 分钟向订阅该订单的用户与商家各推一次。
     *
     * <p>为什么要定时推：骑手上报是「他自己什么时候点就什么时候点」，
     * 前端开着追踪页时能收到实时消息，但商家端多半没开追踪页 —— 靠这条定时广播
     * 让商家侧也能看到配送进度，不必自己轮询。
     * 取餐 / 送达两个关键节点由 {@code RiderService} 立即推，不等这个定时器。
     */
    @Scheduled(cron = "0 */5 * * * ?")
    public void broadcastRiderLocations() {
        List<Orders> active = ordersMapper.selectList(new QueryWrapper<Orders>()
                .isNotNull("rider_id")
                .in("status", "WAITING_PICKUP", "DELIVERING")
                .orderByDesc("updated_at")
                .last("limit 100"));
        if (active.isEmpty()) return;

        int pushed = 0;
        for (Orders o : active) {
            Map<String, Object> loc = trackService.latest(o.getRiderId());
            if (loc == null || loc.get("lng") == null || loc.get("lat") == null) continue;
            try {
                wsPusher.pushRiderLocation(o.getId(),
                        Double.parseDouble(String.valueOf(loc.get("lng"))),
                        Double.parseDouble(String.valueOf(loc.get("lat"))));
                pushed++;
            } catch (NumberFormatException ignored) {
                // 位置脏数据直接跳过
            }
        }
        if (pushed > 0) {
            log.info("[job] rider locations broadcast, active={}, pushed={}", active.size(), pushed);
        }
    }

    /* ---------- 竞价大厅周结算（每周一 00:05） ---------- */

    /**
     * 把上一周竞价大厅的最终榜单（价高者得，前三名）固化存档到 hall_winner，供管理端回溯。
     * 展示位的实时排名不依赖本任务：商户随时出价/改价即时生效。
     */
    @Scheduled(cron = "0 5 0 ? * MON")
    public void settleBidHall() {
        try {
            bidHallService.settleLastWeek();
            log.info("[job] bid hall weekly settle done, week={}", bidHallService.lastWeekKey());
        } catch (Exception e) {
            log.warn("[job] bid hall settle failed: {}", e.getMessage());
        }
    }

    /* ---------- 库存 Redis/DB 对账（每5分钟） ---------- */

    /**
     * 检测 Redis 库存与 DB 库存的差异，发现任意不一致时以 DB 为准校准 Redis。
     * 用于兜底 Redis 重启、异常中断等导致的不一致。
     */
    @Scheduled(cron = "0 */5 * * * ?")
    public void reconcileStock() {
        List<Dish> dishes = dishMapper.selectList(new QueryWrapper<Dish>().eq("status", 1).select("id"));
        int fixed = 0;
        for (Dish brief : dishes) {
            String key = "dish:stock:" + brief.getId();
            try {
                String val = redis.opsForValue().get(key);
                if (val == null) continue; // 未缓存的不处理（按需加载）
                // 逐条实时重查 DB 最新库存，避免批量旧快照覆盖并发下单后的扣减结果
                Dish latest = dishMapper.selectById(brief.getId());
                if (latest == null) continue;
                int dbStock = latest.getStock() == null ? 0 : latest.getStock();
                Integer redisStock = null;
                try {
                    redisStock = Integer.parseInt(val.trim());
                } catch (NumberFormatException ignored) { }
                // 若再次读 Redis 与首次不一致说明此刻正有并发下单，本轮跳过等下轮再对账
                String valAgain = redis.opsForValue().get(key);
                if (!val.equals(valAgain)) continue;
                if (redisStock == null || redisStock != dbStock) {
                    redis.opsForValue().set(key, String.valueOf(dbStock));
                    fixed++;
                }
            } catch (Exception e) {
                log.warn("[job] stock reconcile skipped (redis unavailable): {}", e.getMessage());
                return;
            }
        }
        if (fixed > 0) log.warn("[job] stock reconcile fixed={}", fixed);
    }

    /* ---------- 超时未支付订单兜底取消（每分钟） ---------- */

    /**
     * RabbitMQ 不可用（或消息丢失）时，这个任务就是最后防线：每分钟扫一遍
     * 「状态仍是待支付、且下单已超过 {@link RabbitMQConfig#ORDER_PAY_TIMEOUT_MINUTES} 分钟」的订单。
     * 取消逻辑复用 {@link OrderService#cancelOnTimeout}（本身对状态做了幂等判断，重复触发无副作用）。
     */
    @Scheduled(cron = "0 * * * * ?")
    public void cancelTimeoutOrders() {
        int payTimeoutMinutes = Math.max(1, sysConfigService.getInt("order.pay_timeout_minutes", RabbitMQConfig.ORDER_PAY_TIMEOUT_MINUTES));
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(payTimeoutMinutes);
        List<Orders> list = ordersMapper.selectList(new QueryWrapper<Orders>()
                .eq("status", "PENDING_PAYMENT")
                .lt("created_at", deadline));
        if (list.isEmpty()) {
            return;
        }
        int done = 0;
        for (Orders order : list) {
            try {
                orderService.cancelOnTimeout(order.getId());
                done++;
            } catch (Exception e) {
                log.warn("[job] 兜底取消订单 {} 失败：{}", order.getId(), e.getMessage());
            }
        }
        log.info("[job] timeout orders cancelled, scanned={}, cancelled={}", list.size(), done);
    }

    /* ---------- 待接单超过 30 分钟自动取消并退款（每分钟） ---------- */

    /**
     * 每分钟扫描处于「待接单（PAID）」且已支付超过 {@link OrderService#ORDER_ACCEPT_TIMEOUT_MINUTES} 分钟的订单，
     * 自动取消并全额原路退款，同时在客服处向用户推送退款提示。
     */
    @Scheduled(cron = "0 * * * * ?")
    public void cancelAcceptTimeoutOrders() {
        int acceptTimeoutMinutes = Math.max(1, sysConfigService.getInt("order.accept_timeout_minutes", OrderService.ORDER_ACCEPT_TIMEOUT_MINUTES));
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(acceptTimeoutMinutes);
        List<Orders> list = ordersMapper.selectList(new QueryWrapper<Orders>()
                .eq("status", "PAID")
                .and(w -> w.isNotNull("pay_time").lt("pay_time", deadline)
                        .or(o -> o.isNull("pay_time").lt("created_at", deadline))));
        if (list.isEmpty()) {
            return;
        }
        int done = 0;
        for (Orders order : list) {
            try {
                orderService.cancelOnAcceptTimeout(order.getId());
                done++;
            } catch (Exception e) {
                log.warn("[job] 待接单超时退款订单 {} 失败：{}", order.getId(), e.getMessage());
            }
        }
        log.info("[job] accept-timeout orders refunded, scanned={}, refunded={}", list.size(), done);
    }
}
