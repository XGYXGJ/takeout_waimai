package com.waimai.common.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 基于 Redis 的固定窗口限流器，用于登录/注册等敏感入口防撞库与批量注册。
 *
 * <p>降级约定：Redis 不可用时<strong>放行</strong>。限流是保护措施，
 * 不能反过来把主流程（登录）打死——这与项目里购物车、幂等锁的降级口径一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitUtil {

    private final StringRedisTemplate redis;

    /**
     * 固定窗口原子限流 Lua：单次往返完成 INCR + 首次/无 TTL 补 EXPIRE，
     * 彻底杜绝 INCR 成功但 EXPIRE 失败导致限流 Key 永不过期的边界问题。
     */
    private static final DefaultRedisScript<Long> RATE_LIMIT_SCRIPT = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) " +
            "if c == 1 or redis.call('TTL', KEYS[1]) == -1 then " +
            "  redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1])) " +
            "end " +
            "return c",
            Long.class
    );

    /**
     * 计数并判断是否放行。
     *
     * @param key           限流维度键，如 {@code rl:login:127.0.0.1}
     * @param limit         窗口内允许的最大次数
     * @param windowSeconds 窗口长度（秒）
     * @return true = 允许通过；false = 已超限
     */
    public boolean allow(String key, int limit, int windowSeconds) {
        if (windowSeconds <= 0) return true;
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return true;
        try {
            Long count = redis.execute(RATE_LIMIT_SCRIPT, List.of(key), String.valueOf(windowSeconds));
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            if (count == null) return true;
            return count <= limit;
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("限流器不可用，放行本次请求 key={} err={}", key, e.getMessage());
            return true;
        }
    }

    /**
     * 取客户端真实 IP（防 X-Forwarded-For 伪造绕过限流与匿名广告去重）：
     * - 仅当直连来源为可信内网/回环反向代理时才采信代理头；
     * - 优先采信由边缘反代覆写的 X-Real-IP（Nginx 置为 $remote_addr）；
     * - 仅当无 X-Real-IP 时才解析 X-Forwarded-For，并自右向左跳过可信内网代理取首个非代理 IP，防止客户端在最左侧伪造头。
     */
    public static String clientIp(jakarta.servlet.http.HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (isTrustedProxy(remote)) {
            String real = request.getHeader("X-Real-IP");
            if (real != null && !real.isBlank()) {
                return real.trim();
            }
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                String[] parts = xff.split(",");
                String fallback = null;
                for (int i = parts.length - 1; i >= 0; i--) {
                    String candidate = parts[i].trim();
                    if (candidate.isEmpty()) continue;
                    if (fallback == null) fallback = candidate;
                    if (!isTrustedProxy(candidate)) {
                        return candidate;
                    }
                }
                if (fallback != null) return fallback;
            }
        }
        return remote == null ? "unknown" : remote;
    }

    private static boolean isTrustedProxy(String ip) {
        if (ip == null || ip.isBlank()) return false;
        return "127.0.0.1".equals(ip)
                || "::1".equals(ip)
                || "0:0:0:0:0:0:0:1".equals(ip)
                || ip.startsWith("10.")
                || ip.startsWith("192.168.")
                || ip.startsWith("172.16.") || ip.startsWith("172.17.")
                || ip.startsWith("172.18.") || ip.startsWith("172.19.")
                || ip.startsWith("172.2") || ip.startsWith("172.30.") || ip.startsWith("172.31.");
    }
}
