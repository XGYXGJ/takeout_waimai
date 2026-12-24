package com.waimai.interceptor;

import com.waimai.common.context.UserContext;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.service.PlatformLogService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 全平台用户行为与点击日志拦截器：
 * - 自动采集四端（用户/商户/骑手/管理员/访客）的点击行为与关键写操作；
 * - 智能忽略高频轮询/心跳/静态配置接口，保持日志干净可读；
 * - 通过 PlatformLogService 异步落库，零性能侵入。
 */
@Component
@RequiredArgsConstructor
public class PlatformLogInterceptor implements HandlerInterceptor {

    private static final String ATTR_START_MS = "_wm_plog_start_ms";
    private static final Pattern MERCHANT_DETAIL_PAT = Pattern.compile("^/api/merchant/(\\d+)$");
    private static final Pattern DISH_DETAIL_PAT = Pattern.compile("^/api/dish/(\\d+)$");
    private static final Pattern ORDER_ID_PAT = Pattern.compile("^/api/(?:orders|merchant/orders|rider/orders|admin/orders)/(\\d+)(?:/([a-zA-Z0-9_-]+))?$");
    private static final Pattern ADMIN_CONFIG_PAT = Pattern.compile("^/api/admin/config/(.+)$");
    private static final Pattern TRAILING_ID_PAT = Pattern.compile("/(\\d+)(?:/[a-zA-Z0-9_-]+)?$");

    private final PlatformLogService platformLogService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        request.setAttribute(ATTR_START_MS, System.currentTimeMillis());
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

        LogMeta meta = classify(method, path, request);
        if (meta == null) return;

        long startMs = request.getAttribute(ATTR_START_MS) instanceof Long l ? l : System.currentTimeMillis();
        long duration = Math.max(0L, System.currentTimeMillis() - startMs);
        int status = ex != null ? 500 : response.getStatus();
        String ip = RateLimitUtil.clientIp(request);

        platformLogService.recordAsync(
                UserContext.userId(),
                UserContext.role(),
                meta.module,
                meta.action,
                meta.summary,
                method.toUpperCase(),
                path,
                meta.targetType,
                meta.targetId,
                status,
                duration,
                ip
        );
    }

    /** 过滤高频轮询、心跳、验证码与日志自身查询接口，防止刷屏 */
    private boolean isNoisyPolling(String method, String path) {
        if (path.startsWith("/api/common/health")
                || path.startsWith("/api/common/config/map")
                || path.startsWith("/api/common/storage/public-config")
                || path.startsWith("/api/auth/captcha")
                || path.startsWith("/api/auth/refresh")
                || path.startsWith("/api/ai-tools/")
                || path.equals("/api/rider/location")
                || path.startsWith("/api/admin/platform-logs")
                || path.startsWith("/api/admin/operation-logs")) {
            return true;
        }
        if ("GET".equalsIgnoreCase(method)) {
            if (path.startsWith("/api/im/")
                    || path.startsWith("/api/notifications")
                    || path.startsWith("/api/pay/trade/")
                    || path.startsWith("/api/wallet/trade/")
                    || path.startsWith("/api/announcements")) {
                return true;
            }
        }
        return false;
    }

    private LogMeta classify(String method, String path, HttpServletRequest req) {
        boolean isGet = "GET".equalsIgnoreCase(method);

        // 1. 认证模块
        if (path.equals("/api/auth/login")) return new LogMeta("AUTH", "LOGIN", "登录系统", "AUTH", null);
        if (path.equals("/api/auth/register")) return new LogMeta("AUTH", "REGISTER", "注册新账号", "AUTH", null);
        if (path.equals("/api/auth/logout")) return new LogMeta("AUTH", "LOGOUT", "退出登录", "AUTH", null);
        if (path.equals("/api/auth/password")) return new LogMeta("AUTH", "CHANGE_PASSWORD", "修改账号密码", "AUTH", null);

        // 2. 浏览与点击事件（含精选 GET 点击详情与搜索）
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
        if (path.equals("/api/merchant/search") || path.equals("/api/user/search")) {
            String kw = req.getParameter("keyword");
            if (kw == null || kw.isBlank()) kw = req.getParameter("q");
            String desc = (kw != null && !kw.isBlank()) ? ("搜索关键词「" + kw.trim() + "」") : "发起商家/菜品搜索";
            return new LogMeta("BROWSE", "SEARCH", desc, "SEARCH", kw);
        }
        if (path.equals("/api/common/ad-click")) {
            String cid = req.getParameter("campaignId");
            return new LogMeta("MARKETING", "CLICK_AD", "点击搜索推广广告计划 #" + (cid == null ? "" : cid), "BID_CAMPAIGN", cid);
        }
        if (path.equals("/api/traffic/event")) {
            // 仅记录点击进入/加购类显式埋点，过滤批量曝光
            String ev = req.getParameter("eventType");
            if ("IMPRESSION".equalsIgnoreCase(ev)) return null;
            return new LogMeta("BROWSE", "TRAFFIC_CLICK", "触发店铺渠道点击埋点", "MERCHANT", req.getParameter("merchantId"));
        }
        if (isGet && path.equals("/api/hall/winners")) {
            return new LogMeta("MARKETING", "VIEW_STAR_HALL", "浏览同城「本周星选」榜单", "STAR_HALL", req.getParameter("city"));
        }

        // 其余纯查询 GET 不记流水，避免管理端刷新表格刷屏
        if (isGet) return null;

        // 3. 购物车与订单交易
        if (path.startsWith("/api/cart")) {
            String desc = "DELETE".equalsIgnoreCase(method) ? "移除/清空购物车商品" : "加入或调整购物车商品";
            return new LogMeta("ORDER", "CART_UPDATE", desc, "CART", extractTrailingId(path));
        }
        if (path.equals("/api/orders") && "POST".equalsIgnoreCase(method)) {
            return new LogMeta("ORDER", "CREATE_ORDER", "提交外卖订单", "ORDER", null);
        }
        if (path.startsWith("/api/pay/precreate")) {
            return new LogMeta("ORDER", "PAY_PRECREATE", "创建订单支付二维码", "PAYMENT", req.getParameter("orderId"));
        }
        if (path.startsWith("/api/pay/mock-notify")) {
            return new LogMeta("ORDER", "PAY_CONFIRM", "完成扫码收银台支付确认", "PAYMENT", req.getParameter("tradeNo"));
        }
        if (path.startsWith("/api/reviews")) {
            return new LogMeta("ORDER", "SUBMIT_REVIEW", "提交订单评价", "REVIEW", extractTrailingId(path));
        }
        if (path.startsWith("/api/coupons") || path.startsWith("/api/user/coupons")) {
            return new LogMeta("MARKETING", "COUPON_ACTION", "领取或操作优惠券", "COUPON", extractTrailingId(path));
        }
        if (path.startsWith("/api/favorite") || path.startsWith("/api/dish-favorite")) {
            return new LogMeta("BROWSE", "FAVORITE_TOGGLE", "收藏或取消收藏店铺/菜品", "FAVORITE", extractTrailingId(path));
        }

        // 4. 骑手履约
        if (path.equals("/api/rider/online")) {
            return new LogMeta("DELIVERY", "RIDER_ONLINE", "切换骑手上线/休息状态", "RIDER", null);
        }
        if (path.startsWith("/api/rider/orders/")) {
            Matcher om = ORDER_ID_PAT.matcher(path);
            String oid = om.matches() ? om.group(1) : extractTrailingId(path);
            String act = om.matches() && om.group(2) != null ? om.group(2) : "";
            return switch (act) {
                case "grab" -> new LogMeta("DELIVERY", "GRAB_ORDER", "骑手抢单接取订单 #" + oid, "ORDER", oid);
                case "pickup" -> new LogMeta("DELIVERY", "PICKUP_ORDER", "骑手确认到店取餐 #" + oid, "ORDER", oid);
                case "deliver" -> new LogMeta("DELIVERY", "DELIVER_ORDER", "骑手确认订单送达 #" + oid, "ORDER", oid);
                default -> new LogMeta("DELIVERY", "RIDER_ORDER_OP", "骑手操作订单 #" + oid, "ORDER", oid);
            };
        }

        // 5. 商户接单与经营
        if (path.startsWith("/api/merchant/orders/")) {
            Matcher om = ORDER_ID_PAT.matcher(path);
            String oid = om.matches() ? om.group(1) : extractTrailingId(path);
            String act = om.matches() && om.group(2) != null ? om.group(2) : "";
            return switch (act) {
                case "accept" -> new LogMeta("ORDER", "MERCHANT_ACCEPT", "商户接单 #" + oid, "ORDER", oid);
                case "reject" -> new LogMeta("ORDER", "MERCHANT_REJECT", "商户拒单并退款 #" + oid, "ORDER", oid);
                case "ready" -> new LogMeta("ORDER", "MERCHANT_READY", "商户点击备餐完成 #" + oid, "ORDER", oid);
                default -> new LogMeta("ORDER", "MERCHANT_ORDER_OP", "商户操作订单 #" + oid, "ORDER", oid);
            };
        }
        if (path.startsWith("/api/merchant/hall")) {
            return new LogMeta("MARKETING", "HALL_BID", "商户操作「本周星选」竞价或招牌菜展示", "STAR_HALL", null);
        }
        if (path.startsWith("/api/merchant/bid")) {
            return new LogMeta("MARKETING", "CPC_BID", "商户创建/调整搜索 CPC 推广计划", "BID_CAMPAIGN", extractTrailingId(path));
        }
        if (path.startsWith("/api/merchant/dishes")) {
            return new LogMeta("ORDER", "MERCHANT_DISH", "商户新增/修改/上下架菜品", "DISH", extractTrailingId(path));
        }
        if (path.startsWith("/api/merchant/shop") || path.startsWith("/api/merchant/coupons")) {
            return new LogMeta("MARKETING", "MERCHANT_SETTINGS", "商户更新店铺设置或优惠券", "MERCHANT", extractTrailingId(path));
        }

        // 6. 钱包资金
        if (path.startsWith("/api/wallet/")) {
            String desc = path.contains("withdraw") ? "发起钱包扫码提现"
                    : path.contains("recharge") ? "发起钱包扫码充值"
                    : path.contains("repay") ? "发起欠款扫码还款"
                    : path.contains("cancel") ? "取消待确认钱包交易单"
                    : path.contains("notify") ? "确认钱包扫码交易回调"
                    : "执行钱包账户操作";
            return new LogMeta("WALLET", "WALLET_OP", desc, "WALLET", extractTrailingId(path));
        }

        // 7. AI 客服与三方 IM / 售后工单
        if (path.startsWith("/api/ai/chat")) {
            return new LogMeta("IM_AI", "AI_CHAT", "向 AI 智能客服发起对话咨询", "AI", null);
        }
        if (path.startsWith("/api/ai/confirm")) {
            return new LogMeta("IM_AI", "AI_CONFIRM", "确认执行 AI 业务工具操作", "AI", null);
        }
        if (path.startsWith("/api/im/")) {
            if (path.contains("ticket")) {
                return new LogMeta("IM_AI", "IM_TICKET", "发起或审批订单售后工单", "TICKET", extractTrailingId(path));
            }
            return new LogMeta("IM_AI", "IM_SEND", "发送三方订单 IM 消息", "IM", extractTrailingId(path));
        }

        // 8. 公告阅读
        if (path.startsWith("/api/announcements/")) {
            return new LogMeta("BROWSE", "ANNOUNCEMENT_ACK", "阅读/确认平台公告", "ANNOUNCEMENT", extractTrailingId(path));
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
                // 这些核心审计动作已在 OperationLogService.record 中带完整业务详情桥接，避免重复写两条
                return null;
            }
            return new LogMeta("ADMIN", "ADMIN_ACTION", "执行管理端操作：" + method.toUpperCase() + " " + path, "ADMIN", extractTrailingId(path));
        }

        // 10. 其他非 GET 写操作兜底（如收货地址/用户资料/订单取消）
        if (path.startsWith("/api/orders/")) {
            String oid = extractTrailingId(path);
            return new LogMeta("ORDER", "ORDER_OP", "操作订单 #" + (oid == null ? "" : oid), "ORDER", oid);
        }
        if (path.startsWith("/api/user/") || path.startsWith("/api/address")) {
            return new LogMeta("BROWSE", "USER_PROFILE", "更新个人资料或收货地址", "USER", extractTrailingId(path));
        }
        return new LogMeta("BROWSE", "API_" + method.toUpperCase(), "执行接口操作 " + path, "API", extractTrailingId(path));
    }

    private String extractTrailingId(String path) {
        Matcher m = TRAILING_ID_PAT.matcher(path);
        return m.find() ? m.group(1) : null;
    }

    private record LogMeta(String module, String action, String summary, String targetType, String targetId) {}
}
