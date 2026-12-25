package com.waimai.interceptor;

import com.waimai.common.context.UserContext;
import com.waimai.common.util.JwtUtil;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.service.PlatformLogService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 全平台用户行为与点击日志拦截器：
 * - 自动采集四端（用户/商户/骑手/管理员/访客）的点击行为与关键写操作；
 * - 路由映射与全部 Controller 100% 精确对齐，过滤轮询/心跳/曝光噪音；
 * - 结合 GlobalExceptionHandler 业务错误标记与 AuthService 登录身份属性，
 *   准确区分业务失败与真实操作人，通过 PlatformLogService 异步落库。
 */
@Component
@RequiredArgsConstructor
public class PlatformLogInterceptor implements HandlerInterceptor {

    private static final String ATTR_START_MS = "_wm_plog_start_ms";
    private static final Pattern MERCHANT_DETAIL_PAT = Pattern.compile("^/api/merchant/(\\d+)$");
    private static final Pattern DISH_DETAIL_PAT = Pattern.compile("^/api/merchant/dish/(\\d+)$");
    private static final Pattern ORDER_ACTION_PAT = Pattern.compile("^/api/(?:order|rider/order)/(\\d+)(?:/([a-zA-Z0-9_-]+))?$");
    private static final Pattern ADMIN_CONFIG_PAT = Pattern.compile("^/api/admin/config/(.+)$");
    private static final Pattern TRAILING_ID_PAT = Pattern.compile("/(\\d+)(?:/[a-zA-Z0-9_-]+)?$");

    private final PlatformLogService platformLogService;

    @Autowired(required = false)
    private JwtUtil jwtUtil;

    @Autowired(required = false)
    private com.waimai.service.TokenBlacklistService tokenBlacklistService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // SSE/Async 二次派发时保留首次进入时间戳，防止流式接口耗时被覆盖为 0ms
        if (request.getAttribute(ATTR_START_MS) == null) {
            request.setAttribute(ATTR_START_MS, System.currentTimeMillis());
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        String method = request.getMethod();
        if ("OPTIONS".equalsIgnoreCase(method)) return;
        String path = request.getRequestURI();
        if (path == null || !path.startsWith("/api/")) return;
        if (isNoisyPolling(method, path)) return;

        // 综合 HTTP 状态码与 GlobalExceptionHandler 挂出的业务异常码，杜绝 BizException 误标 200 成功
        int status = ex != null ? 500 : response.getStatus();
        Object bizErr = request.getAttribute("_wm_plog_biz_error");
        boolean isFailure = ex != null || status >= 400 || (bizErr instanceof Integer c && c >= 400);

        // 若本次请求已由 OperationLogService.record() 写入带完整业务详情的审计日志且未失败，直接跳过避免重复记两条
        if (!isFailure && Boolean.TRUE.equals(request.getAttribute("_wm_oplog_recorded"))) {
            return;
        }

        LogMeta meta = classify(method, path, request, isFailure);
        if (meta == null) return;

        long startMs = request.getAttribute(ATTR_START_MS) instanceof Long l ? l : System.currentTimeMillis();
        long duration = Math.max(0L, System.currentTimeMillis() - startMs);

        String summary = meta.summary;
        if ("LOGIN".equals(meta.action) && isFailure) {
            Object maskedTarget = request.getAttribute("_wm_plog_login_target");
            if (maskedTarget instanceof String mt && !mt.isBlank()) {
                summary = summary + "（账号：" + mt + "）";
            }
        }
        if (bizErr instanceof Integer code && code >= 400) {
            status = code;
            Object bizMsg = request.getAttribute("_wm_plog_biz_msg");
            if (bizMsg instanceof String msg && !msg.isBlank()) {
                summary = summary + "（失败：" + msg + "）";
            }
        }

        // 解析真实操作人：
        // 1) 优先读取 AuthInterceptor / AuthService 在请求期内写入的已验签属性（因 afterCompletion 逆序执行，UserContext 此时已被清空）；
        // 2) 其次兜底读 UserContext；
        // 3) 仅对白名单接口（如 /api/auth/logout）兜底解析 Bearer JWT，并复核黑名单防止已吊销 Token 伪造身份。
        Long userId = request.getAttribute("_wm_plog_user_id") instanceof Long uid ? uid : UserContext.userId();
        String role = request.getAttribute("_wm_plog_user_role") instanceof String r ? r : UserContext.role();
        if (userId == null && jwtUtil != null && isWhitelistJwtFallbackPath(path)) {
            String auth = request.getHeader("Authorization");
            if (auth != null && auth.startsWith("Bearer ")) {
                String token = auth.substring(7);
                String[] parsed = jwtUtil.parseAccess(token);
                if (parsed != null && parsed.length >= 2) {
                    try {
                        Long uid = Long.valueOf(parsed[0]);
                        boolean revoked = tokenBlacklistService != null
                                && (tokenBlacklistService.isBlacklisted(token)
                                || tokenBlacklistService.isRevokedByPasswordChange(uid, jwtUtil.issuedAt(token)));
                        if (!revoked) {
                            userId = uid;
                            role = parsed[1];
                        }
                    } catch (NumberFormatException ignored) { }
                }
            }
        }

        String ip = RateLimitUtil.clientIp(request);

        platformLogService.recordAsync(
                userId,
                role,
                meta.module,
                meta.action,
                summary,
                method.toUpperCase(),
                path,
                meta.targetType,
                meta.targetId,
                status,
                duration,
                ip
        );
    }

    /** 过滤高频轮询、心跳、验证码、静默曝光与日志自身查询接口，防止刷屏 */
    private boolean isNoisyPolling(String method, String path) {
        if (path.startsWith("/api/common/health")
                || path.startsWith("/api/common/config/map")
                || path.startsWith("/api/common/storage/public-config")
                || path.startsWith("/api/auth/captcha")
                || path.startsWith("/api/auth/refresh")
                || path.startsWith("/api/ai-tools/")
                || path.equals("/api/rider/location")
                || path.equals("/api/traffic/track")       // 已在 TrafficController 按非曝光事件精准记录
                || path.equals("/api/user/behavior")       // 前端隐式浏览打点，避免与页面点击重复
                || path.startsWith("/api/admin/platform-logs")
                || path.startsWith("/api/admin/operation-logs")) {
            return true;
        }
        if ("GET".equalsIgnoreCase(method)) {
            if (path.startsWith("/api/im/")
                    || path.startsWith("/api/merchant/im/")
                    || path.startsWith("/api/rider/im/")
                    || path.startsWith("/api/notification")
                    || path.startsWith("/api/pay/trade/")
                    || path.startsWith("/api/pay/order/")
                    || path.startsWith("/api/merchant/wallet")
                    || path.startsWith("/api/rider/wallet")
                    || path.startsWith("/api/announcements")) {
                return true;
            }
        }
        return false;
    }

    private LogMeta classify(String method, String path, HttpServletRequest req, boolean isFailure) {
        boolean isGet = "GET".equalsIgnoreCase(method);

        // 1. 认证模块
        if (path.equals("/api/auth/login")) return new LogMeta("AUTH", "LOGIN", "登录系统", "AUTH", null);
        if (path.equals("/api/auth/register")) return new LogMeta("AUTH", "REGISTER", "注册新账号", "AUTH", null);
        if (path.equals("/api/auth/logout")) return new LogMeta("AUTH", "LOGOUT", "退出登录", "AUTH", null);
        if (path.equals("/api/auth/change-password")) return new LogMeta("AUTH", "CHANGE_PASSWORD", "修改账号密码", "AUTH", null);

        // 2. 浏览与点击事件（精准匹配 GET 点击详情与搜索）
        Matcher md = MERCHANT_DETAIL_PAT.matcher(path);
        if (isGet && md.matches()) {
            String mid = md.group(1);
            return new LogMeta("BROWSE", "VIEW_MERCHANT", "点击查看店铺 #" + mid, "MERCHANT", mid);
        }
        Matcher dd = DISH_DETAIL_PAT.matcher(path);
        if (isGet && dd.matches()) {
            String did = dd.group(1);
            return new LogMeta("BROWSE", "VIEW_DISH", "点击查看菜品 #" + did, "DISH", did);
        }
        if (path.equals("/api/merchant/search-dishes") || path.equals("/api/user/search")
                || (isGet && path.equals("/api/merchant/list") && req.getParameter("keyword") != null && !req.getParameter("keyword").isBlank())) {
            String kw = req.getParameter("keyword");
            if (kw == null || kw.isBlank()) kw = req.getParameter("q");
            String desc = (kw != null && !kw.isBlank()) ? ("搜索关键词「" + kw.trim() + "」") : "发起商家/菜品搜索";
            return new LogMeta("BROWSE", "SEARCH", desc, "SEARCH", kw);
        }
        if (path.equals("/api/common/ad-click")) {
            String cid = req.getParameter("campaignId");
            return new LogMeta("MARKETING", "CLICK_AD", "点击搜索推广广告计划 #" + (cid == null ? "" : cid), "BID_CAMPAIGN", cid);
        }
        if (isGet && path.equals("/api/merchant/hall/winners")) {
            return new LogMeta("MARKETING", "VIEW_STAR_HALL", "浏览同城「本周星选」榜单", "STAR_HALL", req.getParameter("city"));
        }

        // 其余纯查询 GET 正常情况不记流水，但若触发 401/403 越权拦截失败必须留痕
        if (isGet) {
            if (isFailure) {
                String mod = path.startsWith("/api/admin/") ? "ADMIN" : "AUTH";
                return new LogMeta(mod, "ACCESS_DENIED", "访问受保护接口 " + path, "API", extractTrailingId(path));
            }
            return null;
        }

        // 3. 购物车与订单交易（真实路由为 /api/cart/*、/api/order/*、/api/pay/*、/api/review/*）
        if (path.startsWith("/api/cart")) {
            String desc = path.endsWith("/clear") || "DELETE".equalsIgnoreCase(method)
                    ? "移除/清空购物车商品" : "加入或调整购物车商品";
            return new LogMeta("ORDER", "CART_UPDATE", desc, "CART", extractTrailingId(path));
        }
        if (path.equals("/api/order") && "POST".equalsIgnoreCase(method)) {
            return new LogMeta("ORDER", "CREATE_ORDER", "提交外卖订单", "ORDER", null);
        }
        if (path.startsWith("/api/order/")) {
            Matcher om = ORDER_ACTION_PAT.matcher(path);
            String oid = om.matches() ? om.group(1) : extractTrailingId(path);
            String act = om.matches() && om.group(2) != null ? om.group(2) : "";
            return switch (act) {
                case "pay" -> new LogMeta("ORDER", "PAY_PRECREATE", "发起订单支付 #" + oid, "ORDER", oid);
                case "cancel" -> new LogMeta("ORDER", "CANCEL_ORDER", "取消订单 #" + oid, "ORDER", oid);
                case "accept" -> new LogMeta("ORDER", "MERCHANT_ACCEPT", "商户接单 #" + oid, "ORDER", oid);
                case "reject" -> new LogMeta("ORDER", "MERCHANT_REJECT", "商户拒单并退款 #" + oid, "ORDER", oid);
                case "ready" -> new LogMeta("ORDER", "MERCHANT_READY", "商户点击备餐完成 #" + oid, "ORDER", oid);
                case "grab" -> new LogMeta("DELIVERY", "GRAB_ORDER", "骑手抢单接取订单 #" + oid, "ORDER", oid);
                case "pickup" -> new LogMeta("DELIVERY", "PICKUP_ORDER", "骑手确认到店取餐 #" + oid, "ORDER", oid);
                case "deliver" -> new LogMeta("DELIVERY", "DELIVER_ORDER", "骑手确认订单送达 #" + oid, "ORDER", oid);
                default -> new LogMeta("ORDER", "ORDER_OP", "操作订单 #" + oid, "ORDER", oid);
            };
        }
        if (path.startsWith("/api/pay/")) {
            String desc = path.contains("notify") ? "完成扫码收银台支付确认" : "创建订单支付二维码";
            return new LogMeta("ORDER", path.contains("notify") ? "PAY_CONFIRM" : "PAY_PRECREATE",
                    desc, "PAYMENT", req.getParameter("tradeNo"));
        }
        if (path.startsWith("/api/review")) {
            String desc = path.endsWith("/reply") ? "商户回复顾客评价" : "提交订单评价";
            return new LogMeta("ORDER", path.endsWith("/reply") ? "REPLY_REVIEW" : "SUBMIT_REVIEW",
                    desc, "REVIEW", extractTrailingId(path));
        }
        if (path.startsWith("/api/coupon") || path.startsWith("/api/merchant/coupon")) {
            return new LogMeta("MARKETING", "COUPON_ACTION", "领取或操作优惠券", "COUPON", extractTrailingId(path));
        }
        if (path.startsWith("/api/user/favorite")) {
            boolean isDish = path.contains("/dish/");
            String tid = extractTrailingId(path);
            return new LogMeta("BROWSE", "FAVORITE_TOGGLE",
                    isDish ? ("收藏/取消收藏菜品 #" + tid) : ("收藏/取消收藏店铺 #" + tid),
                    isDish ? "DISH" : "MERCHANT", tid);
        }

        // 4. 骑手履约（真实路由为 /api/rider/order/{id}/grab|pickup|deliver）
        if (path.equals("/api/rider/online")) {
            return new LogMeta("DELIVERY", "RIDER_ONLINE", "切换骑手上线/休息状态", "RIDER", null);
        }
        if (path.startsWith("/api/rider/order/")) {
            Matcher om = ORDER_ACTION_PAT.matcher(path);
            String oid = om.matches() ? om.group(1) : extractTrailingId(path);
            String act = om.matches() && om.group(2) != null ? om.group(2) : "";
            return switch (act) {
                case "grab" -> new LogMeta("DELIVERY", "GRAB_ORDER", "骑手抢单接取订单 #" + oid, "ORDER", oid);
                case "pickup" -> new LogMeta("DELIVERY", "PICKUP_ORDER", "骑手确认到店取餐 #" + oid, "ORDER", oid);
                case "deliver" -> new LogMeta("DELIVERY", "DELIVER_ORDER", "骑手确认订单送达 #" + oid, "ORDER", oid);
                default -> new LogMeta("DELIVERY", "RIDER_ORDER_OP", "骑手操作订单 #" + oid, "ORDER", oid);
            };
        }

        // 5. 钱包资金（真实路由为 /api/merchant/wallet/*、/api/rider/wallet/*）
        if (path.contains("/wallet/")) {
            String desc = path.contains("withdraw") ? "发起钱包扫码提现"
                    : path.contains("recharge") ? "发起钱包扫码充值"
                    : path.contains("repay") ? "发起欠款扫码还款"
                    : path.contains("cancel") ? "取消待确认钱包交易单"
                    : path.contains("notify") ? "确认钱包扫码交易回调"
                    : "执行钱包账户操作";
            return new LogMeta("WALLET", "WALLET_OP", desc, "WALLET", extractTrailingId(path));
        }

        // 6. 商户经营与竞价星选
        if (path.startsWith("/api/merchant/hall")) {
            return new LogMeta("MARKETING", "HALL_BID", "商户操作「本周星选」竞价或招牌菜展示", "STAR_HALL", null);
        }
        if (path.startsWith("/api/merchant/bid") || path.startsWith("/api/merchant/campaign")) {
            return new LogMeta("MARKETING", "CPC_BID", "商户创建/调整搜索 CPC 推广计划", "BID_CAMPAIGN", extractTrailingId(path));
        }
        if (path.startsWith("/api/merchant/category")) {
            return new LogMeta("ORDER", "MERCHANT_CATEGORY", "商户新增/调整/删除菜品分类", "CATEGORY", extractTrailingId(path));
        }
        if (path.startsWith("/api/merchant/dish")) {
            return new LogMeta("ORDER", "MERCHANT_DISH", "商户新增/修改/上下架菜品", "DISH", extractTrailingId(path));
        }
        if (path.startsWith("/api/merchant/shop")) {
            return new LogMeta("MARKETING", "MERCHANT_SETTINGS", "商户更新店铺设置或营业状态", "MERCHANT", extractTrailingId(path));
        }

        // 7. AI 客服与三方 IM / 售后工单
        if (path.startsWith("/api/ai/chat")) {
            return new LogMeta("IM_AI", "AI_CHAT", "向 AI 智能客服发起对话咨询", "AI", null);
        }
        if (path.equals("/api/ai/history")) {
            return new LogMeta("IM_AI", "AI_CLEAR_HISTORY", "清空 AI 智能客服对话历史", "AI", null);
        }
        if (path.startsWith("/api/ai/tool/execute")) {
            return new LogMeta("IM_AI", "AI_CONFIRM", "确认执行 AI 业务工具操作", "AI", null);
        }
        if (path.startsWith("/api/im/") || path.startsWith("/api/merchant/im/") || path.startsWith("/api/rider/im/")) {
            if (path.contains("ticket")) {
                return new LogMeta("IM_AI", "IM_TICKET", "发起或审批订单售后工单", "TICKET", extractTrailingId(path));
            }
            if (path.contains("read-all")) {
                return new LogMeta("IM_AI", "IM_READ_ALL", "标记会话消息全部已读", "IM", null);
            }
            return new LogMeta("IM_AI", "IM_SEND", "发送或打开三方订单 IM 会话", "IM", extractTrailingId(path));
        }

        // 8. 公告与通知阅读
        if (path.startsWith("/api/announcements/")) {
            return new LogMeta("BROWSE", "ANNOUNCEMENT_ACK", "阅读/确认平台公告", "ANNOUNCEMENT", extractTrailingId(path));
        }
        if (path.startsWith("/api/notification")) {
            return new LogMeta("BROWSE", "NOTIFICATION_READ", "标记站内通知已读", "NOTIFICATION", null);
        }

        // 9. 管理端写操作
        if (path.startsWith("/api/admin/")) {
            Matcher cfgM = ADMIN_CONFIG_PAT.matcher(path);
            if (cfgM.matches()) {
                return new LogMeta("ADMIN", "UPDATE_CONFIG", "修改系统参数「" + cfgM.group(1) + "」", "CONFIG", cfgM.group(1));
            }
            if (path.contains("/announcements")) {
                return new LogMeta("ADMIN", "ADMIN_ANNOUNCEMENT", "发布/修改/上下架平台公告", "ANNOUNCEMENT", extractTrailingId(path));
            }
            if (path.contains("/ai-models")) {
                return new LogMeta("ADMIN", "ADMIN_AI_MODEL", "配置或测试 AI 模型池节点", "AI_MODEL", extractTrailingId(path));
            }
            if (path.contains("/recommend/recompute")) {
                return new LogMeta("ADMIN", "RECOMPUTE_RECOMMEND", "手动触发推荐引擎 CF 批处理重算", "RECOMMEND", null);
            }
            if (path.contains("/storage/sync-local")) {
                return new LogMeta("ADMIN", "SYNC_OSS", "手动触发本地素材同步至线上 OSS", "STORAGE", null);
            }
            if (path.contains("/audit") || path.contains("/refund") || path.contains("/status") || path.contains("/reviews")) {
                // 正常情况下由 OperationLogService.record() 写入 _wm_oplog_recorded 去重；
                // 若未走 OperationLogService 或校验失败抛异常，此处按实际结果补记审计。
                if (isFailure) {
                    return new LogMeta("ADMIN", "ADMIN_ACTION_FAIL", "执行管理端高危操作 " + path, "ADMIN", extractTrailingId(path));
                }
                return new LogMeta("ADMIN", "ADMIN_ACTION", "执行管理端操作：" + method.toUpperCase() + " " + path, "ADMIN", extractTrailingId(path));
            }
            return new LogMeta("ADMIN", "ADMIN_ACTION", "执行管理端操作：" + method.toUpperCase() + " " + path, "ADMIN", extractTrailingId(path));
        }

        // 10. 其他写操作兜底（如收货地址/用户资料/推荐反馈/文件上传）
        if (path.startsWith("/api/recommend/")) {
            return new LogMeta("BROWSE", "RECOMMEND_FEEDBACK", "提交推荐偏好或负反馈", "RECOMMEND", null);
        }
        if (path.equals("/api/common/upload")) {
            return new LogMeta("BROWSE", "FILE_UPLOAD", "上传图片/素材文件", "FILE", null);
        }
        if (path.startsWith("/api/user/")) {
            return new LogMeta("BROWSE", "USER_PROFILE", "更新个人资料或收货地址", "USER", extractTrailingId(path));
        }
        return new LogMeta("BROWSE", "API_" + method.toUpperCase(), "执行接口操作 " + path, "API", extractTrailingId(path));
    }

    /** 仅对 AuthInterceptor 显式放行的登录态相关白名单接口启用 JWT 兜底解析 */
    private boolean isWhitelistJwtFallbackPath(String path) {
        return "/api/auth/logout".equals(path);
    }

    private String extractTrailingId(String path) {
        Matcher m = TRAILING_ID_PAT.matcher(path);
        return m.find() ? m.group(1) : null;
    }

    private record LogMeta(String module, String action, String summary, String targetType, String targetId) {}
}
