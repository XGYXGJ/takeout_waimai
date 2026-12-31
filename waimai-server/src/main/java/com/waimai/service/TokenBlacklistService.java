package com.waimai.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Date;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Token 黑名单与全端会话吊销服务（Redis 主存储 + 本机内存兜底 + 生产可配置 Fail-Closed）：
 * - 主动登出：将 Access / Refresh Token 摘要写入 Redis 与本机短期兜底表
 * - 修改密码 / 封禁：记录吊销时间戳，早于该时间签发的旧 Token 全部失效
 * - Redis 故障时：始终优先命中本机内存兜底；若配置 {@code waimai.security.token-blacklist-fail-closed=true}（prod 默认开启）则直接 Fail-Closed 拒绝放行。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TokenBlacklistService {

    private static final String PREFIX_BL = "auth:bl:";
    private static final String PREFIX_PWD_AT = "auth:pwd_changed:";
    private static final Duration PWD_RECORD_TTL = Duration.ofDays(31);
    private static final int LOCAL_CACHE_MAX_SIZE = 10_000;

    private final StringRedisTemplate redis;

    @Value("${waimai.security.token-blacklist-fail-closed:false}")
    private boolean failClosedOnRedisError = false;

    /** 本机内存兜底表（tokenHash -> 过期时间戳 ms），防止单机 Redis 瞬时抖动放行已登出 token */
    private final ConcurrentHashMap<String, Long> localBlacklist = new ConcurrentHashMap<>();
    /** 本机内存吊销时间戳兜底（userId -> 吊销时间戳 ms） */
    private final ConcurrentHashMap<Long, Long> localRevokedAt = new ConcurrentHashMap<>();

    public void blacklist(String token, Date expiresAt) {
        if (token == null || token.isBlank()) return;
        long now = System.currentTimeMillis();
        long ttlMs = expiresAt == null ? 2 * 3600_000L : expiresAt.getTime() - now;
        if (ttlMs <= 0) return;
        String hash = sha256(token);
        if (localBlacklist.size() >= LOCAL_CACHE_MAX_SIZE) {
            localBlacklist.entrySet().removeIf(e -> e.getValue() <= now);
            // 若未过期条目仍超上限，仅保留新插入并避免无界增长（逐出约 1/4 最早到期条目）
            if (localBlacklist.size() >= LOCAL_CACHE_MAX_SIZE) {
                localBlacklist.entrySet().stream()
                        .sorted(java.util.Map.Entry.comparingByValue())
                        .limit(LOCAL_CACHE_MAX_SIZE / 4)
                        .map(java.util.Map.Entry::getKey)
                        .toList()
                        .forEach(localBlacklist::remove);
            }
        }
        localBlacklist.put(hash, now + ttlMs);
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        try {
            redis.opsForValue().set(PREFIX_BL + hash, "1", Duration.ofMillis(ttlMs));
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("写入 Redis Token 黑名单失败（已写入本机兜底）: {}", e.getMessage());
        }
    }

    public boolean isBlacklisted(String token) {
        if (token == null || token.isBlank()) return false;
        String hash = sha256(token);
        Long localExp = localBlacklist.get(hash);
        if (localExp != null) {
            if (localExp > System.currentTimeMillis()) {
                return true;
            }
            localBlacklist.remove(hash, localExp);
        }
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            return failClosedOnRedisError;
        }
        try {
            boolean hit = Boolean.TRUE.equals(redis.hasKey(PREFIX_BL + hash));
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            return hit;
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("查询 Redis Token 黑名单异常（failClosed={}）: {}", failClosedOnRedisError, e.getMessage());
            return failClosedOnRedisError;
        }
    }

    /** 修改密码后吊销该用户此前签发的所有历史 Token */
    public void revokeUserBeforeNow(Long userId) {
        if (userId == null) return;
        long ts = System.currentTimeMillis();
        putLocalRevoked(userId, ts);
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        try {
            redis.opsForValue().set(
                    PREFIX_PWD_AT + userId,
                    String.valueOf(ts),
                    PWD_RECORD_TTL
            );
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("记录密码变更时间失败（已写入本机兜底）: {}", e.getMessage());
        }
    }

    /** 账号被封禁时立即吊销该用户全部现有 Token（越过 1000ms 同秒容错窗口，零延迟生效） */
    public void revokeUserImmediately(Long userId) {
        if (userId == null) return;
        long ts = System.currentTimeMillis() + 2000L;
        putLocalRevoked(userId, ts);
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        try {
            redis.opsForValue().set(
                    PREFIX_PWD_AT + userId,
                    String.valueOf(ts),
                    PWD_RECORD_TTL
            );
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("记录账号封禁吊销时间失败（已写入本机兜底）: {}", e.getMessage());
        }
    }

    /** 检查该用户的 Token 签发时间是否早于最近一次改密/封禁时间 */
    public boolean isRevokedByPasswordChange(Long userId, Date issuedAt) {
        if (userId == null || issuedAt == null) return false;
        Long localTs = localRevokedAt.get(userId);
        if (localTs != null && issuedAt.getTime() + 1000L < localTs) {
            return true;
        }
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            return failClosedOnRedisError;
        }
        try {
            String val = redis.opsForValue().get(PREFIX_PWD_AT + userId);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            if (val == null || val.isBlank()) return false;
            long changedAt = Long.parseLong(val);
            // 留 1000ms 容错避免同秒签发误判
            return issuedAt.getTime() + 1000L < changedAt;
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("查询 Redis 吊销时间戳异常（failClosed={}）: {}", failClosedOnRedisError, e.getMessage());
            return failClosedOnRedisError;
        }
    }

    private void putLocalRevoked(Long userId, long ts) {
        if (localRevokedAt.size() >= LOCAL_CACHE_MAX_SIZE) {
            long cutoff = System.currentTimeMillis() - PWD_RECORD_TTL.toMillis();
            localRevokedAt.entrySet().removeIf(e -> e.getValue() < cutoff);
            if (localRevokedAt.size() >= LOCAL_CACHE_MAX_SIZE) {
                localRevokedAt.entrySet().stream()
                        .sorted(java.util.Map.Entry.comparingByValue())
                        .limit(LOCAL_CACHE_MAX_SIZE / 4)
                        .map(java.util.Map.Entry::getKey)
                        .toList()
                        .forEach(localRevokedAt::remove);
            }
        }
        localRevokedAt.merge(userId, ts, Math::max);
    }

    private String sha256(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return String.valueOf(raw.hashCode());
        }
    }
}
