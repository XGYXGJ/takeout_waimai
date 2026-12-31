package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.ai.engine.BehaviorStatsService;
import com.waimai.entity.BidCampaign;
import com.waimai.entity.Dish;
import com.waimai.entity.Merchant;
import com.waimai.entity.RecommendLog;
import com.waimai.entity.UserBehavior;
import com.waimai.entity.WalletAccount;
import com.waimai.mapper.BidCampaignMapper;
import com.waimai.mapper.DishMapper;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.RecommendLogMapper;
import com.waimai.mapper.UserBehaviorMapper;
import com.waimai.mapper.WalletAccountMapper;
import com.waimai.common.util.GeoUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 推荐引擎：四路召回（HOT / ITEMCF / USERCF / TAG+GEO）+ CTR 加权精排 + 多样性重排。
 *
 * 权重来源（sys_config）：
 *   recommend.weight.rec      默认 0.4
 *   recommend.weight.quality  默认 0.3
 *   recommend.weight.ctr      默认 0.2
 *   recommend.weight.bid      默认 0.1
 *
 * Redis key 约定（Python AI 层写入，Java 只读）：
 *   user:cf:{userId}        → list<"dishId:score">   UserCF 推荐，TTL 2h
 *   user:profile:{userId}   → hash<tag→score>        用户画像，TTL 24h
 *   dish:ctr:{dishId}       → hash{click,expose}     CTR 累计，TTL 7d
 *   dish:sim:{dishId}       → list<"dishId:score">   ItemCF 相似菜，TTL 2h
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendService {

    private final DishMapper dishMapper;
    private final MerchantMapper merchantMapper;
    private final BidCampaignMapper bidCampaignMapper;
    private final RecommendLogMapper recommendLogMapper;
    private final UserBehaviorMapper userBehaviorMapper;
    private final StringRedisTemplate redis;
    private final SysConfigService sysConfigService;
    private final BehaviorStatsService behaviorStatsService;
    private final AsyncTaskExecutor applicationTaskExecutor;

    @Autowired(required = false)
    private WalletAccountMapper walletAccountMapper;

    // ----------------------------------------------------------------
    // 对外接口
    // ----------------------------------------------------------------

    /**
     * 首页「AI 每日推荐」：返回 6 个菜品候选（含基础分与召回来源）。
     * AI 推荐理由由 AiService 回填。
     */
    public List<Map<String, Object>> dailyRecommend(Long userId, Double userLng, Double userLat) {
        List<ScoredDish> candidates = recall(userId, userLng, userLat);
        List<ScoredDish> ranked = rank(candidates, userId);
        List<ScoredDish> reranked = rerank(ranked, 6);

        List<Map<String, Object>> result = new ArrayList<>();
        for (ScoredDish sd : reranked) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dishId", sd.dish.getId());
            m.put("dishName", sd.dish.getName());
            m.put("image", sd.dish.getImage());
            m.put("price", sd.dish.getPrice());
            m.put("merchantId", sd.dish.getMerchantId());
            m.put("merchantName", sd.merchantName);
            m.put("source", sd.source);
            m.put("score", sd.finalScore);
            m.put("ctr", sd.ctr);
            m.put("bidScore", sd.bidScore);
            String defaultReason = defaultReasonOf(sd.source);
            m.put("reason", defaultReason);

            if (userId != null) {
                RecommendLog logRow = new RecommendLog();
                logRow.setUserId(userId);
                logRow.setDishId(sd.dish.getId());
                logRow.setMerchantId(sd.dish.getMerchantId());
                logRow.setSource(sd.source);
                double safeScore = finite(sd.finalScore);
                logRow.setScore(BigDecimal.valueOf(safeScore));
                logRow.setIsExposed(1);
                logRow.setIsClicked(0);
                logRow.setIsOrdered(0);
                logRow.setReason(defaultReason);
                recommendLogMapper.insert(logRow);
                m.put("logId", logRow.getId());

                // 异步向 Python 上报曝光，写入 Redis dish:ctr:{dishId} 分母，不阻塞首页响应
                final Long dishId = sd.dish.getId();
                applicationTaskExecutor.execute(() -> reportBehaviorToAi(userId, dishId, "expose", List.of()));
            }
            result.add(m);
        }
        return result;
    }

    /** 点击/下单反馈：幂等更新推荐日志并异步同步至 AI CTR 与画像统计（同 logId 重复点击不重复上报）。 */
    public void feedback(Long userId, Long logId, String action) {
        RecommendLog logRow = recommendLogMapper.selectById(logId);
        if (logRow == null || !logRow.getUserId().equals(userId)) return;
        if ("click".equals(action)) {
            if (Integer.valueOf(1).equals(logRow.getIsClicked())) return;
            logRow.setIsClicked(1);
        } else if ("order".equals(action)) {
            if (Integer.valueOf(1).equals(logRow.getIsOrdered())) return;
            logRow.setIsOrdered(1);
        } else {
            return;
        }
        recommendLogMapper.updateById(logRow);

        Long dishId = logRow.getDishId();
        if (dishId != null) {
            Dish dish = dishMapper.selectById(dishId);
            List<String> tags = parseTags(dish == null ? null : dish.getTags());
            applicationTaskExecutor.execute(() -> reportBehaviorToAi(userId, dishId, action, tags));
        }
    }

    private void reportBehaviorToAi(Long userId, Long dishId, String action, List<String> tags) {
        try {
            behaviorStatsService.recordFeedback(userId, dishId, action, tags);
        } catch (Exception e) {
            log.debug("behavior feedback skipped: {}", e.getMessage());
        }
    }

    private static List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String t : raw.split("[,，]")) {
            String trimmed = t.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    // ----------------------------------------------------------------
    // 四路召回
    // ----------------------------------------------------------------

    private List<ScoredDish> recall(Long userId, Double lng, Double lat) {
        Map<Long, ScoredDish> pool = new LinkedHashMap<>();

        Map<Long, Double> nearDistMap = nearbyMerchantDistances(lng, lat);
        Set<Long> nearIds = nearDistMap.keySet();
        if (nearIds.isEmpty()) {
            return List.of();
        }

        // 1. HOT：附近商家按月销量热门菜品
        recallHot(pool, nearIds);

        // 2. RECENT：近 7 天最近常点（按频次 + 时间衰减召回附近在售菜品）
        if (userId != null) recallRecentFrequent(pool, userId, nearIds);

        // 3. USERCF：Python/Java 批量写入的 UserCF 推荐（严格限制在附近可配送营业门店内）
        if (userId != null) recallUserCf(pool, userId, nearIds);

        // 4. TAG + GEO：用户画像 Top 标签（限制附近门店）+ 按距离由近到远召回
        if (userId != null) recallTag(pool, userId, nearIds);
        recallGeo(pool, nearDistMap);

        // 批量回填商家名称与评分，彻底消除 putPool 内逐条 merchantMapper.selectById 的 N+1
        List<ScoredDish> candidates = new ArrayList<>(pool.values());
        Set<Long> mIds = candidates.stream()
                .map(sd -> sd.dish.getMerchantId())
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (!mIds.isEmpty()) {
            Map<Long, Merchant> mMap = merchantMapper.selectBatchIds(mIds).stream()
                    .filter(Objects::nonNull)
                    .collect(Collectors.toMap(Merchant::getId, x -> x, (a, b) -> a));
            for (ScoredDish sd : candidates) {
                Merchant m = mMap.get(sd.dish.getMerchantId());
                if (m != null) {
                    sd.merchantName = m.getShopName() == null ? "" : m.getShopName();
                    sd.merchantRating = m.getRating() == null ? 4.5 : m.getRating().doubleValue();
                }
            }
        }
        return candidates;
    }

    /** 返回附近营业且审核通过门店的距离映射（id -> km）；若传入坐标且周边无店则返回空映射，不再静默回退全国门店 */
    private Map<Long, Double> nearbyMerchantDistances(Double lng, Double lat) {
        List<Merchant> open = merchantMapper.selectList(
                new QueryWrapper<Merchant>().eq("open_status", 1).eq("audit_status", 1));
        double defaultRadius = sysConfigService.getDouble("delivery.radius_km", 5.0);
        Map<Long, Double> distMap = new LinkedHashMap<>();
        boolean hasCoord = lng != null && lat != null;
        for (Merchant m : open) {
            if (!hasCoord) {
                distMap.put(m.getId(), 0.0);
                continue;
            }
            if (m.getLng() == null || m.getLat() == null) {
                continue;
            }
            double radius = (m.getDeliveryRadiusKm() != null && m.getDeliveryRadiusKm().doubleValue() > 0)
                    ? m.getDeliveryRadiusKm().doubleValue()
                    : defaultRadius;
            double dist = GeoUtil.distanceKm(lng, lat,
                    m.getLng().doubleValue(), m.getLat().doubleValue());
            if (dist <= radius) {
                distMap.put(m.getId(), dist);
            }
        }
        return distMap;
    }

    private void recallHot(Map<Long, ScoredDish> pool, Set<Long> nearIds) {
        if (nearIds.isEmpty()) return;
        List<Dish> hot = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("status", 1).in("merchant_id", nearIds)
                .orderByDesc("monthly_sales").last("limit 20"));
        hot.forEach(d -> putPool(pool, d, "HOT", 1.0));
    }

    /** 近 7 天「最近常点」：统计用户近 7 天下单/加购频次与新鲜度，仅召回附近可配送且在售的菜品 */
    private void recallRecentFrequent(Map<Long, ScoredDish> pool, Long userId, Set<Long> nearIds) {
        if (nearIds.isEmpty()) return;
        LocalDateTime now = LocalDateTime.now();
        List<UserBehavior> behaviors = userBehaviorMapper.selectList(new QueryWrapper<UserBehavior>()
                .eq("user_id", userId)
                .in("action", List.of("ORDER", "CART"))
                .ge("created_at", now.minusDays(7))
                .orderByDesc("created_at")
                .last("limit 200"));
        if (behaviors == null || behaviors.isEmpty()) return;

        Map<Long, Double> scoreByDish = new LinkedHashMap<>();
        for (UserBehavior b : behaviors) {
            if (b.getDishId() == null) continue;
            double baseWeight = "ORDER".equalsIgnoreCase(b.getAction()) ? 3.0 : 1.0;
            long hoursAgo = b.getCreatedAt() == null ? 24L
                    : Math.max(0L, java.time.Duration.between(b.getCreatedAt(), now).toHours());
            double decay = Math.exp(-hoursAgo / 72.0); // 3 天半衰，越近权重越高
            scoreByDish.merge(b.getDishId(), baseWeight * (0.5 + 0.5 * decay), Double::sum);
        }

        List<Map.Entry<Long, Double>> topRecent = scoreByDish.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(20)
                .toList();
        if (!topRecent.isEmpty()) {
            Map<Long, Dish> dishMap = com.waimai.common.util.BatchLoaders.mapById(
                    dishMapper, topRecent.stream().map(Map.Entry::getKey).toList(), Dish::getId);
            for (Map.Entry<Long, Double> e : topRecent) {
                Dish d = dishMap.get(e.getKey());
                if (d != null && Integer.valueOf(1).equals(d.getStatus())
                        && nearIds.contains(d.getMerchantId())) {
                    putPool(pool, d, "RECENT", e.getValue());
                }
            }
        }
    }

    private void recallUserCf(Map<Long, ScoredDish> pool, Long userId, Set<Long> nearIds) {
        if (nearIds.isEmpty() || redis == null || com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        List<String> recs;
        try {
            recs = redis.opsForList().range("user:cf:" + userId, 0, 29);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            return;
        }
        if (recs == null || recs.isEmpty()) return;
        Map<Long, Double> scoreById = new LinkedHashMap<>();
        for (String s : recs) {
            if (s == null || !s.contains(":")) continue;
            try {
                String[] parts = s.split(":", 2);
                Long did = Long.valueOf(parts[0].trim());
                double score = Double.parseDouble(parts[1].trim());
                if (Double.isFinite(score)) {
                    scoreById.merge(did, score, Math::max);
                }
            } catch (NumberFormatException ignore) {
                // 忽略 Redis 脏条目
            }
        }
        if (scoreById.isEmpty()) return;
        List<Dish> dishes = dishMapper.selectBatchIds(scoreById.keySet());
        for (Dish d : dishes) {
            if (d != null && Integer.valueOf(1).equals(d.getStatus())
                    && nearIds.contains(d.getMerchantId())) {
                putPool(pool, d, "USERCF", scoreById.getOrDefault(d.getId(), 0.0));
            }
        }
    }

    private void recallTag(Map<Long, ScoredDish> pool, Long userId, Set<Long> nearIds) {
        if (nearIds.isEmpty() || redis == null || com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        Map<Object, Object> profile;
        try {
            profile = redis.opsForHash().entries("user:profile:" + userId);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            return;
        }
        if (profile == null || profile.isEmpty()) return;
        profile.entrySet().stream()
                .map(e -> Map.entry(String.valueOf(e.getKey()), parseDoubleSafe(e.getValue(), Double.NaN)))
                .filter(e -> Double.isFinite(e.getValue()))
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(5)
                .forEach(e -> {
                    String tag = e.getKey();
                    if (tag.startsWith("cat:")) return;   // 分类标签走 GEO 路
                    dishMapper.selectList(new QueryWrapper<Dish>()
                            .eq("status", 1)
                            .in("merchant_id", nearIds)
                            .like("tags", tag)
                            .last("limit 10"))
                            .forEach(d -> putPool(pool, d, "TAG", 1.0));
                });
    }

    private static double parseDoubleSafe(Object raw, double fallback) {
        if (raw == null) return fallback;
        try {
            double v = Double.parseDouble(String.valueOf(raw).trim());
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** GEO 路按「距离由近到远」批量召回附近门店菜品（8 次循环查库合并为 1 次 IN 查询） */
    private void recallGeo(Map<Long, ScoredDish> pool, Map<Long, Double> nearDistMap) {
        if (nearDistMap == null || nearDistMap.isEmpty()) return;
        List<Map.Entry<Long, Double>> closest = nearDistMap.entrySet().stream()
                .sorted(Map.Entry.comparingByValue())
                .limit(8)
                .collect(Collectors.toList());
        List<Long> topMerchantIds = closest.stream().map(Map.Entry::getKey).toList();
        List<Dish> allDishes = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("status", 1)
                .in("merchant_id", topMerchantIds)
                .orderByDesc("monthly_sales"));
        Map<Long, List<Dish>> byMerchant = com.waimai.common.util.BatchLoaders.groupBy(allDishes, Dish::getMerchantId);
        for (Map.Entry<Long, Double> entry : closest) {
            double distKm = entry.getValue() == null ? 0.0 : entry.getValue();
            double geoScore = 1.0 / (1.0 + Math.max(0.0, distKm));
            List<Dish> dishes = byMerchant.getOrDefault(entry.getKey(), List.of());
            int cap = Math.min(3, dishes.size());
            for (int i = 0; i < cap; i++) {
                putPool(pool, dishes.get(i), "GEO", geoScore);
            }
        }
    }

    // ----------------------------------------------------------------
    // 精排（加入 CTR 加权）
    // ----------------------------------------------------------------

    private double readWeight(String primaryKey, String legacyKey, double def) {
        String v = sysConfigService.get(primaryKey);
        if (v == null || v.isBlank()) v = sysConfigService.get(legacyKey);
        if (v == null || v.isBlank()) return def;
        try {
            return Double.parseDouble(v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private List<ScoredDish> rank(List<ScoredDish> candidates, Long userId) {
        // 兼容管理端初始化的 rec.weight_* 与 recommend.weight.* 两套键名，修改后即时生效
        double wRec     = readWeight("rec.weight_rec",     "recommend.weight.rec",     0.4);
        double wQuality = readWeight("rec.weight_quality", "recommend.weight.quality", 0.3);
        double wCtr     = readWeight("rec.weight_ctr",     "recommend.weight.ctr",     0.2);
        double wBid     = readWeight("rec.weight_bid",     "recommend.weight.bid",     0.1);

        double maxSales = candidates.stream()
                .mapToDouble(s -> s.dish.getMonthlySales() == null ? 0 : s.dish.getMonthlySales())
                .max().orElse(1);
        if (maxSales <= 0) maxSales = 1;

        // 预读 CTR（批量读 Redis，避免 N+1）
        Map<Long, Double> ctrMap = batchReadCtr(
                candidates.stream().map(s -> s.dish.getId()).collect(Collectors.toList()));
        // 预读候选商家的有效竞价分（归一化到 [0, 1]，与权重 recommend.weight.bid 真实融合）
        Map<Long, Double> bidScoreMap = batchReadBidScores(
                candidates.stream().map(s -> s.dish.getMerchantId()).filter(Objects::nonNull).collect(Collectors.toSet()));

        // 按召回来源归一化 recScore 到 [0, 1]，防止 UserCF/ItemCF 累加分值量级压制其他权重
        Map<String, Double> maxBySource = new HashMap<>();
        for (ScoredDish s : candidates) {
            maxBySource.merge(s.source, Math.max(s.recScore, 0.0), Math::max);
        }

        for (ScoredDish s : candidates) {
            double sales  = s.dish.getMonthlySales() == null ? 0 : s.dish.getMonthlySales();
            double rating = s.merchantRating > 0 ? s.merchantRating : 4.5;
            double ctr    = ctrMap.getOrDefault(s.dish.getId(), 0.0);
            double bid    = bidScoreMap.getOrDefault(s.dish.getMerchantId(), 0.0);
            s.ctr = ctr;
            s.bidScore = bid;

            double denom        = Math.max(maxBySource.getOrDefault(s.source, 1.0), 1e-6);
            double normRec      = Math.min(1.0, Math.max(0.0, s.recScore / denom));
            double recScore     = normRec * sourceWeight(s.source);
            double qualityScore = 0.5 * (sales / maxSales) + 0.5 * (rating / 5.0);
            double ctrScore     = Math.min(ctr * 10, 1.0);   // CTR 归一化到 [0,1]
            double epsilon      = Math.random() * 0.005;

            double score = wRec * recScore + wQuality * qualityScore
                    + wCtr * ctrScore + wBid * bid + epsilon;
            s.finalScore = finite(score);
        }
        candidates.sort((a, b) -> Double.compare(b.finalScore, a.finalScore));
        return candidates;
    }

    /**
     * 读取候选商家的有效竞价计划（状态开启、未过期且未超今日预算），
     * 按商家取最高出价并做最大值归一化到 [0, 1]，融入融合精排。
     */
    private Map<Long, Double> batchReadBidScores(Set<Long> merchantIds) {
        Map<Long, Double> result = new HashMap<>();
        if (merchantIds == null || merchantIds.isEmpty()) return result;
        LocalDate today = LocalDate.now();
        List<BidCampaign> campaigns = bidCampaignMapper.selectList(new QueryWrapper<BidCampaign>()
                .eq("status", 1)
                .in("merchant_id", merchantIds)
                .ge("end_date", today));
        if (campaigns == null || campaigns.isEmpty()) return result;

        Map<Long, BigDecimal> walletBalMap = null;
        if (walletAccountMapper != null) {
            walletBalMap = new HashMap<>();
            List<WalletAccount> wallets = walletAccountMapper.selectList(new QueryWrapper<WalletAccount>()
                    .eq("owner_type", WalletService.OWNER_MERCHANT)
                    .in("owner_id", merchantIds));
            if (wallets != null) {
                for (WalletAccount w : wallets) {
                    walletBalMap.put(w.getOwnerId(), w.getBalance() == null ? BigDecimal.ZERO : w.getBalance());
                }
            }
        }

        // 读取平台统一 CPC 单价（bid.cpc.default_bid），与 BidService.platformUnitBid() 保持一致
        BigDecimal unitBid = BigDecimal.valueOf(Math.max(0.01, sysConfigService.getDouble("bid.cpc.default_bid", 0.50)));
        Map<Long, Double> maxBidByMerchant = new HashMap<>();
        double globalMax = 0.0;
        for (BidCampaign c : campaigns) {
            if (c.getStartDate() != null && c.getStartDate().isAfter(today)) continue;
            if (c.getDailyBudget() != null && c.getTodaySpent() != null
                    && c.getTodaySpent().compareTo(c.getDailyBudget()) >= 0) continue;
            // 校验商户钱包余额（欠费或余额不足单次点击费时不给竞价加权）
            if (walletBalMap != null) {
                BigDecimal bal = walletBalMap.getOrDefault(c.getMerchantId(), BigDecimal.ZERO);
                if (bal.compareTo(BigDecimal.ZERO) <= 0 || bal.compareTo(unitBid) < 0) {
                    continue;
                }
            }
            double b = unitBid.doubleValue();
            maxBidByMerchant.merge(c.getMerchantId(), b, Math::max);
            if (b > globalMax) globalMax = b;
        }
        if (globalMax <= 0) return result;
        for (Map.Entry<Long, Double> e : maxBidByMerchant.entrySet()) {
            result.put(e.getKey(), e.getValue() / globalMax);
        }
        return result;
    }

    /** 使用 Redis Pipeline 一次网络往返批量读取所有候选菜品的 CTR，消除 N 次 hgetall；Redis 离线时直接短路不阻塞 */
    @SuppressWarnings("unchecked")
    private Map<Long, Double> batchReadCtr(List<Long> dishIds) {
        Map<Long, Double> result = new HashMap<>();
        if (dishIds == null || dishIds.isEmpty() || redis == null || com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            return result;
        }
        try {
            List<Object> piped = redis.executePipelined((org.springframework.data.redis.core.RedisCallback<Object>) conn -> {
                for (Long did : dishIds) {
                    conn.hashCommands().hGetAll(("dish:ctr:" + did).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                return null;
            });
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            if (piped != null && piped.size() == dishIds.size()) {
                for (int i = 0; i < dishIds.size(); i++) {
                    Object obj = piped.get(i);
                    if (!(obj instanceof Map<?, ?> h) || h.isEmpty()) continue;
                    double clicks = parseDoubleSafe(h.get("click"), 0.0);
                    double exposes = parseDoubleSafe(h.get("expose"), 0.0);
                    if (exposes > 0) result.put(dishIds.get(i), clicks / exposes);
                }
                return result;
            }
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            if (com.waimai.common.cache.HotCache.RedisCircuit.isConnectionFailure(e)
                    || com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
                return result;
            }
            // 仅在非连接异常（如单测 mock 不支持 pipeline）时降级回逐条读
        }
        for (Long did : dishIds) {
            if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) break;
            try {
                Map<Object, Object> h = redis.opsForHash().entries("dish:ctr:" + did);
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                if (h == null || h.isEmpty()) continue;
                double clicks = parseDoubleSafe(h.get("click"), 0.0);
                double exposes = parseDoubleSafe(h.get("expose"), 0.0);
                if (exposes > 0) result.put(did, clicks / exposes);
            } catch (Exception e) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                if (com.waimai.common.cache.HotCache.RedisCircuit.isConnectionFailure(e)) break;
            }
        }
        return result;
    }

    // ----------------------------------------------------------------
    // 重排（多样性：同商家最多 2 个）
    // ----------------------------------------------------------------

    private List<ScoredDish> rerank(List<ScoredDish> ranked, int n) {
        List<ScoredDish> out = new ArrayList<>();
        Map<Long, Integer> merchantCount = new HashMap<>();
        for (ScoredDish s : ranked) {
            int cnt = merchantCount.getOrDefault(s.dish.getMerchantId(), 0);
            if (cnt >= 2) continue;
            out.add(s);
            merchantCount.merge(s.dish.getMerchantId(), 1, Integer::sum);
            if (out.size() >= n) break;
        }
        return out;
    }

    // ----------------------------------------------------------------
    // 工具
    // ----------------------------------------------------------------

    private void putPool(Map<Long, ScoredDish> pool, Dish d, String source, double score) {
        ScoredDish sd = pool.get(d.getId());
        if (sd == null) {
            sd = new ScoredDish(d, source, score);
            pool.put(d.getId(), sd);
        } else {
            if (sourceWeight(source) > sourceWeight(sd.source)) sd.source = source;
            sd.recScore = Math.max(sd.recScore, score);
        }
    }

    private static double sourceWeight(String source) {
        return switch (source) {
            case "USERCF"  -> 0.45;
            case "RECENT"  -> 0.42;
            case "ITEMCF"  -> 0.40;
            case "TAG"     -> 0.25;
            case "HOT"     -> 0.15;
            case "GEO"     -> 0.10;
            default        -> 0.05;
        };
    }

    private static String defaultReasonOf(String source) {
        return switch (source) {
            case "USERCF" -> "与你口味相似的食客都在点";
            case "RECENT", "ITEMCF" -> "近 7 天常点，再来一份";
            case "TAG"    -> "精准匹配你的口味偏好";
            case "GEO"    -> "附近配送范围内的口碑热菜";
            default       -> "近期热门，很多人都在点";
        };
    }

    private static double finite(double v) {
        return (Double.isNaN(v) || Double.isInfinite(v)) ? 0.0 : v;
    }

    // ----------------------------------------------------------------
    // 内部数据类
    // ----------------------------------------------------------------

    static class ScoredDish {
        Dish dish;
        String source;
        String merchantName  = "";
        double recScore;
        double merchantRating = 4.5;
        double finalScore;
        double ctr = 0.0;
        double bidScore = 0.0;

        ScoredDish(Dish d, String source, double recScore) {
            this.dish      = d;
            this.source    = source;
            this.recScore  = recScore;
        }
    }
}
