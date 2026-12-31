package com.waimai.controller;

import com.waimai.common.annotation.PublicApi;
import com.waimai.common.cache.HotCache;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.service.BidService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Slf4j
@RestController
@RequestMapping("/api/common")
@RequiredArgsConstructor
public class BidController {

    private static final int IP_CLICK_LIMIT_PER_MIN = 30;
    private static final int ANON_IP_CLICK_LIMIT_PER_MIN = 10;
    private static final long DEDUP_WINDOW_MINUTES = 5L;

    private final BidService bidService;
    private final RateLimitUtil rateLimitUtil;
    private final StringRedisTemplate redis;
    /** Redis 离线时的本机 5 分钟点击去重兜底（防止无 Redis 时重复点击扣费） */
    private final ConcurrentHashMap<String, Long> localDedup = new ConcurrentHashMap<>();

    public R<java.util.Map<String, Object>> adClick(Long campaignId,
                                                    Integer position,
                                                    HttpServletRequest request) {
        return adClick(campaignId, position, null, request);
    }

    /** 广告点击回传（CPC 计费 + 行为埋点），带单 IP 频控与同访客同计划 5 分钟去重，返回 logId 供后续停留上报 */
    @PublicApi
    @PostMapping("/ad-click")
    public R<java.util.Map<String, Object>> adClick(@RequestParam Long campaignId,
                           @RequestParam(required = false) Integer position,
                           @RequestParam(required = false) String visitorKey,
                           HttpServletRequest request) {
        if (campaignId == null || campaignId <= 0) {
            return R.ok(java.util.Map.of());
        }
        String ip = RateLimitUtil.clientIp(request);
        String cleanVisitor = sanitizeVisitorKey(visitorKey, ip);
        Long userId = UserContext.userId();
        // 1) 单 IP 滑动/固定窗口限频（未登录匿名访客使用更严格限流，超限静默放行不扣费）
        int ipLimit = userId != null ? IP_CLICK_LIMIT_PER_MIN : ANON_IP_CLICK_LIMIT_PER_MIN;
        if (!rateLimitUtil.allow("rl:adclick:ip:" + ip, ipLimit, 60)) {
            log.debug("[AdClick] IP 触发频控已忽略 ip={} campaignId={}", ip, campaignId);
            return R.ok(java.util.Map.of());
        }
        // 2) 同访客同计划 5 分钟去重：
        //    - 已登录用户按 userId 去重；
        //    - 匿名访客强制按服务端可信 IP 去重（dedup:adclick:{campaignId}:ip:{ip}），彻底堵住轮换客户端 visitorKey 刷扣主钱包漏洞
        String dedupKey = userId != null
                ? ("dedup:adclick:" + campaignId + ":u:" + userId)
                : ("dedup:adclick:" + campaignId + ":ip:" + ip);
        long now = System.currentTimeMillis();
        // 先检查本机未过期去重项（防止 Redis 刚恢复的 5 分钟窗口内对离线期点击重复计费）
        Long localExp = localDedup.get(dedupKey);
        if (localExp != null) {
            if (localExp > now) {
                Long existingId = bidService.findRecentLogId(campaignId, userId, cleanVisitor);
                return R.ok(existingId != null ? java.util.Map.of("logId", existingId) : java.util.Map.of());
            }
            localDedup.remove(dedupKey, localExp);
        }
        boolean dedupAcquired = false;
        boolean usedLocalDedup = false;
        if (!HotCache.RedisCircuit.isOpen()) {
            try {
                Boolean first = redis.opsForValue().setIfAbsent(dedupKey, "1", DEDUP_WINDOW_MINUTES, TimeUnit.MINUTES);
                HotCache.RedisCircuit.recordSuccess();
                if (Boolean.FALSE.equals(first)) {
                    Long existingId = bidService.findRecentLogId(campaignId, userId, cleanVisitor);
                    return R.ok(existingId != null ? java.util.Map.of("logId", existingId) : java.util.Map.of());
                }
                dedupAcquired = Boolean.TRUE.equals(first);
            } catch (Exception e) {
                HotCache.RedisCircuit.recordFailure(e);
                log.warn("[AdClick] Redis 去重不可用，切换本机去重 key={} err={}", dedupKey, e.getMessage());
            }
        }
        if (!dedupAcquired) {
            if (localDedup.size() >= 4096) {
                localDedup.entrySet().removeIf(e -> e.getValue() <= now);
                if (localDedup.size() >= 4096) {
                    localDedup.entrySet().stream()
                            .sorted(java.util.Map.Entry.comparingByValue())
                            .limit(1024)
                            .map(java.util.Map.Entry::getKey)
                            .toList()
                            .forEach(localDedup::remove);
                }
            }
            long newExp = now + TimeUnit.MINUTES.toMillis(DEDUP_WINDOW_MINUTES);
            boolean[] acquired = {false};
            localDedup.compute(dedupKey, (k, prevExp) -> {
                if (prevExp != null && prevExp > now) {
                    return prevExp;
                }
                acquired[0] = true;
                return newExp;
            });
            if (!acquired[0]) {
                Long existingId = bidService.findRecentLogId(campaignId, userId, cleanVisitor);
                return R.ok(existingId != null ? java.util.Map.of("logId", existingId) : java.util.Map.of());
            }
            usedLocalDedup = true;
        }
        // 在开启扣费事务之前完成跨自然日预算重置检查，避免把全表对账包进单次点击事务
        bidService.ensureTodayBudgetFresh();
        Long logId = bidService.log(campaignId, userId, position, 1, cleanVisitor);
        // 若因日预算耗尽或商家余额不足未能成功计费，释放去重锁，避免商家充值后 5 分钟内无法正常计费
        if (logId == null) {
            if (usedLocalDedup) localDedup.remove(dedupKey);
            if (dedupAcquired && !HotCache.RedisCircuit.isOpen()) {
                try {
                    redis.delete(dedupKey);
                } catch (Exception ignore) { }
            }
        }
        return R.ok(logId != null ? java.util.Map.of("logId", logId) : java.util.Map.of());
    }

    /** 广告点击进店后的页面停留时长上报（离开店铺页或切后台时静默累加，封顶 1800s） */
    @PublicApi
    @PostMapping("/ad-stay")
    public R<Void> adStay(@RequestBody(required = false) java.util.Map<String, Object> body,
                          HttpServletRequest request) {
        if (body == null) return R.ok();
        String ip = RateLimitUtil.clientIp(request);
        if (!rateLimitUtil.allow("rl:adstay:ip:" + ip, 60, 60)) {
            return R.ok();
        }
        Long logId = parseLong(body.get("logId"));
        Integer staySeconds = parseInt(body.get("staySeconds"));
        String visitorKey = body.get("visitorKey") == null ? null : String.valueOf(body.get("visitorKey"));
        if (logId == null || logId <= 0 || staySeconds == null || staySeconds <= 0) {
            return R.ok();
        }
        Long userId = UserContext.userId();
        bidService.recordStay(logId, staySeconds, userId, sanitizeVisitorKey(visitorKey, ip));
        return R.ok();
    }

    private String sanitizeVisitorKey(String raw, String ip) {
        if (raw != null && !raw.isBlank()) {
            String trimmed = raw.trim();
            if (trimmed.length() > 48) trimmed = trimmed.substring(0, 48);
            // 强制加 anon: 前缀避免与已登录 u:{id} 撞键
            return trimmed.startsWith("anon:") ? trimmed : ("anon:" + trimmed);
        }
        return "ip:" + ip;
    }

    private Long parseLong(Object o) {
        if (o == null) return null;
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private Integer parseInt(Object o) {
        if (o == null) return null;
        try {
            return (int) Math.round(Double.parseDouble(String.valueOf(o).trim()));
        } catch (Exception e) {
            return null;
        }
    }
}
