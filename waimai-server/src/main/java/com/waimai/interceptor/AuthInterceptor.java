package com.waimai.interceptor;

import com.waimai.common.annotation.PublicApi;
import com.waimai.common.annotation.RequireRole;
import com.waimai.common.context.UserContext;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.JwtUtil;
import com.waimai.service.TokenBlacklistService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import java.util.Arrays;

@Component
public class AuthInterceptor implements AsyncHandlerInterceptor {

    private final JwtUtil jwtUtil;
    private final TokenBlacklistService tokenBlacklistService;

    public AuthInterceptor(JwtUtil jwtUtil, TokenBlacklistService tokenBlacklistService) {
        this.jwtUtil = jwtUtil;
        this.tokenBlacklistService = tokenBlacklistService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 入口无条件清空，防止复用异步挂起归还的 Tomcat 线程时读到上一请求的残留 UserContext
        UserContext.clear();
        if (!(handler instanceof HandlerMethod method)) return true;

        String token = request.getHeader("Authorization");
        if (token != null && token.startsWith("Bearer ")) token = token.substring(7);

        // 公开接口（@PublicApi）：匿名可访问；若带了有效 access token 则注入登录态，
        // 若 token 已过期/已失效则降级为匿名访问，避免首页/商家浏览因缓存过期 token 报错 401
        PublicApi publicApi = method.getMethodAnnotation(PublicApi.class);
        if (publicApi == null) publicApi = method.getBeanType().getAnnotation(PublicApi.class);
        if (publicApi != null) {
            if (token != null && !token.isBlank()) {
                String[] parsed = jwtUtil.parseAccess(token);
                if (parsed != null) {
                    Long uid = Long.valueOf(parsed[0]);
                    if (!tokenBlacklistService.isBlacklisted(token)
                            && !tokenBlacklistService.isRevokedByPasswordChange(uid, jwtUtil.issuedAt(token))) {
                        UserContext.set(uid, parsed[1]);
                        request.setAttribute("_wm_plog_user_id", uid);
                        request.setAttribute("_wm_plog_user_role", parsed[1]);
                    }
                }
            }
            return true;
        }

        if (token == null || token.isBlank()) {
            throw new BizException(ResultCode.UNAUTHORIZED, "请先登录");
        }
        String[] parsed = jwtUtil.parseAccess(token);
        if (parsed == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "登录已过期，请重新登录");
        }
        Long uid = Long.valueOf(parsed[0]);
        if (tokenBlacklistService.isBlacklisted(token)
                || tokenBlacklistService.isRevokedByPasswordChange(uid, jwtUtil.issuedAt(token))) {
            throw new BizException(ResultCode.UNAUTHORIZED, "登录凭证已失效，请重新登录");
        }
        UserContext.set(uid, parsed[1]);
        request.setAttribute("_wm_plog_user_id", uid);
        request.setAttribute("_wm_plog_user_role", parsed[1]);

        // 角色校验：方法级注解优先，其次类级
        RequireRole anno = method.getMethodAnnotation(RequireRole.class);
        if (anno == null) anno = method.getBeanType().getAnnotation(RequireRole.class);
        if (anno != null) {
            String role = UserContext.role();
            if (role == null || !Arrays.asList(anno.value()).contains(role)) {
                throw new BizException(ResultCode.FORBIDDEN, "无权限访问");
            }
        }
        return true;
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        // SSE/Async 挂起归还 Tomcat 线程时不会走 afterCompletion，必须在此立即清理 ThreadLocal
        UserContext.clear();
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
    }
}
