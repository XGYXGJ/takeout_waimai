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
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 定时任务：ItemCF 相似度、用户画像、销量日聚合、竞价日预算重置、优惠券过期、
 * 超时未支付订单兜底取消（MQ 不可用时的最后防线）。
 * 所有定时任务均通过 Redis SET NX EX 分布式锁防护，避免多实例并发重跑。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduleJobs {

    /** 原子解锁脚本：仅当锁值等于当前节点 token 时释放，防止误删其他实例的锁 */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
            Long.class);

    /** 统一业务时区（与 @Scheduled(zone = "Asia/Shanghai") 严格一致，避免 UTC 容器中出现 8 小时偏移） */
    private static final ZoneId CN_ZONE = ZoneId.of("Asia/Shanghai");

    /** sys_config 中记录最近一次完成日清零的自然日期（yyyy-MM-dd），用于跨天重启自动补清零 */
    public static final String LAST_DAILY_RESET_DATE_KEY = "system.last_daily_reset_date";

    /** 进程内日清零日期高速缓存，同日内零 DB / Redis 开销 */
    private volatile LocalDate lastDailyResetDate;

    private final UserBehaviorMapper userBehaviorMapper;
    private final DishMapper dishMapper;
    private final DishSalesDailyMapper dishSalesDailyMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrdersMapper ordersMapper;
    private final RiderMapper riderMapper;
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

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.service.WalletService walletService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BidLogMapper bidLogMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    /**
     * 基于 Redis SET NX EX 的轻量分布式锁封装：
     * - 抢锁明确返回 false：说明已有其他实例正在执行，本节点跳过；
     * - Redis 异常或不可用时降级放行（避免单机 Redis 波动阻塞核心超时关单任务）；
     * - 执行结束后按 token 原子解锁。
     */
    private void runWithLock(String jobName, long ttlSeconds, Runnable task) {
        String lockKey = "waimai:job:lock:" + jobName;
        String token = UUID.randomUUID().toString();
        boolean acquired = false;
        if (redis != null && redis.opsForValue() != null && !com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            try {
                Boolean ok = redis.opsForValue().setIfAbsent(lockKey, token, Duration.ofSeconds(Math.max(10L, ttlSeconds)));
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                if (Boolean.FALSE.equals(ok)) {
                    log.debug("[job] {} 正在由其他实例执行，跳过本轮", jobName);
                    return;
                }
                acquired = Boolean.TRUE.equals(ok);
            } catch (Exception e) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                log.warn("[job] {} 获取分布式锁失败（降级执行）：{}", jobName, e.getMessage());
            }
        }
        try {
            task.run();
        } finally {
            if (acquired) {
                try {
                    redis.execute(UNLOCK_SCRIPT, List.of(lockKey), token);
                } catch (Exception e) {
                    log.warn("[job] {} 释放分布式锁失败：{}", jobName, e.getMessage());
                }
            }
        }
    }

    /* ---------- ItemCF 相似度（每日 3:00 兜底刷新；启动与每小时批处理亦会同步更新） ---------- */

    @Scheduled(cron = "0 0 3 * * ?", zone = "Asia/Shanghai")
    public void computeItemSimilarity() {
        runWithLock("item_cf_similarity", 600, () -> {
            log.info("[job] ItemCF similarity start");
            int dishes = behaviorStatsService.computeItemSimilarityBatch();
            log.info("[job] ItemCF similarity done, dishes={}", dishes);
        });
    }

    /* ---------- UserCF 协同过滤与用户画像（每小时整点） ---------- */

    @Scheduled(cron = "0 0 * * * ?", zone = "Asia/Shanghai")
    public void runUserCfHourly() {
        runWithLock("user_cf_hourly", 600, () -> {
            try {
                behaviorStatsService.runUserCfBatch();
            } catch (Exception e) {
                log.warn("[job] UserCF 定时批处理失败：{}", e.getMessage());
            }
        });
    }

    /* ---------- 销量日聚合（每日 1:00） ---------- */

    @Scheduled(cron = "0 0 1 * * ?", zone = "Asia/Shanghai")
    public void aggregateDailySales() {
        runWithLock("aggregate_daily_sales", 600, () -> {
            log.info("[job] daily sales aggregate start");
            LocalDate today = LocalDate.now(CN_ZONE);
            LocalDate yesterday = today.minusDays(1);
            // 昨日完成的订单（使用 delivered_time 而非 updated_at，避免历史单修改字段后重复计入昨日销量）
            List<Orders> orders = ordersMapper.selectList(new QueryWrapper<Orders>()
                    .eq("status", "DELIVERED")
                    .ge("delivered_time", yesterday.atStartOfDay())
                    .lt("delivered_time", today.atStartOfDay()));
            if (orders.isEmpty()) {
                log.info("[job] daily sales aggregate done, dishes=0");
                return;
            }
            // 批量查所有订单明细，使用 long 累加分值防 int 溢出
            List<Long> orderIds = orders.stream().map(Orders::getId).toList();
            List<OrderItem> allItems = new ArrayList<>();
            for (int i = 0; i < orderIds.size(); i += 500) {
                List<Long> chunk = orderIds.subList(i, Math.min(i + 500, orderIds.size()));
                allItems.addAll(orderItemMapper.selectList(new QueryWrapper<OrderItem>().in("order_id", chunk)));
            }
            Map<Long, long[]> agg = new HashMap<>(); // dishId -> [qty, amount(分)]
            for (OrderItem oi : allItems) {
                if (oi.getDishId() == null) continue;
                int qty = oi.getQuantity() == null ? 0 : oi.getQuantity();
                long cents = oi.getPrice() == null ? 0L
                        : oi.getPrice().multiply(java.math.BigDecimal.valueOf(qty))
                        .multiply(java.math.BigDecimal.valueOf(100))
                        .setScale(0, java.math.RoundingMode.HALF_UP)
                        .longValue();
                long[] v = agg.computeIfAbsent(oi.getDishId(), k -> new long[2]);
                v[0] += qty;
                v[1] += cents;
            }
            if (agg.isEmpty()) {
                log.info("[job] daily sales aggregate done, dishes=0");
                return;
            }
            Map<Long, Dish> dishMap = dishMapper.selectBatchIds(agg.keySet()).stream()
                    .collect(Collectors.toMap(Dish::getId, d -> d, (a, b) -> a));
            Map<Long, DishSalesDaily> existMap = dishSalesDailyMapper.selectList(
                            new QueryWrapper<DishSalesDaily>()
                                    .eq("stat_date", yesterday)
                                    .in("dish_id", agg.keySet()))
                    .stream()
                    .collect(Collectors.toMap(DishSalesDaily::getDishId, s -> s, (a, b) -> a));
            for (Map.Entry<Long, long[]> e : agg.entrySet()) {
                Dish d = dishMap.get(e.getKey());
                if (d == null) continue;
                int qty = (int) Math.min(Integer.MAX_VALUE, e.getValue()[0]);
                java.math.BigDecimal amt = java.math.BigDecimal.valueOf(e.getValue()[1])
                        .divide(java.math.BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP);
                DishSalesDaily exist = existMap.get(e.getKey());
                if (exist != null) {
                    exist.setQuantity(qty);
                    exist.setAmount(amt);
                    dishSalesDailyMapper.updateById(exist);
                } else {
                    DishSalesDaily s = new DishSalesDaily();
                    s.setMerchantId(d.getMerchantId());
                    s.setDishId(e.getKey());
                    s.setStatDate(yesterday);
                    s.setQuantity(qty);
                    s.setAmount(amt);
                    try {
                        dishSalesDailyMapper.insert(s);
                    } catch (org.springframework.dao.DuplicateKeyException dup) {
                        dishSalesDailyMapper.update(null,
                                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<DishSalesDaily>()
                                        .eq("dish_id", e.getKey())
                                        .eq("stat_date", yesterday)
                                        .set("quantity", qty)
                                        .set("amount", amt));
                    }
                }
            }
            log.info("[job] daily sales aggregate done, dishes={}", agg.size());
        });
    }

    /* ---------- 启动自动跨日补偿：解决本地开发/关机错过凌晨 0:00 定时任务导致“今日花费/今日单量”残留旧值 ---------- */

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void onApplicationReady() {
        try {
            ensureDailyResetForToday();
        } catch (Exception e) {
            log.warn("[job] 启动跨日清零补偿跳过: {}", e.getMessage());
        }
    }

    /**
     * 确保当日的推广日预算（bid_campaign.today_spent）与骑手今日单量（rider.today_orders）已完成跨日归零：
     * - 同日内仅比对内存 {@code lastDailyResetDate}，零额外 SQL / Redis 开销；
     * - 跨天或首次升级启动时绕过本地缓存直查 DB（{@code getFresh}），避免多实例缓存永久陈旧；
     * - 与 00:00 定时任务共享同一把锁 {@code daily_reset:{date}}，且对账写入在 {@code REQUIRES_NEW} 独立事务中执行，
     *   避免把全表清零包进外部扣费事务；先聚合当日数据再只清零无当日记录的历史行，杜绝并发丢更新。
     */
    public void ensureDailyResetForToday() {
        LocalDate today = LocalDate.now(CN_ZONE);
        if (today.equals(lastDailyResetDate)) return;
        if (sysConfigService == null) return;
        String todayStr = today.toString();
        if (todayStr.equals(sysConfigService.getFresh(LAST_DAILY_RESET_DATE_KEY))) {
            lastDailyResetDate = today;
            return;
        }
        boolean ran = runWithLockStatus("daily_reset:" + todayStr, 120, () -> {
            if (todayStr.equals(sysConfigService.getFresh(LAST_DAILY_RESET_DATE_KEY))) {
                lastDailyResetDate = today;
                return;
            }
            executeDailyResetInNewTx(today, todayStr, "跨自然日自动补偿清零");
        });
        if (!ran && todayStr.equals(sysConfigService.getFresh(LAST_DAILY_RESET_DATE_KEY))) {
            lastDailyResetDate = today;
        }
    }

    private boolean runWithLockStatus(String jobName, long ttlSeconds, Runnable task) {
        String lockKey = "waimai:job:lock:" + jobName;
        String token = UUID.randomUUID().toString();
        boolean acquired = false;
        if (redis != null && redis.opsForValue() != null && !com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            try {
                Boolean ok = redis.opsForValue().setIfAbsent(lockKey, token, Duration.ofSeconds(Math.max(10L, ttlSeconds)));
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                if (Boolean.FALSE.equals(ok)) {
                    log.debug("[job] {} 正在由其他实例执行，跳过本轮", jobName);
                    return false;
                }
                acquired = Boolean.TRUE.equals(ok);
            } catch (Exception e) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                log.warn("[job] {} 获取分布式锁失败（降级执行）：{}", jobName, e.getMessage());
            }
        }
        try {
            task.run();
            return true;
        } finally {
            if (acquired) {
                try {
                    redis.execute(UNLOCK_SCRIPT, Collections.singletonList(lockKey), token);
                } catch (Exception e) {
                    log.warn("[job] {} 释放分布式锁失败：{}", jobName, e.getMessage());
                }
            }
        }
    }

    private void executeDailyResetInNewTx(LocalDate today, String todayStr, String reason) {
        Runnable body = () -> {
            int bidCleared = reconcileTodayBidSpent(today);
            int riderCleared = reconcileTodayRiderOrders(today);
            // 仅当两项清零对账全部成功完成后，才写入当日完成标记
            if (sysConfigService != null) {
                sysConfigService.set(LAST_DAILY_RESET_DATE_KEY, todayStr);
            }
            lastDailyResetDate = today;
            log.info("[job] {}完成 date={}, clearedBidCampaigns={}, clearedRiders={}",
                    reason, todayStr, bidCleared, riderCleared);
        };
        if (transactionManager != null) {
            org.springframework.transaction.support.TransactionTemplate tt =
                    new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            tt.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tt.executeWithoutResult(status -> body.run());
        } else {
            body.run();
        }
    }

    private int reconcileTodayBidSpent(LocalDate today) {
        Map<Long, java.math.BigDecimal> byCampaign = new HashMap<>();
        if (bidLogMapper != null) {
            LocalDateTime startOfToday = today.atStartOfDay();
            List<BidLog> todayLogs = bidLogMapper.selectList(new QueryWrapper<BidLog>()
                    .ge("created_at", startOfToday)
                    .gt("cost", java.math.BigDecimal.ZERO));
            if (todayLogs != null && !todayLogs.isEmpty()) {
                for (BidLog l : todayLogs) {
                    if (l.getCampaignId() == null || l.getCost() == null) continue;
                    byCampaign.merge(l.getCampaignId(), l.getCost(), java.math.BigDecimal::add);
                }
            }
        }
        // 仅清零当日尚无消费记录的残留计划，避免把当日已有消费先清 0 再被并发读取
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<BidCampaign> clearQw =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<BidCampaign>()
                        .set("today_spent", java.math.BigDecimal.ZERO)
                        .gt("today_spent", java.math.BigDecimal.ZERO);
        if (!byCampaign.isEmpty()) {
            clearQw.notIn("id", byCampaign.keySet());
        }
        int cleared = bidCampaignMapper.update(null, clearQw);
        for (Map.Entry<Long, java.math.BigDecimal> e : byCampaign.entrySet()) {
            bidCampaignMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<BidCampaign>()
                            .set("today_spent", e.getValue().setScale(2, java.math.RoundingMode.HALF_UP))
                            .eq("id", e.getKey()));
        }
        return cleared;
    }

    private int reconcileTodayRiderOrders(LocalDate today) {
        Map<Long, Integer> byRider = new HashMap<>();
        if (ordersMapper != null) {
            LocalDateTime startOfToday = today.atStartOfDay();
            List<Orders> deliveredToday = ordersMapper.selectList(new QueryWrapper<Orders>()
                    .eq("status", "DELIVERED")
                    .isNotNull("rider_id")
                    .ge("delivered_time", startOfToday));
            if (deliveredToday != null && !deliveredToday.isEmpty()) {
                for (Orders o : deliveredToday) {
                    if (o.getRiderId() == null) continue;
                    byRider.merge(o.getRiderId(), 1, Integer::sum);
                }
            }
        }
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Rider> clearQw =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Rider>()
                        .set("today_orders", 0)
                        .gt("today_orders", 0);
        if (!byRider.isEmpty()) {
            clearQw.notIn("id", byRider.keySet());
        }
        int cleared = riderMapper.update(null, clearQw);
        for (Map.Entry<Long, Integer> e : byRider.entrySet()) {
            riderMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Rider>()
                            .set("today_orders", e.getValue())
                            .eq("id", e.getKey()));
        }
        return cleared;
    }

    /* ---------- 跨日统一重置：竞价日预算 + 骑手今日单量（每日 0:00，共享锁互斥） ---------- */

    @Scheduled(cron = "0 0 0 * * ?", zone = "Asia/Shanghai")
    public void resetBidBudget() {
        LocalDate today = LocalDate.now(CN_ZONE);
        String todayStr = today.toString();
        runWithLock("daily_reset:" + todayStr, 120, () -> {
            if (sysConfigService != null && todayStr.equals(sysConfigService.getFresh(LAST_DAILY_RESET_DATE_KEY))) {
                lastDailyResetDate = today;
                return;
            }
            executeDailyResetInNewTx(today, todayStr, "每日 0 点统一清零（推广日预算+骑手今日单量）");
        });
    }

    /** 兼容独立触发骑手今日单量重置（每日 0 点已并入 resetBidBudget 同一把锁内统一执行，避免互踩与漏标） */
    public void resetRiderTodayOrders() {
        LocalDate today = LocalDate.now(CN_ZONE);
        runWithLock("daily_reset:" + today, 120, () -> {
            int rows = reconcileTodayRiderOrders(today);
            log.info("[job] rider today orders reset done, riders={}", rows);
        });
    }

    /* ---------- 优惠券过期（每日 4:00） ---------- */

    @Scheduled(cron = "0 0 4 * * ?", zone = "Asia/Shanghai")
    public void expireCoupons() {
        runWithLock("expire_coupons", 300, () -> {
            LocalDateTime now = LocalDateTime.now(CN_ZONE);
            // 同步下架已过期的优惠券模板（status=1 且 end_time < now -> status=0）
            int expiredTemplates = couponMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Coupon>()
                            .set("status", 0)
                            .eq("status", 1)
                            .lt("end_time", now));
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
            if ((expiredTemplates > 0 || cnt > 0) && hotCache != null) {
                hotCache.evictPrefixAfterCommit("coupon:", "merchant:");
            }
            log.info("[job] expire coupons done, templates={}, userCoupons={}", expiredTemplates, cnt);
        });
    }

    /* ---------- 骑手位置节流广播（每 5 分钟） ---------- */

    @Scheduled(cron = "0 */5 * * * ?", zone = "Asia/Shanghai")
    public void broadcastRiderLocations() {
        runWithLock("broadcast_rider_locations", 240, () -> {
            // 按 id 游标分批遍历全部在途订单，避免只扫前 100 条导致其余在途订单被饿死
            long lastId = 0L;
            int totalActive = 0;
            int pushed = 0;
            final int batchSize = 100;
            while (true) {
                List<Orders> active = ordersMapper.selectList(new QueryWrapper<Orders>()
                        .isNotNull("rider_id")
                        .in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING")
                        .gt("id", lastId)
                        .orderByAsc("id")
                        .last("limit " + batchSize));
                if (active == null || active.isEmpty()) break;
                totalActive += active.size();
                for (Orders o : active) {
                    if (o.getId() != null && o.getId() > lastId) lastId = o.getId();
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
                if (active.size() < batchSize) break;
            }
            if (pushed > 0) {
                log.info("[job] rider locations broadcast, active={}, pushed={}", totalActive, pushed);
            }
        });
    }

    /* ---------- 竞价大厅周结算（每周一 00:05） ---------- */

    @Scheduled(cron = "0 5 0 ? * MON", zone = "Asia/Shanghai")
    public void settleBidHall() {
        runWithLock("settle_bid_hall", 300, () -> {
            try {
                bidHallService.settleLastWeek();
                log.info("[job] bid hall weekly settle done, week={}", bidHallService.lastWeekKey());
            } catch (Exception e) {
                log.warn("[job] bid hall settle failed: {}", e.getMessage());
            }
        });
    }

    /* ---------- 库存 Redis/DB 对账（每5分钟） ---------- */

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;

    @Scheduled(cron = "0 */5 * * * ?", zone = "Asia/Shanghai")
    public void reconcileStock() {
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        runWithLock("reconcile_stock", 240, () -> {
            List<Dish> dishes = dishMapper.selectList(new QueryWrapper<Dish>().eq("status", 1).select("id"));
            int fixed = 0;
            for (Dish brief : dishes) {
                String key = "dish:stock:" + brief.getId();
                try {
                    if (Boolean.TRUE.equals(redis.hasKey("dish:stock:busy:" + brief.getId()))) {
                        continue; // 正在扣库存的活跃菜品跳过本轮对账，防止把 Redis 覆写回未提交的旧 DB 值
                    }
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
                        redis.opsForValue().set(key, String.valueOf(dbStock), java.time.Duration.ofMinutes(30));
                        fixed++;
                    }
                    com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                } catch (Exception e) {
                    com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                    log.warn("[job] stock reconcile skipped (redis unavailable): {}", e.getMessage());
                    return;
                }
            }
            if (fixed > 0) log.warn("[job] stock reconcile fixed={}", fixed);
        });
    }

    /* ---------- 超时未支付订单兜底取消（每分钟） ---------- */

    @Scheduled(cron = "0 * * * * ?", zone = "Asia/Shanghai")
    public void cancelTimeoutOrders() {
        runWithLock("cancel_timeout_orders", 55, () -> {
            int payTimeoutMinutes = Math.max(1, sysConfigService.getInt("order.pay_timeout_minutes", RabbitMQConfig.ORDER_PAY_TIMEOUT_MINUTES));
            LocalDateTime deadline = LocalDateTime.now(CN_ZONE).minusMinutes(payTimeoutMinutes);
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
        });
    }

    /* ---------- 待接单超过 30 分钟自动取消并退款（每分钟） ---------- */

    @Scheduled(cron = "0 * * * * ?", zone = "Asia/Shanghai")
    public void cancelAcceptTimeoutOrders() {
        runWithLock("cancel_accept_timeout_orders", 55, () -> {
            int acceptTimeoutMinutes = Math.max(1, sysConfigService.getInt("order.accept_timeout_minutes", OrderService.ORDER_ACCEPT_TIMEOUT_MINUTES));
            LocalDateTime deadline = LocalDateTime.now(CN_ZONE).minusMinutes(acceptTimeoutMinutes);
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
        });
    }

    /* ---------- 超时未支付钱包交易单主动解冻（每分钟） ---------- */

    @Scheduled(cron = "30 * * * * ?", zone = "Asia/Shanghai")
    public void expireStaleWalletTrades() {
        if (walletService == null) return;
        runWithLock("expire_stale_wallet_trades", 55, () -> {
            int closed = walletService.expireAllStaleTradesBatch(100);
            if (closed > 0) {
                log.info("[job] expired stale wallet trades closed & unfrozen={}", closed);
            }
        });
    }
}
