package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.cache.HotCache;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.BatchLoaders;
import com.waimai.dto.WebDTO;
import com.waimai.entity.Coupon;
import com.waimai.entity.Merchant;
import com.waimai.entity.UserCoupon;
import com.waimai.mapper.CouponMapper;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.UserCouponMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@RequiredArgsConstructor
public class CouponService {

    private final CouponMapper couponMapper;
    private final UserCouponMapper userCouponMapper;
    private final StringRedisTemplate redis;
    private final MerchantMapper merchantMapper;

    @Autowired(required = false)
    private HotCache hotCache;
    @Autowired(required = false)
    private com.waimai.mapper.UserMapper userMapper;

    private void evictCouponCache() {
        if (hotCache != null) hotCache.evictPrefixAfterCommit("coupon:");
    }

    private void evictCouponAndMerchantCache() {
        if (hotCache != null) hotCache.evictPrefixAfterCommit("coupon:", "merchant:");
    }

    /* ---------- 用户侧 ---------- */

    /** 领券大厅：全平台在售（商家券 + 平台券），模板列表与用户视图走 10s L1 缓存（领券/建券/下架/核销即刻失效） */
    public Map<String, Object> hall(Long userId) {
        if (hotCache != null) {
            String key = userId == null ? "coupon:hall:anon" : "coupon:hall:u:" + userId;
            return hotCache.getOrLoad(key, 10_000L, () -> loadHall(userId));
        }
        return loadHall(userId);
    }

    private Map<String, Object> loadHall(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        List<Coupon> list = hotCache != null
                ? hotCache.getOrLoad("coupon:active:list", 10_000L, () -> couponMapper.selectList(
                        new QueryWrapper<Coupon>()
                                .eq("status", 1)
                                .le("start_time", now)
                                .ge("end_time", now)
                                .orderByDesc("created_at")))
                : couponMapper.selectList(new QueryWrapper<Coupon>()
                        .eq("status", 1)
                        .le("start_time", now)
                        .ge("end_time", now)
                        .orderByDesc("created_at"));
        if (list == null || list.isEmpty()) return Map.of("records", List.of());

        Set<Long> merchantIds = new HashSet<>();
        List<Long> couponIds = new ArrayList<>(list.size());
        for (Coupon c : list) {
            if (c.getId() != null) couponIds.add(c.getId());
            if (c.getMerchantId() != null && c.getMerchantId() != 0) merchantIds.add(c.getMerchantId());
        }
        Map<Long, Merchant> merchantMap = BatchLoaders.mapById(merchantMapper, merchantIds, Merchant::getId);

        Map<Long, Long> mineCountMap = new HashMap<>();
        Map<Long, Long> mineUnusedMap = new HashMap<>();
        if (userId != null && !couponIds.isEmpty()) {
            List<UserCoupon> ucs = userCouponMapper.selectList(new QueryWrapper<UserCoupon>()
                    .select("coupon_id", "status")
                    .eq("user_id", userId)
                    .in("coupon_id", couponIds));
            if (ucs != null) {
                for (UserCoupon uc : ucs) {
                    if (uc.getCouponId() == null) continue;
                    mineCountMap.merge(uc.getCouponId(), 1L, Long::sum);
                    if (Integer.valueOf(0).equals(uc.getStatus())) {
                        mineUnusedMap.merge(uc.getCouponId(), 1L, Long::sum);
                    }
                }
            }
        }

        List<Map<String, Object>> records = new ArrayList<>(list.size());
        for (Coupon c : list) {
            Map<String, Object> m = toVo(c);
            com.waimai.entity.Merchant merchant = (c.getMerchantId() != null && c.getMerchantId() != 0)
                    ? merchantMap.get(c.getMerchantId()) : null;
            m.put("merchantName", merchant == null ? "全平台" : merchant.getShopName());
            m.put("merchantLogo", merchant == null ? null : merchant.getLogo());
            int totalCnt = c.getTotalCount() == null ? 0 : c.getTotalCount();
            int receivedCnt = c.getReceivedCount() == null ? 0 : c.getReceivedCount();
            m.put("totalCount", totalCnt);
            m.put("receivedCount", receivedCnt);
            m.put("remainCount", totalCnt > 0 ? Math.max(0, totalCnt - receivedCnt) : -1);
            m.put("soldOut", totalCnt > 0 && receivedCnt >= totalCnt);
            long mine = userId != null ? mineCountMap.getOrDefault(c.getId(), 0L) : 0L;
            long mineUnused = userId != null ? mineUnusedMap.getOrDefault(c.getId(), 0L) : 0L;
            m.put("receivedMine", mine);
            m.put("myUnusedCount", mineUnused);
            m.put("reachLimit", userId != null && c.getPerUserLimit() != null && mine >= c.getPerUserLimit());
            records.add(m);
        }
        return Map.of("records", records);
    }

    /** 某商家可领的优惠券 */
    public List<Map<String, Object>> available(Long merchantId) {
        List<Coupon> list = couponMapper.selectList(new QueryWrapper<Coupon>()
                .eq("status", 1)
                .in("merchant_id", 0L, merchantId)
                .le("start_time", LocalDateTime.now())
                .ge("end_time", LocalDateTime.now()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Coupon c : list) {
            Map<String, Object> m = toVo(c);
            boolean soldOut = c.getTotalCount() != null && c.getTotalCount() > 0
                    && c.getReceivedCount() != null && c.getReceivedCount() >= c.getTotalCount();
            m.put("soldOut", soldOut);
            result.add(m);
        }
        return result;
    }

    @org.springframework.transaction.annotation.Transactional
    public void receive(Long userId, Long couponId) {
        // 同用户同券短锁：防止并发连点绕过限领次数；锁在事务提交后再释放，避免脏读绕过限领；
        // Redis 抖动/不可用时自动降级为数据库当前读（FOR UPDATE），严禁无保护放行超领
        String lockKey = "coupon:claim:lock:" + couponId + ":" + userId;
        Boolean locked = Boolean.FALSE;
        boolean redisLockAcquired = false;
        if (!HotCache.RedisCircuit.isOpen()) {
            try {
                locked = redis.opsForValue().setIfAbsent(lockKey, "1", java.time.Duration.ofSeconds(5));
                HotCache.RedisCircuit.recordSuccess();
                if (Boolean.FALSE.equals(locked)) {
                    throw new BizException("领取中，请勿重复点击");
                }
                redisLockAcquired = Boolean.TRUE.equals(locked);
            } catch (BizException be) {
                throw be;
            } catch (Exception e) {
                HotCache.RedisCircuit.recordFailure(e);
                // Redis 不可用时回退由下方 SELECT ... FOR UPDATE 串行兜底
            }
        }
        final boolean needRelease = redisLockAcquired;
        boolean deferredUnlock = false;
        if (needRelease && org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            deferredUnlock = true;
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            releaseClaimLock(lockKey);
                        }
                    });
        }
        try {
            Coupon c = couponMapper.selectById(couponId);
            if (c == null || c.getStatus() == null || c.getStatus() != 1) throw new BizException("优惠券不存在或已下架");
            if (LocalDateTime.now().isBefore(c.getStartTime()) || LocalDateTime.now().isAfter(c.getEndTime())) {
                throw new BizException("不在领取时间内");
            }
            // Redis 离线未拿到分布锁时，优先锁定已存在的 user 行按用户维度串行，避免空表 SELECT COUNT(*) FOR UPDATE 触发 InnoDB 间隙锁死锁（500）
            if (!needRelease && userMapper != null && userId != null) {
                userMapper.selectOne(new QueryWrapper<com.waimai.entity.User>()
                        .select("id").eq("id", userId).last("FOR UPDATE"));
            }
            // 先用当前读校验个人限领（Redis 故障时仍靠数据库锁串行防超领），避免重复点击污染总量计数
            int perLimit = c.getPerUserLimit() == null || c.getPerUserLimit() <= 0 ? 1 : c.getPerUserLimit();
            Long mine = userCouponMapper.selectCount(new QueryWrapper<UserCoupon>()
                    .eq("user_id", userId).eq("coupon_id", couponId).last("FOR UPDATE"));
            if (mine >= perLimit) throw new BizException("已达限领数量");

            // 数据库原子扣减总量，避免 Redis 重启超发与非原子 updateById 丢失更新
            com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Coupon> uw =
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Coupon>()
                            .setSql("received_count = IFNULL(received_count, 0) + 1")
                            .eq("id", couponId)
                            .eq("status", 1);
            if (c.getTotalCount() != null && c.getTotalCount() > 0) {
                uw.apply("IFNULL(received_count, 0) < total_count");
            }
            int updated = couponMapper.update(null, uw);
            if (updated == 0) {
                throw new BizException("优惠券已抢完");
            }

            UserCoupon uc = new UserCoupon();
            uc.setCouponId(couponId);
            uc.setUserId(userId);
            uc.setStatus(0);
            userCouponMapper.insert(uc);
            evictCouponCache();
        } finally {
            if (needRelease && !deferredUnlock) {
                releaseClaimLock(lockKey);
            }
        }
    }

    private void releaseClaimLock(String lockKey) {
        try {
            redis.delete(lockKey);
        } catch (Exception ignored) { }
    }

    public Map<String, Object> myCoupons(Long userId, Integer status) {
        List<UserCoupon> ucs = userCouponMapper.selectList(new QueryWrapper<UserCoupon>()
                .eq("user_id", userId)
                .orderByDesc("received_at"));
        if (ucs == null || ucs.isEmpty()) return Map.of("records", List.of());
        Map<Long, Coupon> couponMap = com.waimai.common.util.BatchLoaders.mapById(
                couponMapper,
                ucs.stream().map(UserCoupon::getCouponId).toList(),
                Coupon::getId);
        LocalDateTime now = LocalDateTime.now();
        List<Long> expiredIds = new ArrayList<>();
        List<Map<String, Object>> records = new ArrayList<>(ucs.size());
        for (UserCoupon uc : ucs) {
            Coupon c = couponMap.get(uc.getCouponId());
            if (c == null) continue;
            int effectiveStatus = uc.getStatus() == null ? 0 : uc.getStatus();
            if (effectiveStatus == 0) {
                boolean expired = c.getEndTime() != null && c.getEndTime().isBefore(now);
                boolean offShelf = c.getStatus() == null || c.getStatus() != 1;
                if (expired || offShelf) {
                    effectiveStatus = 2;
                    if (expired && uc.getId() != null) expiredIds.add(uc.getId());
                }
            }
            if (status != null && !status.equals(effectiveStatus)) continue;
            Map<String, Object> m = toVo(c);
            m.put("userCouponId", uc.getId());
            m.put("ucStatus", effectiveStatus);
            records.add(m);
        }
        if (!expiredIds.isEmpty()) {
            userCouponMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<UserCoupon>()
                    .set("status", 2).in("id", expiredIds).eq("status", 0));
            if (hotCache != null && userId != null) {
                hotCache.evict("coupon:hall:u:" + userId);
            }
        }
        return Map.of("records", records);
    }

    /**
     * 指定金额下可用于该商家的券（下单页预览用），附带算好的优惠额。
     *
     * 关键点：**未领取的券也会返回**（received=false、userCouponId=null）。
     * 券必须先领才会写进 user_coupon，早先这里只扫 user_coupon，
     * 结果用户不去领券大厅点一下，下单页就永远显示「暂无可用」——
     * 哪怕商品金额早过了满减门槛。前端选中未领取的券时先调领取接口即可。
     */
    public List<Map<String, Object>> usable(Long userId, Long merchantId, BigDecimal dishAmount) {
        BigDecimal amount = dishAmount == null ? BigDecimal.ZERO : dishAmount;
        LocalDateTime now = LocalDateTime.now();

        // 一次查出该用户名下所有券，按模板保留全部「已领且未用」实例（支持同模板多张券）
        List<UserCoupon> mineAll = userCouponMapper.selectList(
                new QueryWrapper<UserCoupon>().eq("user_id", userId).orderByAsc("id"));
        Map<Long, List<UserCoupon>> usableMine = new java.util.HashMap<>();   // 已领且未用（保留多张实例）
        Map<Long, Integer> ownedCount = new java.util.HashMap<>();            // 累计领取数（不限状态）
        for (UserCoupon uc : mineAll) {
            ownedCount.merge(uc.getCouponId(), 1, Integer::sum);
            if (uc.getStatus() != null && uc.getStatus() == 0) {
                usableMine.computeIfAbsent(uc.getCouponId(), k -> new ArrayList<>()).add(uc);
            }
        }

        // 该商家可用的券（含 merchantId=0 的平台券），不再要求「必须已领取」
        List<Coupon> candidates = couponMapper.selectList(new QueryWrapper<Coupon>()
                .eq("status", 1)
                .in("merchant_id", 0L, merchantId == null ? 0L : merchantId)
                .le("start_time", now)
                .ge("end_time", now));

        List<Map<String, Object>> result = new ArrayList<>();
        for (Coupon c : candidates) {
            BigDecimal discount = computeDiscount(c, amount);
            if (discount == null || discount.compareTo(BigDecimal.ZERO) <= 0) continue; // 未达门槛

            boolean soldOut = c.getTotalCount() != null && c.getTotalCount() > 0
                    && c.getReceivedCount() != null && c.getReceivedCount() >= c.getTotalCount();

            List<UserCoupon> mineList = usableMine.get(c.getId());
            if (mineList != null && !mineList.isEmpty()) {
                for (UserCoupon mine : mineList) {
                    Map<String, Object> m = toVo(c);
                    m.put("discountedAmount", discount);
                    m.put("usable", true);
                    m.put("userCouponId", mine.getId());
                    m.put("received", true);
                    result.add(m);
                }
            } else {
                int got = ownedCount.getOrDefault(c.getId(), 0);
                boolean reachLimit = c.getPerUserLimit() != null && got >= c.getPerUserLimit();
                if (soldOut || reachLimit) continue; // 领不到，不展示，免得点了报错
                Map<String, Object> m = toVo(c);
                m.put("discountedAmount", discount);
                m.put("usable", true);
                m.put("userCouponId", null);
                m.put("received", false);
                result.add(m);
            }
        }
        // 优惠多的排前面，前端默认展示最优的一张
        result.sort((a, b) -> ((BigDecimal) b.get("discountedAmount"))
                .compareTo((BigDecimal) a.get("discountedAmount")));
        return result;
    }

    /** 计算优惠额；不满足门槛返回 null */
    public BigDecimal computeDiscount(Coupon c, BigDecimal dishAmount) {
        switch (c.getType()) {
            case 1: // 满减
                if (dishAmount.compareTo(c.getThresholdAmount()) < 0) return null;
                return c.getDiscountAmount();
            case 2: // 折扣
                if (dishAmount.compareTo(c.getThresholdAmount()) < 0) return null;
                return dishAmount.multiply(BigDecimal.ONE.subtract(c.getDiscountRate()))
                        .setScale(2, RoundingMode.HALF_UP);
            case 3: // 无门槛
                BigDecimal d = c.getDiscountAmount();
                return d.compareTo(dishAmount) > 0 ? dishAmount : d;
            default:
                return null;
        }
    }

    /* ---------- 商户侧 ---------- */

    public void create(Long merchantId, WebDTO.CouponReq req) {
        if (req == null || req.getName() == null || req.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请填写优惠券名称");
        }
        Integer type = req.getType();
        if (type == null || (type != 1 && type != 2 && type != 3)) {
            throw new BizException(ResultCode.PARAM_ERROR, "优惠券类型不合法");
        }
        BigDecimal threshold = BigDecimal.valueOf(req.getThresholdAmount() == null ? 0 : req.getThresholdAmount());
        if (threshold.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "使用门槛不能为负数");
        }
        BigDecimal discountAmt = req.getDiscountAmount() == null ? null : BigDecimal.valueOf(req.getDiscountAmount());
        BigDecimal discountRate = req.getDiscountRate() == null ? null : BigDecimal.valueOf(req.getDiscountRate());
        if (type == 1) {
            if (discountAmt == null || discountAmt.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "满减金额必须大于 0");
            }
            if (threshold.compareTo(BigDecimal.ZERO) > 0 && discountAmt.compareTo(threshold) >= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "满减金额必须小于使用门槛");
            }
            discountRate = null;
        } else if (type == 2) {
            if (discountRate == null || discountRate.compareTo(BigDecimal.ZERO) <= 0 || discountRate.compareTo(BigDecimal.ONE) >= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "折扣比例需在 0.01 ~ 0.99 之间（如 0.85 表示 8.5 折）");
            }
            discountAmt = null;
        } else {
            if (discountAmt == null || discountAmt.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "无门槛券面额必须大于 0");
            }
            threshold = BigDecimal.ZERO;
            discountRate = null;
        }
        int totalCount = req.getTotalCount() == null ? 0 : req.getTotalCount();
        int perUserLimit = req.getPerUserLimit() == null ? 1 : req.getPerUserLimit();
        if (totalCount < 0) throw new BizException(ResultCode.PARAM_ERROR, "发放总量不能为负数");
        if (perUserLimit < 1) throw new BizException(ResultCode.PARAM_ERROR, "每人限领至少 1 张");

        LocalDateTime start = parseDateTime(req.getStartTime(), "开始时间");
        LocalDateTime end = parseDateTime(req.getEndTime(), "结束时间");
        if (!end.isAfter(start)) {
            throw new BizException(ResultCode.PARAM_ERROR, "结束时间必须晚于开始时间");
        }

        Coupon c = new Coupon();
        c.setMerchantId(merchantId);
        c.setName(req.getName().trim());
        c.setType(type);
        c.setThresholdAmount(threshold);
        c.setDiscountAmount(discountAmt);
        c.setDiscountRate(discountRate);
        c.setTotalCount(totalCount);
        c.setPerUserLimit(perUserLimit);
        c.setStartTime(start);
        c.setEndTime(end);
        c.setStatus(1);
        couponMapper.insert(c);
        evictCouponAndMerchantCache();
    }

    private LocalDateTime parseDateTime(String raw, String fieldLabel) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请填写" + fieldLabel);
        }
        String normalized = raw.trim().replace('T', ' ');
        if (normalized.length() == 16) normalized += ":00";
        try {
            return LocalDateTime.parse(normalized, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        } catch (Exception e) {
            throw new BizException(ResultCode.PARAM_ERROR, fieldLabel + "格式不正确，应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    public Map<String, Object> merchantCoupons(Long merchantId) {
        return Map.of("records", couponMapper.selectList(
                new QueryWrapper<Coupon>().eq("merchant_id", merchantId).orderByDesc("created_at")));
    }

    public void offShelf(Long merchantId, Long couponId) {
        Coupon c = couponMapper.selectById(couponId);
        if (c == null || !c.getMerchantId().equals(merchantId)) throw new BizException("优惠券不存在");
        c.setStatus(0);
        couponMapper.updateById(c);
        evictCouponAndMerchantCache();
    }

    /* ---------- 订单侧核销/回滚 ---------- */

    public void useCoupon(Long userCouponId, Long orderId) {
        // 原子条件更新 status=0 -> 1，杜绝并发下单“一券多用”
        int rows = userCouponMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<UserCoupon>()
                        .set("status", 1)
                        .set("used_at", LocalDateTime.now())
                        .set("order_id", orderId)
                        .eq("id", userCouponId)
                        .eq("status", 0));
        if (rows == 0) {
            throw new BizException(ResultCode.COUPON_INVALID, "优惠券不存在或已被使用");
        }
        evictCouponCache();
    }

    public void revertCoupon(Long userCouponId) {
        if (userCouponId == null) return;
        // 显式使用 LambdaUpdateWrapper 清空 used_at 与 order_id，避免 updateById 忽略 null
        userCouponMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<UserCoupon>()
                        .eq(UserCoupon::getId, userCouponId)
                        .eq(UserCoupon::getStatus, 1)
                        .set(UserCoupon::getStatus, 0)
                        .set(UserCoupon::getUsedAt, null)
                        .set(UserCoupon::getOrderId, null));
        evictCouponCache();
    }

    private Map<String, Object> toVo(Coupon c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("couponId", c.getId());
        m.put("merchantId", c.getMerchantId());
        m.put("name", c.getName());
        m.put("type", c.getType());
        m.put("thresholdAmount", c.getThresholdAmount());
        m.put("discountAmount", c.getDiscountAmount());
        m.put("discountRate", c.getDiscountRate());
        m.put("startTime", c.getStartTime());
        m.put("endTime", c.getEndTime());
        return m;
    }
}
