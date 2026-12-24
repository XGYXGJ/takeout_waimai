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

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.service.PlatformLogService platformLogService;

    @PublicApi
    @PostMapping("/track")
    public R<Void> track(@RequestBody WebDTO.TrafficTrackReq req, HttpServletRequest request) {
        String ip = RateLimitUtil.clientIp(request);
        if (!rateLimitUtil.allow("rl:traffic:ip:" + ip, IP_TRACK_LIMIT_PER_MIN, 60)) {
            return R.ok();
        }
        Long uid = UserContext.userId();
        shopTrafficService.track(uid, ip, req);
        // 仅记录真实点击进店与加购事件到平台日志，过滤高频列表曝光（IMPRESSION）噪音
        if (platformLogService != null && req != null && req.getEventType() != null) {
            String ev = req.getEventType().trim().toUpperCase();
            if ("ENTER".equals(ev) || "CART_ADD".equals(ev)) {
                String src = req.getSource() == null ? "DIRECT" : req.getSource().trim().toUpperCase();
                String srcText = switch (src) {
                    case "STAR_HALL" -> "本周星选";
                    case "HOME_HALL" -> "首页大厅";
                    case "SEARCH" -> "关键词搜索";
                    case "SEARCH_AD" -> "搜索竞价广告";
                    case "RECOMMEND" -> "AI 推荐";
                    case "AI_CHAT" -> "AI 客服卡片";
                    default -> "直接访问";
                };
                String mid = req.getMerchantId() == null ? "" : String.valueOf(req.getMerchantId());
                String summary = "ENTER".equals(ev)
                        ? ("经「" + srcText + "」点击进入店铺 #" + mid)
                        : ("在店铺 #" + mid + " 加购菜品" + (req.getDishId() != null ? " #" + req.getDishId() : ""));
                String action = "ENTER".equals(ev)
                        ? ("STAR_HALL".equals(src) ? "CLICK_STAR_HALL" : "SEARCH_AD".equals(src) ? "CLICK_AD" : "ENTER_SHOP")
                        : "ADD_CART";
                platformLogService.recordAsync(
                        uid,
                        UserContext.role(),
                        "ENTER".equals(ev) ? "BROWSE" : "ORDER",
                        action,
                        summary,
                        "POST",
                        "/api/traffic/track",
                        "MERCHANT",
                        mid.isEmpty() ? null : mid,
                        200,
                        0L,
                        ip
                );
            }
        }
        return R.ok();
    }
}
