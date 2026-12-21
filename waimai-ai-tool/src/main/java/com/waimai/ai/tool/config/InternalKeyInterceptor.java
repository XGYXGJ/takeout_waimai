package com.waimai.ai.tool.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 内部接口共享密钥校验：/api/ai-tools/** 仅允许携带正确 X-Internal-Key 的内部服务（AI 服务）调用，
 * 防止外部直接冒用 userId 执行工具。
 * <p>密钥通过 {@code waimai.ai-tool.internal-key} 配置；留空表示不校验（仅用于本地开发/单元测试），
 * 启动时会输出警告。
 */
@Slf4j
@Component
public class InternalKeyInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Internal-Key";

    private final byte[] expected;

    public InternalKeyInterceptor(@Value("${waimai.ai-tool.internal-key:}") String key) {
        this.expected = key == null || key.isBlank() ? null : key.getBytes(StandardCharsets.UTF_8);
        if (expected == null) {
            log.warn("⚠️  waimai.ai-tool.internal-key 未配置，/api/ai-tools/** 将采取 fail-closed 拒绝所有 HTTP 调用（进程内调用不受影响）");
        }
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        // Fail-Closed：未配置内部密钥时直接拒绝外部 HTTP 调用，防止空密钥放行越权
        if (expected == null) {
            log.warn("🚫 拒绝访问 AI 工具接口（未配置 waimai.ai-tool.internal-key）: uri={}, remote={}",
                    request.getRequestURI(), request.getRemoteAddr());
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8");
            response.getWriter().write(
                    "{\"success\":false,\"errorCode\":\"UNAUTHORIZED\",\"message\":\"内部工具接口未开放\"}");
            return false;
        }
        String provided = request.getHeader(HEADER);
        // 恒定时间比较，避免时序侧信道
        if (provided != null
                && MessageDigest.isEqual(expected, provided.getBytes(StandardCharsets.UTF_8))) {
            return true;
        }
        log.warn("🚫 AI 工具接口内部密钥校验失败: uri={}, remote={}",
            request.getRequestURI(), request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8");
        response.getWriter().write(
            "{\"success\":false,\"errorCode\":\"UNAUTHORIZED\",\"message\":\"缺少或错误的 " + HEADER + "\"}");
        return false;
    }
}
