package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.cache.HotCache;
import com.waimai.common.util.JsonUtil;
import com.waimai.entity.Orders;
import com.waimai.entity.Rider;
import com.waimai.entity.RiderLocation;
import com.waimai.mapper.OrdersMapper;
import com.waimai.mapper.RiderLocationMapper;
import com.waimai.mapper.RiderMapper;
import com.waimai.websocket.WsPusher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 骑手实时轨迹（L3）：
 * 真实 GPS 与模拟骑行共用同一条上报链路 → Redis 存储 → 订阅推送。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrackService {

    /** 骑手最新定位缓存过期时间 */
    private static final Duration LOC_TTL = Duration.ofHours(6);
    /** 骑手轨迹 ZSet 缓存过期时间 */
    private static final Duration TRACK_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redis;
    private final RiderMapper riderMapper;
    private final RiderLocationMapper riderLocationMapper;
    private final OrdersMapper ordersMapper;
    private final WsPusher wsPusher;

    private record LocalPoint(double lng, double lat, long ts) {}

    /** Redis 离线时的进程内实时定位与最近 500 点轨迹缓冲，保证无 Redis 时定位、推送与归档全链路正常 */
    private static final int MAX_LOCAL_RIDERS = 4096;
    private final ConcurrentHashMap<Long, Map<String, Object>> localLatestLoc = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Deque<LocalPoint>> localTrackBuffer = new ConcurrentHashMap<>();

    /** 校验经纬度为有限实数、处于合法地理范围且非 (0,0) 占位值 */
    public static boolean isValidCoord(double lng, double lat) {
        return Double.isFinite(lng) && Double.isFinite(lat)
                && lng >= -180.0 && lng <= 180.0
                && lat >= -90.0 && lat <= 90.0
                && !(Math.abs(lng) < 1e-6 && Math.abs(lat) < 1e-6);
    }

    /** 骑手位置上报（WS LOCATION_REPORT 或 HTTP POST /api/rider/location） */
    public void report(Long userId, double lng, double lat, Long orderId) {
        if (!isValidCoord(lng, lat)) return;
        Rider rider = riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", userId));
        if (rider == null || !Integer.valueOf(1).equals(rider.getAuditStatus())) return;
        long ts = System.currentTimeMillis();
        Map<String, Object> point = Map.of("lng", lng, "lat", lat, "ts", ts);
        boolean writtenToRedis = false;
        if (redis != null && !HotCache.RedisCircuit.isOpen()) {
            try {
                // 最新位置（带 TTL，避免僵尸 key 永久残留）
                redis.opsForValue().set("rider:loc:" + rider.getId(), JsonUtil.toJson(point), LOC_TTL);
                // 轨迹历史（保留最近500点并续期 TTL）
                String key = "rider:track:" + rider.getId();
                redis.opsForZSet().add(key, lng + "," + lat, ts);
                Long size = redis.opsForZSet().zCard(key);
                if (size != null && size > 500) {
                    redis.opsForZSet().removeRange(key, 0, size - 500 - 1);
                }
                redis.expire(key, TRACK_TTL);
                HotCache.RedisCircuit.recordSuccess();
                writtenToRedis = true;
            } catch (Exception e) {
                HotCache.RedisCircuit.recordFailure(e);
                log.warn("[轨迹] 写入 Redis 轨迹失败，已由本机内存缓冲接管 riderId={}: {}", rider.getId(), e.getMessage());
            }
        }
        if (!writtenToRedis) {
            pruneLocalTrackCachesIfNeeded(ts);
            localLatestLoc.put(rider.getId(), point);
            Deque<LocalPoint> buf = localTrackBuffer.computeIfAbsent(rider.getId(), k -> new ConcurrentLinkedDeque<>());
            buf.addLast(new LocalPoint(lng, lat, ts));
            while (buf.size() > 500) buf.pollFirst();
        }
        // 推送给订阅该订单的用户
        if (orderId != null) {
            wsPusher.pushRiderLocation(orderId, lng, lat);
        }
    }

    private void pruneLocalTrackCachesIfNeeded(long now) {
        if (localLatestLoc.size() >= MAX_LOCAL_RIDERS) {
            long locCutoff = now - LOC_TTL.toMillis();
            localLatestLoc.entrySet().removeIf(e -> extractTs(e.getValue()) < locCutoff);
            if (localLatestLoc.size() >= MAX_LOCAL_RIDERS) localLatestLoc.clear();
        }
        if (localTrackBuffer.size() >= MAX_LOCAL_RIDERS) {
            long trackCutoff = now - TRACK_TTL.toMillis();
            localTrackBuffer.entrySet().removeIf(e -> {
                LocalPoint tail = e.getValue().peekLast();
                return tail == null || tail.ts() < trackCutoff;
            });
            if (localTrackBuffer.size() >= MAX_LOCAL_RIDERS) localTrackBuffer.clear();
        }
    }

    private long extractTs(Map<String, Object> m) {
        if (m == null) return 0L;
        Object ts = m.get("ts");
        return ts instanceof Number n ? n.longValue() : 0L;
    }

    /**
     * 骑手最近一次上报的位置；同时比对 Redis 与本机离线缓冲的时间戳，避免 Redis 恢复瞬间定位倒退；
     * 两者皆无时回退查 rider_location 表最新一条归档记录。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> latest(Long riderId) {
        if (riderId == null) return null;
        Map<String, Object> redisPoint = null;
        if (redis != null && !HotCache.RedisCircuit.isOpen()) {
            try {
                String json = redis.opsForValue().get("rider:loc:" + riderId);
                HotCache.RedisCircuit.recordSuccess();
                if (json != null && !json.isBlank()) {
                    Map<String, Object> m = JsonUtil.fromJson(json, Map.class);
                    if (m != null && m.get("lng") != null && m.get("lat") != null) {
                        redisPoint = m;
                    }
                }
            } catch (Exception e) {
                HotCache.RedisCircuit.recordFailure(e);
                log.warn("[轨迹] 读取 rider:loc:{} 失败，回退本机/DB 查询：{}", riderId, e.getMessage());
            }
        }
        Map<String, Object> local = localLatestLoc.get(riderId);
        if (local != null && System.currentTimeMillis() - extractTs(local) > LOC_TTL.toMillis()) {
            localLatestLoc.remove(riderId, local);
            local = null;
        }
        if (redisPoint != null && local != null) {
            if (extractTs(redisPoint) >= extractTs(local)) {
                localLatestLoc.remove(riderId, local);
                return redisPoint;
            }
            return local;
        }
        if (redisPoint != null) return redisPoint;
        if (local != null) return local;
        return latestFromDb(riderId);
    }

    private Map<String, Object> latestFromDb(Long riderId) {
        try {
            RiderLocation last = riderLocationMapper.selectOne(new QueryWrapper<RiderLocation>()
                    .eq("rider_id", riderId)
                    .orderByDesc("id")
                    .last("limit 1"));
            if (last == null || last.getLng() == null || last.getLat() == null) {
                return null;
            }
            long ts = last.getTsMs() != null ? last.getTsMs()
                    : (last.getCreatedAt() != null
                    ? last.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    : 0L);
            return Map.of(
                    "lng", last.getLng().doubleValue(),
                    "lat", last.getLat().doubleValue(),
                    "ts", ts);
        } catch (Exception e) {
            log.warn("[轨迹] DB 回退查询 rider_location 失败 riderId={}: {}", riderId, e.getMessage());
            return null;
        }
    }

    /**
     * 把 Redis 里的轨迹增量归档到 MySQL（冷热分离）。
     *
     * <p>增量：只写「上次归档之后」新增的点，所以可以重复调用（取餐 / 送达 / 定时任务都会调），
     * 不会把同一条轨迹反复插进表里。已归档的最后时间优先取 {@code ts_ms} 毫秒水位线，
     * 避免 DATETIME 秒级截断导致同秒内重复归档或漏点。
     *
     * <p>轨迹 key 是<b>骑手级</b>（{@code rider:track:{riderId}}），不是订单级 ——
     * 同一骑手先后送两单时，第二单的归档会把第一单的旧点也捞出来。所以这里必须按
     * 「本单开始时间」裁剪，否则订单 B 的轨迹会从订单 A 的取货点开始。
     *
     * <p>{@code @Transactional}：并发调用（定时任务 + 送达）读到同一个 since 会双写。
     */
    @Transactional
    public int archive(Long riderId, Long orderId) {
        if (riderId == null || orderId == null) return 0;
        String key = "rider:track:" + riderId;
        // 始终合并 Redis 与本机离线缓冲中的轨迹点（按 ts 升序去重），避免横跨 Redis 断连/恢复时漏归档离线轨迹
        java.util.TreeMap<Long, LocalPoint> merged = new java.util.TreeMap<>();
        if (redis != null && !HotCache.RedisCircuit.isOpen()) {
            try {
                var set = redis.opsForZSet().rangeWithScores(key, 0, -1);
                HotCache.RedisCircuit.recordSuccess();
                if (set != null) {
                    for (ZSetOperations.TypedTuple<String> t : set) {
                        if (t.getValue() == null || t.getScore() == null) continue;
                        String[] ll = t.getValue().split(",");
                        if (ll.length < 2) continue;
                        try {
                            long tsVal = t.getScore().longValue();
                            merged.put(tsVal, new LocalPoint(Double.parseDouble(ll[0]), Double.parseDouble(ll[1]), tsVal));
                        } catch (NumberFormatException ignored) { }
                    }
                }
            } catch (Exception e) {
                HotCache.RedisCircuit.recordFailure(e);
                log.warn("[轨迹] 读取 Redis 轨迹归档失败，降级使用本机缓冲 riderId={}: {}", riderId, e.getMessage());
            }
        }
        Deque<LocalPoint> localBuf = localTrackBuffer.get(riderId);
        if (localBuf != null && !localBuf.isEmpty()) {
            for (LocalPoint pt : localBuf) {
                merged.putIfAbsent(pt.ts(), pt);
            }
        }
        if (merged.isEmpty()) return 0;

        // 对订单行加 FOR UPDATE 串行化同单并发归档，避免两个事务读到同一 lastArchivedAt 水位线导致轨迹点双写
        Orders order = ordersMapper.selectOne(new QueryWrapper<Orders>()
                .eq("id", orderId)
                .last("FOR UPDATE"));
        if (order == null) {
            order = ordersMapper.selectById(orderId);
        }
        long since = Math.max(lastArchivedAt(riderId, orderId), orderStartMs(order));

        List<RiderLocation> batch = new ArrayList<>();
        long maxArchivedTs = since;
        for (LocalPoint pt : merged.values()) {
            long pointMs = pt.ts();
            if (pointMs <= since) continue;   // 已归档或属于上一单
            try {
                RiderLocation loc = new RiderLocation();
                loc.setRiderId(riderId);
                loc.setOrderId(orderId);
                loc.setLng(java.math.BigDecimal.valueOf(pt.lng()));
                loc.setLat(java.math.BigDecimal.valueOf(pt.lat()));
                loc.setTsMs(pointMs);
                loc.setCreatedAt(LocalDateTime.ofInstant(
                        Instant.ofEpochMilli(pointMs), ZoneId.systemDefault()));
                batch.add(loc);
                if (pointMs > maxArchivedTs) maxArchivedTs = pointMs;
            } catch (RuntimeException ignored) {
                // 脏点（数字越界 / 时间戳异常）直接跳过，不让一条坏数据毁掉整次归档
            }
            if (batch.size() >= 500) break;
        }
        batch.forEach(riderLocationMapper::insert);
        // 仅在无其他在途并单时，延迟至事务提交后清理本机离线缓冲，防止回滚丢点或误删并单的未归档轨迹
        if (!batch.isEmpty() && localBuf != null) {
            final long watermark = maxArchivedTs;
            Long otherActive = ordersMapper.selectCount(new QueryWrapper<Orders>()
                    .eq("rider_id", riderId)
                    .ne("id", orderId)
                    .in("status", List.of("ACCEPTED", "WAITING_PICKUP", "DELIVERING")));
            if (otherActive == null || otherActive == 0L) {
                Runnable cleanup = () -> {
                    localBuf.removeIf(p -> p.ts() <= watermark);
                    if (localBuf.isEmpty()) localTrackBuffer.remove(riderId, localBuf);
                };
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            cleanup.run();
                        }
                    });
                } else {
                    cleanup.run();
                }
            }
        }
        return batch.size();
    }

    /**
     * 本单轨迹起点时间（优先取最早的接单/下单时间，不再优先取 pickupTime，
     * 避免先写入 pickupTime 再归档时把「骑手到店取餐前」的轨迹点全部裁剪掉）。
     */
    private long orderStartMs(Orders order) {
        if (order == null) return 0L;
        LocalDateTime t = order.getAcceptTime() != null ? order.getAcceptTime()
                : order.getCreatedAt() != null ? order.getCreatedAt()
                : order.getPickupTime();
        if (t == null) return 0L;
        return t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** 该骑手该订单已归档到的最后时间（epochMilli）；优先读毫秒水位线 ts_ms，没有则 0 */
    private long lastArchivedAt(Long riderId, Long orderId) {
        RiderLocation last = riderLocationMapper.selectOne(new QueryWrapper<RiderLocation>()
                .eq("rider_id", riderId)
                .eq("order_id", orderId)
                .orderByDesc("ts_ms")
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("limit 1"));
        if (last == null) return 0L;
        if (last.getTsMs() != null) return last.getTsMs();
        if (last.getCreatedAt() == null) return 0L;
        return last.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
