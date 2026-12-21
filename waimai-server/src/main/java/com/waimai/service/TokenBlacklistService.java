package com.waimai.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Date;
import java.util.HexFormat;

/**
 * Token 黑名单与全端会话吊销服务（基于 Redis，不可用时安全降级）。
 * - 主动登出：将 Access / Refresh Token 摘要写入黑名单，TTL 为剩余有效期
 * - 修改密码：记录密码变更时间戳，早于该时间签发的旧 Token 全部失效
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TokenBlacklistService {

    private static final String PREFIX_BL = "auth:bl:";
    private static final String PREFIX_PWD_AT = "auth:pwd_changed:";
    private static final Duration PWD_RECORD_TTL = Duration.ofDays(31);

    private final StringRedisTemplate redis;

    public void blacklist(String token, Date expiresAt) {
        if (token == null || token.isBlank()) return;
        long ttlMs = expiresAt == null ? 2 * 3600_000L : expiresAt.getTime() - System.currentTimeMillis();
        if (ttlMs <= 0) return;
        try {
            redis.opsForValue().set(PREFIX_BL + sha256(token), "1", Duration.ofMillis(ttlMs));
        } catch (Exception e) {
            log.warn("写入 Token 黑名单失败（已忽略）: {}", e.getMessage());
        }
    }

    public boolean isBlacklisted(String token) {
        if (token == null || token.isBlank()) return false;
        try {
            return Boolean.TRUE.equals(redis.hasKey(PREFIX_BL + sha256(token)));
        } catch (Exception e) {
            return false;
        }
    }

    /** 修改密码后吊销该用户此前签发的所有历史 Token */
    public void revokeUserBeforeNow(Long userId) {
        if (userId == null) return;
        try {
            redis.opsForValue().set(
                    PREFIX_PWD_AT + userId,
                    String.valueOf(System.currentTimeMillis()),
                    PWD_RECORD_TTL
            );
        } catch (Exception e) {
            log.warn("记录密码变更时间失败（已忽略）: {}", e.getMessage());
        }
    }

    /** 账号被封禁时立即吊销该用户全部现有 Token（越过 1000ms 同秒容错窗口，零延迟生效） */
    public void revokeUserImmediately(Long userId) {
        if (userId == null) return;
        try {
            redis.opsForValue().set(
                    PREFIX_PWD_AT + userId,
                    String.valueOf(System.currentTimeMillis() + 2000L),
                    PWD_RECORD_TTL
            );
        } catch (Exception e) {
            log.warn("记录账号封禁吊销时间失败（已忽略）: {}", e.getMessage());
        }
    }

    /** 检查该用户的 Token 签发时间是否早于最近一次改密时间 */
    public boolean isRevokedByPasswordChange(Long userId, Date issuedAt) {
        if (userId == null || issuedAt == null) return false;
        try {
            String val = redis.opsForValue().get(PREFIX_PWD_AT + userId);
            if (val == null || val.isBlank()) return false;
            long changedAt = Long.parseLong(val);
            // 留 1000ms 容错避免同秒签发误判
            return issuedAt.getTime() + 1000L < changedAt;
        } catch (Exception e) {
            return false;
        }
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
