package com.waimai.controller;

import com.waimai.common.annotation.PublicApi;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.dto.WebDTO;
import com.waimai.service.ShopTrafficService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 店铺流量埋点采集接口（公开，已登录自动绑定 userId，未登录按访客标识去重，带单 IP 频控）。
 */
@RestController
@RequestMapping("/api/traffic")
@RequiredArgsConstructor
public class TrafficController {

    private static final int IP_TRACK_LIMIT_PER_MIN = 120;

    private final ShopTrafficService shopTrafficService;
    private final RateLimitUtil rateLimitUtil;

    @PublicApi
    @PostMapping("/track")
    public R<Void> track(@RequestBody WebDTO.TrafficTrackReq req, HttpServletRequest request) {
        String ip = RateLimitUtil.clientIp(request);
        if (!rateLimitUtil.allow("rl:traffic:ip:" + ip, IP_TRACK_LIMIT_PER_MIN, 60)) {
            return R.ok();
        }
        shopTrafficService.track(UserContext.userId(), ip, req);
        return R.ok();
    }
}
