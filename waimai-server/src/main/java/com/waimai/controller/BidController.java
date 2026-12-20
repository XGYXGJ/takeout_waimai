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

    /** 广告点击回传（CPC 计费 + 行为埋点），带单 IP 频控与同访客同计划 5 分钟去重 */
    @PublicApi
    @PostMapping("/ad-click")
    public R<Void> adClick(@RequestParam Long campaignId,
                           @RequestParam(required = false) Integer position,
                           HttpServletRequest request) {
        if (campaignId == null || campaignId <= 0) {
            return R.ok();
        }
        String ip = RateLimitUtil.clientIp(request);
        // 1) 单 IP 滑动/固定窗口限频（超限静默放行，不扣费不记日志）
        if (!rateLimitUtil.allow("rl:adclick:ip:" + ip, IP_CLICK_LIMIT_PER_MIN, 60)) {
            log.debug("[AdClick] IP 触发频控已忽略 ip={} campaignId={}", ip, campaignId);
            return R.ok();
        }
        // 2) 同访客同计划 5 分钟去重
        Long userId = UserContext.userId();
        String visitor = userId != null ? ("u:" + userId) : ("ip:" + ip);
        String dedupKey = "dedup:adclick:" + campaignId + ":" + visitor;
        try {
            Boolean first = redis.opsForValue().setIfAbsent(dedupKey, "1", DEDUP_WINDOW_MINUTES, TimeUnit.MINUTES);
            if (Boolean.FALSE.equals(first)) {
                return R.ok();
            }
        } catch (Exception e) {
            log.warn("[AdClick] Redis 去重不可用，降级仅依赖 IP 限流 key={} err={}", dedupKey, e.getMessage());
        }
        bidService.log(campaignId, userId, position, 1);
        return R.ok();
    }
}
