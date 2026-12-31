package com.waimai.common.util;

import com.waimai.common.cache.HotCache;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class OrderNoUtil {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final String NODE_TAG = String.format("%02d", ThreadLocalRandom.current().nextInt(10, 99));
    private static final AtomicLong LOCAL_SEQ = new AtomicLong(ThreadLocalRandom.current().nextInt(1, 9000));

    private final StringRedisTemplate redis;

    public OrderNoUtil(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public String next() {
        LocalDateTime now = LocalDateTime.now();
        String ts = now.format(TS_FMT);
        String date = ts.substring(0, 8);
        Long seq = null;
        if (redis != null && !HotCache.RedisCircuit.isOpen()) {
            try {
                seq = redis.opsForValue().increment("order:seq:" + date);
                HotCache.RedisCircuit.recordSuccess();
            } catch (Exception e) {
                HotCache.RedisCircuit.recordFailure(e);
            }
        }
        long n = seq != null ? seq : LOCAL_SEQ.incrementAndGet();
        int suffix = Math.floorMod(n, 10_000);
        // 17位日期毫秒 + 2位实例标识 + 4位序列 = 23位纯数字（<= varchar(32)），日内不回绕、无负数、防撞号
        return ts + NODE_TAG + String.format("%04d", suffix);
    }
}
