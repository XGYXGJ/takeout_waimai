package com.waimai.controller;

import com.waimai.common.annotation.PublicApi;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.service.BidService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.TimeUnit;

@Slf4j
@RestController
@RequestMapping("/api/common")
@RequiredArgsConstructor
public class BidController {

    private static final int IP_CLICK_LIMIT_PER_MIN = 30;
    private static final long DEDUP_WINDOW_MINUTES = 5L;

    private final BidService bidService;
    private final RateLimitUtil rateLimitUtil;
    private final StringRedisTemplate redis;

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
        // 1) 单 IP 滑动/固定窗口限频（超限静默放行，不扣费不记日志）
        if (!rateLimitUtil.allow("rl:adclick:ip:" + ip, IP_CLICK_LIMIT_PER_MIN, 60)) {
            log.debug("[AdClick] IP 触发频控已忽略 ip={} campaignId={}", ip, campaignId);
            return R.ok(java.util.Map.of());
        }
        // 2) 同访客同计划 5 分钟去重（去重命中时不重复扣费，仍返回上次 logId 便于继续累加停留时长）
        Long userId = UserContext.userId();
        String visitor = userId != null ? ("u:" + userId) : cleanVisitor;
        String dedupKey = "dedup:adclick:" + campaignId + ":" + visitor;
        try {
            Boolean first = redis.opsForValue().setIfAbsent(dedupKey, "1", DEDUP_WINDOW_MINUTES, TimeUnit.MINUTES);
            if (Boolean.FALSE.equals(first)) {
                Long existingId = bidService.findRecentLogId(campaignId, userId, cleanVisitor);
                return R.ok(existingId != null ? java.util.Map.of("logId", existingId) : java.util.Map.of());
            }
        } catch (Exception e) {
            log.warn("[AdClick] Redis 去重不可用，降级仅依赖 IP 限流 key={} err={}", dedupKey, e.getMessage());
        }
        Long logId = bidService.log(campaignId, userId, position, 1, cleanVisitor);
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
