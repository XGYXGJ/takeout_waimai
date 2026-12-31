package com.waimai.ai.engine;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.entity.Dish;
import com.waimai.entity.Merchant;
import com.waimai.entity.UserBehavior;
import com.waimai.mapper.DishMapper;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.UserBehaviorMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 推荐行为统计与 UserCF 批处理服务（Java 原生实现，替代原 Python behavior.py + usercf.py + scheduler.py）。
 *
 * <p>统一维护以下 Redis Key：
 * <ul>
 *   <li>{@code dish:ctr:{dishId}}       — Hash{click, expose}, TTL 7d</li>
 *   <li>{@code user:cf:{userId}}        — List&lt;"dishId:score"&gt; Top-30, TTL 2h</li>
 *   <li>{@code user:profile:{userId}}   — Hash&lt;tag → score&gt;, TTL 24h（合并 user:pref:{userId}）</li>
 *   <li>{@code rec:usercf:last_run}     — 上次批处理时间戳（秒），TTL 24h</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BehaviorStatsService {

    private static final Map<String, Double> FEEDBACK_DELTA = Map.of(
            "click", 1.0,
            "order", 3.0,
            "favorite", 2.0,
            "expose", 0.0
    );

    private static final Map<String, Double> BEHAVIOR_WEIGHT = Map.of(
            "ORDER", 3.0,
            "FAVORITE", 2.0,
            "FAV", 2.0,
            "CART", 1.5,
            "CLICK", 1.0,
            "VIEW", 0.5
    );

    private final UserBehaviorMapper userBehaviorMapper;
    private final DishMapper dishMapper;
    private final MerchantMapper merchantMapper;
    private final StringRedisTemplate redis;
    private final AsyncTaskExecutor applicationTaskExecutor;

    /** 应用就绪后异步预热一次 UserCF（失败只告警，不影响启动） */
    @EventListener(ApplicationReadyEvent.class)
    public void warmupOnReady() {
        applicationTaskExecutor.execute(() -> {
            try {
                runUserCfBatch();
            } catch (Exception e) {
                log.warn("[UserCF] 启动预热失败（等待整点定时重试）：{}", e.getMessage());
            }
        });
    }

    /** 实时写入推荐曝光/点击/下单/收藏反馈到 Redis CTR 与用户标签画像 */
    public void recordFeedback(Long userId, Long dishId, String action, List<String> tags) {
        if (userId == null || dishId == null || action == null) return;
        String act = action.trim().toLowerCase(Locale.ROOT);
        Double delta = FEEDBACK_DELTA.get(act);
        if (delta == null) return;

        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        try {
            String ctrKey = "dish:ctr:" + dishId;
            if ("expose".equals(act)) {
                redis.opsForHash().increment(ctrKey, "expose", 1.0);
            } else {
                redis.opsForHash().increment(ctrKey, "click", delta);
                redis.opsForHash().increment(ctrKey, "expose", 1.0);
            }
            redis.expire(ctrKey, Duration.ofDays(7));

            if (delta > 0 && tags != null && !tags.isEmpty()) {
                String profileKey = "user:profile:" + userId;
                int limit = Math.min(tags.size(), 20);
                for (int i = 0; i < limit; i++) {
                    String tag = tags.get(i);
                    if (tag != null && !tag.isBlank()) {
                        redis.opsForHash().increment(profileKey, tag.trim(), delta);
                    }
                }
                redis.expire(profileKey, Duration.ofHours(24));
            }
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.debug("[Behavior] 反馈写入 Redis 跳过：{}", e.getMessage());
        }
    }

    /** 管理端推荐效果监控统计（字段口径与原 Python /ai/behavior/stats 完全一致） */
    public Map<String, Object> recommendStats() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            out.put("usercf_last_run", null);
            out.put("sampled_dishes", 0);
            out.put("total_clicks", 0.0);
            out.put("total_exposes", 0.0);
            out.put("overall_ctr", 0.0);
            out.put("degraded", true);
            return out;
        }
        try {
            String lastRun = redis.opsForValue().get("rec:usercf:last_run");
            double totalClicks = 0.0;
            double totalExposes = 0.0;
            int sampled = 0;

            ScanOptions opts = ScanOptions.scanOptions().match("dish:ctr:*").count(200).build();
            try (Cursor<String> cursor = redis.scan(opts)) {
                while (cursor.hasNext() && sampled < 2000) {
                    String key = cursor.next();
                    Map<Object, Object> h = redis.opsForHash().entries(key);
                    if (h != null && !h.isEmpty()) {
                        totalClicks += parseDouble(h.get("click"));
                        totalExposes += parseDouble(h.get("expose"));
                    }
                    sampled++;
                }
            }
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();

            double overallCtr = totalExposes > 0
                    ? Math.round((totalClicks / totalExposes) * 10000.0) / 10000.0
                    : 0.0;
            out.put("usercf_last_run", lastRun);
            out.put("sampled_dishes", sampled);
            out.put("total_clicks", totalClicks);
            out.put("total_exposes", totalExposes);
            out.put("overall_ctr", overallCtr);
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("[Behavior] 读取推荐统计失败：{}", e.getMessage());
            out.put("usercf_last_run", null);
            out.put("sampled_dishes", 0);
            out.put("total_clicks", 0.0);
            out.put("total_exposes", 0.0);
            out.put("overall_ctr", 0.0);
            out.put("error", e.getMessage());
            out.put("degraded", true);
        }
        return out;
    }

    /** 每小时 UserCF 协同过滤 + 用户画像批处理 */
    public Map<String, Object> runUserCfBatch() {
        long t0 = System.currentTimeMillis();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("status", "ok");
        summary.put("users", 0);
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            summary.put("status", "skipped_redis_offline");
            return summary;
        }

        List<UserBehavior> behaviors = userBehaviorMapper.selectList(
                new QueryWrapper<UserBehavior>()
                        .ge("created_at", LocalDateTime.now().minusDays(30))
                        .isNotNull("dish_id")
                        .orderByDesc("created_at")
                        .last("LIMIT 200000"));
        if (behaviors == null || behaviors.isEmpty()) {
            log.info("[UserCF] 近 30 天无行为数据，跳过本次计算");
            summary.put("status", "skipped");
            return summary;
        }

        // 1. 构建用户-菜品隐式评分矩阵（同一用户对同一菜品取最高权重）
        Map<Long, Map<Long, Double>> matrix = new HashMap<>();
        for (UserBehavior b : behaviors) {
            if (b.getUserId() == null || b.getDishId() == null) continue;
            double w = BEHAVIOR_WEIGHT.getOrDefault(
                    b.getAction() == null ? "" : b.getAction().toUpperCase(Locale.ROOT), 0.5);
            matrix.computeIfAbsent(b.getUserId(), k -> new HashMap<>())
                    .merge(b.getDishId(), w, Math::max);
        }

        // 2. 计算 UserCF Top-30 推荐写入 Redis user:cf:{userId}
        List<Long> users = new ArrayList<>(matrix.keySet());
        for (Long uid : users) {
            Map<Long, Double> vecA = matrix.get(uid);
            List<Map.Entry<Long, Double>> simUsers = new ArrayList<>();
            for (Long other : users) {
                if (other.equals(uid)) continue;
                double sim = cosineSim(vecA, matrix.get(other));
                if (sim > 0) {
                    simUsers.add(Map.entry(other, sim));
                }
            }
            simUsers.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
            if (simUsers.size() > 20) simUsers = simUsers.subList(0, 20);

            Map<Long, Double> scores = new HashMap<>();
            for (Map.Entry<Long, Double> su : simUsers) {
                double sim = su.getValue();
                for (Map.Entry<Long, Double> dr : matrix.get(su.getKey()).entrySet()) {
                    if (!vecA.containsKey(dr.getKey())) {
                        scores.merge(dr.getKey(), sim * dr.getValue(), Double::sum);
                    }
                }
            }
            List<String> vals = scores.entrySet().stream()
                    .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                    .limit(30)
                    .map(e -> e.getKey() + ":" + String.format(Locale.ROOT, "%.4f", e.getValue()))
                    .toList();

            String key = "user:cf:" + uid;
            redis.delete(key);
            if (!vals.isEmpty()) {
                redis.opsForList().rightPushAll(key, vals);
                redis.expire(key, 2, TimeUnit.HOURS);
            }
        }

        // 2.5 计算 ItemCF 菜品共现相似度 Top-50 写入 Redis dish:sim:{dishId}
        int itemSimDishes = computeItemSimilarityBatch();

        // 3. 更新用户标签画像 user:profile:{userId}（合并冷启动 user:pref:{userId}）
        updateUserProfiles(matrix);

        redis.opsForValue().set("rec:usercf:last_run",
                String.valueOf(Instant.now().getEpochSecond()), Duration.ofHours(24));

        long elapsedMs = System.currentTimeMillis() - t0;
        summary.put("users", users.size());
        summary.put("itemSimDishes", itemSimDishes);
        summary.put("elapsedMs", elapsedMs);
        log.info("[UserCF+ItemCF] 批处理完成：users={}，itemSimDishes={}，耗时 {}ms",
                users.size(), itemSimDishes, elapsedMs);
        return summary;
    }

    /** 计算 ItemCF 菜品共现余弦相似度（近 90 天行为），写入 Redis dish:sim:{dishId} */
    public int computeItemSimilarityBatch() {
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return 0;
        List<UserBehavior> behaviors = userBehaviorMapper.selectList(
                new QueryWrapper<UserBehavior>()
                        .ge("created_at", LocalDateTime.now().minusDays(90))
                        .isNotNull("dish_id")
                        .last("LIMIT 200000"));
        if (behaviors == null || behaviors.isEmpty()) return 0;

        Map<Long, Set<Long>> userDishes = new HashMap<>();
        for (UserBehavior b : behaviors) {
            if (b.getUserId() == null || b.getDishId() == null) continue;
            userDishes.computeIfAbsent(b.getUserId(), k -> new HashSet<>()).add(b.getDishId());
        }

        Map<Long, Map<Long, Integer>> cooccur = new HashMap<>();
        Map<Long, Integer> dishPop = new HashMap<>();
        for (Set<Long> dishes : userDishes.values()) {
            List<Long> list = new ArrayList<>(dishes);
            for (Long d : list) dishPop.merge(d, 1, Integer::sum);
            for (int i = 0; i < list.size(); i++) {
                for (int j = i + 1; j < list.size(); j++) {
                    Long a = list.get(i), b = list.get(j);
                    cooccur.computeIfAbsent(a, k -> new HashMap<>()).merge(b, 1, Integer::sum);
                    cooccur.computeIfAbsent(b, k -> new HashMap<>()).merge(a, 1, Integer::sum);
                }
            }
        }

        for (Map.Entry<Long, Map<Long, Integer>> e : cooccur.entrySet()) {
            Long a = e.getKey();
            double popA = Math.max(dishPop.getOrDefault(a, 1), 1);
            List<String> sims = e.getValue().entrySet().stream()
                    .map(x -> Map.entry(x.getKey(),
                            x.getValue() / Math.sqrt(popA * Math.max(dishPop.getOrDefault(x.getKey(), 1), 1))))
                    .sorted((x, y) -> Double.compare(y.getValue(), x.getValue()))
                    .limit(50)
                    .map(x -> x.getKey() + ":" + String.format(Locale.ROOT, "%.4f", x.getValue()))
                    .toList();
            String key = "dish:sim:" + a;
            redis.delete(key);
            if (!sims.isEmpty()) {
                redis.opsForList().rightPushAll(key, sims);
                redis.expire(key, 6, TimeUnit.HOURS);
            }
        }
        return cooccur.size();
    }

    private void updateUserProfiles(Map<Long, Map<Long, Double>> matrix) {
        List<Dish> activeDishes = dishMapper.selectList(new QueryWrapper<Dish>().eq("status", 1));
        Map<Long, Dish> dishMap = activeDishes.stream()
                .collect(Collectors.toMap(Dish::getId, d -> d, (a, b) -> a));

        Set<Long> merchantIds = activeDishes.stream()
                .map(Dish::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Integer> merchantCategoryMap = new HashMap<>();
        if (!merchantIds.isEmpty()) {
            for (Merchant m : merchantMapper.selectBatchIds(merchantIds)) {
                if (m.getCategoryId() != null) {
                    merchantCategoryMap.put(m.getId(), m.getCategoryId());
                }
            }
        }

        for (Map.Entry<Long, Map<Long, Double>> entry : matrix.entrySet()) {
            Long uid = entry.getKey();
            Map<String, Double> tagWeights = new HashMap<>();
            for (Map.Entry<Long, Double> ds : entry.getValue().entrySet()) {
                Dish dish = dishMap.get(ds.getKey());
                if (dish == null) continue;
                double score = ds.getValue();
                if (dish.getTags() != null && !dish.getTags().isBlank()) {
                    for (String t : dish.getTags().split("[,，]")) {
                        String tag = t.trim();
                        if (!tag.isEmpty()) tagWeights.merge(tag, score, Double::sum);
                    }
                }
                Integer catId = merchantCategoryMap.get(dish.getMerchantId());
                if (catId != null) {
                    tagWeights.merge("cat:" + catId, score, Double::sum);
                }
            }

            // 合并冷启动问卷偏好，避免单次行为把用户声明偏好覆盖掉
            Map<Object, Object> prefRaw = redis.opsForHash().entries("user:pref:" + uid);
            if (prefRaw != null) {
                for (Map.Entry<Object, Object> pe : prefRaw.entrySet()) {
                    double v = parseDouble(pe.getValue());
                    if (v > 0) {
                        tagWeights.merge(String.valueOf(pe.getKey()), v * 0.5, Double::sum);
                    }
                }
            }

            if (tagWeights.isEmpty()) continue;
            double maxW = tagWeights.values().stream().mapToDouble(Double::doubleValue).max().orElse(1.0);
            if (maxW <= 0) maxW = 1.0;

            Map<String, String> normalized = new LinkedHashMap<>();
            for (Map.Entry<String, Double> tw : tagWeights.entrySet()) {
                normalized.put(tw.getKey(), String.format(Locale.ROOT, "%.4f", tw.getValue() / maxW));
            }
            String key = "user:profile:" + uid;
            redis.delete(key);
            redis.opsForHash().putAll(key, normalized);
            redis.expire(key, Duration.ofHours(24));
        }
    }

    private static double cosineSim(Map<Long, Double> a, Map<Long, Double> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
        double dot = 0.0;
        for (Map.Entry<Long, Double> e : a.entrySet()) {
            Double bv = b.get(e.getKey());
            if (bv != null) dot += e.getValue() * bv;
        }
        if (dot == 0.0) return 0.0;
        double normA = 0.0;
        for (double v : a.values()) normA += v * v;
        double normB = 0.0;
        for (double v : b.values()) normB += v * v;
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom == 0.0 ? 0.0 : dot / denom;
    }

    private static double parseDouble(Object v) {
        if (v == null) return 0.0;
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }
}
