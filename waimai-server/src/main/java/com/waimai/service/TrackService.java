package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
        // 最新位置（带 TTL，避免僵尸 key 永久残留）
        redis.opsForValue().set("rider:loc:" + rider.getId(), JsonUtil.toJson(
                Map.of("lng", lng, "lat", lat, "ts", ts)), LOC_TTL);
        // 轨迹历史（保留最近500点并续期 TTL）
        String key = "rider:track:" + rider.getId();
        redis.opsForZSet().add(key, lng + "," + lat, ts);
        Long size = redis.opsForZSet().zCard(key);
        if (size != null && size > 500) {
            redis.opsForZSet().removeRange(key, 0, size - 500 - 1);
        }
        redis.expire(key, TRACK_TTL);
        // 推送给订阅该订单的用户
        if (orderId != null) {
            wsPusher.pushRiderLocation(orderId, lng, lat);
        }
    }

    /**
     * 骑手最近一次上报的位置；Redis 缺失时回退查 rider_location 表最新一条归档记录。
     *
     * <p>Redis 里的值被外部写坏或暂时不可用时回退 DB / 返回 null 而不是抛异常 ——
     * 一条脏数据不该让抢单大厅整页 500（调用方都做了 null 判断）。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> latest(Long riderId) {
        if (riderId == null) return null;
        try {
            String json = redis.opsForValue().get("rider:loc:" + riderId);
            if (json != null && !json.isBlank()) {
                Map<String, Object> m = JsonUtil.fromJson(json, Map.class);
                if (m != null && m.get("lng") != null && m.get("lat") != null) {
                    return m;
                }
            }
        } catch (Exception e) {
            log.warn("[轨迹] 读取 rider:loc:{} 失败，回退 DB 查询：{}", riderId, e.getMessage());
        }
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
        var set = redis.opsForZSet().rangeWithScores(key, 0, -1);
        if (set == null || set.isEmpty()) return 0;

        // 对订单行加 FOR UPDATE 串行化同单并发归档，避免两个事务读到同一 lastArchivedAt 水位线导致轨迹点双写
        Orders order = ordersMapper.selectOne(new QueryWrapper<Orders>()
                .eq("id", orderId)
                .last("FOR UPDATE"));
        if (order == null) {
            order = ordersMapper.selectById(orderId);
        }
        long since = Math.max(lastArchivedAt(riderId, orderId), orderStartMs(order));

        List<RiderLocation> batch = new ArrayList<>();
        for (ZSetOperations.TypedTuple<String> t : set) {
            if (t.getValue() == null || t.getScore() == null) continue;
            long pointMs = t.getScore().longValue();
            if (pointMs <= since) continue;   // 已归档或属于上一单
            String[] ll = t.getValue().split(",");
            if (ll.length < 2) continue;
            try {
                RiderLocation loc = new RiderLocation();
                loc.setRiderId(riderId);
                loc.setOrderId(orderId);
                loc.setLng(new java.math.BigDecimal(ll[0]));
                loc.setLat(new java.math.BigDecimal(ll[1]));
                loc.setTsMs(pointMs);
                loc.setCreatedAt(LocalDateTime.ofInstant(
                        Instant.ofEpochMilli(pointMs), ZoneId.systemDefault()));
                batch.add(loc);
            } catch (RuntimeException ignored) {
                // 脏点（数字越界 / 时间戳异常）直接跳过，不让一条坏数据毁掉整次归档
            }
            if (batch.size() >= 500) break;
        }
        batch.forEach(riderLocationMapper::insert);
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
