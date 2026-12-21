package com.waimai.controller;

import com.waimai.common.annotation.PublicApi;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.service.AiService;
import com.waimai.service.RecommendService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@RestController
@RequestMapping("/api/recommend")
@RequiredArgsConstructor
public class RecommendController {

    private final AiService aiService;
    private final RecommendService recommendService;

    /** 首页「AI 每日推荐」：6 个菜品 + AI 推荐理由 */
    @PublicApi
    @GetMapping("/daily")
    public R<Map<String, Object>> daily(@RequestParam(required = false) Double lng,
                                        @RequestParam(required = false) Double lat) {
        return R.ok(aiService.dailyRecommend(UserContext.userId(), lng, lat));
    }

    /** 冷启动：口味问卷画像初始化（注册后或首次进首页时调用） */
    @PostMapping("/preference")
    public R<Void> initPreference(@RequestBody(required = false) Map<String, Object> body) {
        Long userId = UserContext.userId();
        if (userId == null) return R.fail(401, "请先登录");
        if (body == null || !(body.get("tags") instanceof List<?> rawTags)) {
            return R.fail(400, "请选择至少一个口味偏好标签");
        }
        List<String> tags = rawTags.stream()
                .filter(Objects::nonNull)
                .map(Object::toString)
                .map(String::trim)
                .filter(s -> !s.isEmpty() && s.length() <= 32)
                .distinct()
                .limit(20)
                .toList();
        if (tags.isEmpty()) {
            return R.fail(400, "请选择至少一个有效的口味标签");
        }
        aiService.initUserProfile(userId, tags);
        return R.ok(null);
    }

    /** 点击/下单反馈（前端埋点调用） */
    @PostMapping("/feedback")
    public R<Void> feedback(@RequestBody(required = false) Map<String, Object> body) {
        Long userId = UserContext.userId();
        if (userId == null) return R.fail(401, "请先登录");
        if (body == null || body.get("logId") == null) {
            return R.fail(400, "缺少推荐日志 ID（logId）");
        }
        Long logId;
        Object rawLogId = body.get("logId");
        if (rawLogId instanceof Number n) {
            logId = n.longValue();
        } else {
            try {
                logId = Long.parseLong(String.valueOf(rawLogId).trim());
            } catch (NumberFormatException e) {
                return R.fail(400, "logId 格式不正确");
            }
        }
        if (logId <= 0) {
            return R.fail(400, "logId 必须大于 0");
        }
        String action = body.get("action") == null ? "click" : String.valueOf(body.get("action")).trim().toLowerCase();
        if (!"click".equals(action) && !"order".equals(action)) {
            return R.fail(400, "不支持的反馈类型：" + action);
        }
        recommendService.feedback(userId, logId, action);
        return R.ok(null);
    }

    /** 推荐系统运行状态（管理端监控） */
    @com.waimai.common.annotation.RequireRole("ADMIN")
    @GetMapping("/stats")
    public R<Map<String, Object>> stats() {
        return R.ok(aiService.recommendStats());
    }
}
