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
        java.util.List<com.waimai.entity.ShopTrafficEvent> saved = shopTrafficService.track(uid, ip, req);
        // 仅对通过商家存在性校验的有效进店/加购事件（兼容单条与批量）写入平台日志，杜绝非法 merchantId 灌水与曝光刷屏
        if (platformLogService != null && saved != null && !saved.isEmpty()) {
            String role = UserContext.role();
            for (com.waimai.entity.ShopTrafficEvent evObj : saved) {
                String ev = evObj.getEventType();
                if (!"ENTER".equals(ev) && !"CART_ADD".equals(ev)) continue;
                String src = evObj.getSource() == null ? "DIRECT" : evObj.getSource();
                String srcText = switch (src) {
                    case "STAR_HALL" -> "本周星选";
                    case "HOME_HALL" -> "首页大厅";
                    case "SEARCH" -> "关键词搜索";
                    case "SEARCH_AD" -> "搜索竞价广告";
                    case "RECOMMEND" -> "AI 推荐";
                    case "AI_CHAT" -> "AI 客服卡片";
                    default -> "直接访问";
                };
                String mid = evObj.getMerchantId() == null ? "" : String.valueOf(evObj.getMerchantId());
                boolean isEnter = "ENTER".equals(ev);
                boolean hasDish = !isEnter && evObj.getDishId() != null;
                String targetType = hasDish ? "DISH" : "MERCHANT";
                String targetId = hasDish ? String.valueOf(evObj.getDishId()) : (mid.isEmpty() ? null : mid);
                String summary = isEnter
                        ? ("经「" + srcText + "」点击进入店铺 #" + mid)
                        : (hasDish ? ("加购菜品 #" + evObj.getDishId()) : ("在店铺 #" + mid + " 加购菜品"));
                String action = isEnter
                        ? ("STAR_HALL".equals(src) ? "CLICK_STAR_HALL" : "SEARCH_AD".equals(src) ? "CLICK_AD" : "ENTER_SHOP")
                        : "ADD_CART";
                platformLogService.recordAsync(
                        uid,
                        role,
                        isEnter ? "BROWSE" : "ORDER",
                        action,
                        summary,
                        "POST",
                        "/api/traffic/track",
                        targetType,
                        targetId,
                        200,
                        0L,
                        ip
                );
            }
        }
        return R.ok();
    }
}
