package com.waimai.ai.tool.service;

import com.waimai.ai.tool.core.ToolDefinition;
import com.waimai.ai.tool.core.ToolRegistry;
import com.waimai.ai.tool.dto.ToolRequest;
import com.waimai.ai.tool.dto.ToolResponse;
import com.waimai.ai.tool.entity.ToolCallLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * 工具执行引擎
 * 负责权限校验、参数验证、工具执行、日志记录
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ToolExecutor {

    private final ToolRegistry toolRegistry;
    private final ToolCallLogService callLogService;

    /**
     * 执行工具调用
     */
    public ToolResponse execute(ToolRequest request) {
        long startTime = System.currentTimeMillis();
        ToolCallLog callLog = new ToolCallLog();
        callLog.setToolName(request.getToolName());
        callLog.setUserId(request.getUserId());
        callLog.setSessionId(request.getSessionId());
        callLog.setArgs(request.getArgs() != null ? request.getArgs().toString() : null);
        callLog.setCreatedAt(LocalDateTime.now());

        try {
            // 1. 获取工具定义
            ToolDefinition tool = toolRegistry.getTool(request.getToolName());
            if (tool == null) {
                String msg = "工具不存在: " + request.getToolName();
                log.warn("❌ {}", msg);
                callLog.setSuccess(false);
                callLog.setErrorMessage(truncateError(msg));
                callLog.setDuration(System.currentTimeMillis() - startTime);
                return ToolResponse.error(msg, "TOOL_NOT_FOUND");
            }

            // 2. 权限校验
            validatePermission(tool, request.getUserId(), request.getUserRole());

            // 3. 参数校验（必填/类型），失败时返回 INVALID_PARAMS，便于 LLM 补全参数后重试
            List<String> paramErrors = tool.validateArgs(request.getArgs());
            if (!paramErrors.isEmpty()) {
                String msg = "参数校验失败: " + String.join("; ", paramErrors);
                log.warn("❌ {}: tool={}", msg, request.getToolName());
                callLog.setSuccess(false);
                callLog.setErrorMessage(truncateError(msg));
                callLog.setDuration(System.currentTimeMillis() - startTime);
                return ToolResponse.error(msg, "INVALID_PARAMS");
            }

            // 4. 二次确认（高风险写操作；若当前请求只是为了拉取交互表单如缺 reason/address，则放行返回表单卡片）
            if (tool.isRequiresConfirmation() && !Boolean.TRUE.equals(request.getConfirmed())
                    && !isFormPromptOnly(tool.getName(), request)) {
                log.info("ℹ️  工具需要二次确认: {}", request.getToolName());
                callLog.setSuccess(false);
                callLog.setErrorMessage("REQUIRES_CONFIRMATION: 此操作需要用户确认");
                callLog.setDuration(System.currentTimeMillis() - startTime);
                return ToolResponse.builder()
                    .success(false)
                    .message("此操作需要用户确认")
                    .errorCode("REQUIRES_CONFIRMATION")
                    .build();
            }

            // 5. 执行工具
            log.info("🚀 执行工具: {} (userId: {})", request.getToolName(), request.getUserId());
            ToolResponse response = tool.execute(request);

            // 6. 记录日志
            callLog.setSuccess(response.isSuccess());
            callLog.setResult(response.getData() != null ? response.getData().toString() : null);
            if (!response.isSuccess() && response.getMessage() != null) {
                callLog.setErrorMessage(truncateError(response.getMessage()));
            }
            callLog.setDuration(System.currentTimeMillis() - startTime);

            if (response.isSuccess()) {
                log.info("✅ 工具执行成功: {} (耗时: {}ms)",
                    request.getToolName(), callLog.getDuration());
            }

            return response;

        } catch (Exception e) {
            log.error("❌ 工具执行失败: tool={}, error={}",
                request.getToolName(), e.getMessage(), e);

            callLog.setSuccess(false);
            callLog.setErrorMessage(truncateError(e.getMessage()));
            callLog.setDuration(System.currentTimeMillis() - startTime);

            return ToolResponse.error(e.getMessage(), "TOOL_EXECUTION_ERROR");

        } finally {
            // 异步落库，不阻塞工具响应
            callLogService.saveAsync(callLog);
        }
    }

    private static String truncateError(String msg) {
        if (msg == null) return null;
        return msg.length() <= 500 ? msg : msg.substring(0, 500);
    }

    /** 判断本次调用是否仅展示填写表单（未真正触发写操作，不应被二次确认拦截） */
    private boolean isFormPromptOnly(String toolName, ToolRequest request) {
        if ("apply_refund".equals(toolName)) {
            String reason = request.getString("reason");
            return reason == null || reason.isBlank();
        }
        if ("update_address".equals(toolName)) {
            Object addr = request.getArgs() == null ? null : request.getArgs().get("address");
            return addr == null;
        }
        return false;
    }

    /**
     * 权限校验
     */
    private void validatePermission(ToolDefinition tool, Long userId, String userRole) {
        String[] requiredRoles = tool.getRequiredRoles();

        // 公开工具，无需校验
        if (requiredRoles.length == 0) {
            return;
        }

        // 需要登录
        if (userId == null) {
            throw new IllegalArgumentException("此操作需要登录");
        }

        if (userRole == null || userRole.isBlank()
                || Arrays.stream(requiredRoles).noneMatch(r -> r.equalsIgnoreCase(userRole.trim()))) {
            throw new IllegalArgumentException("当前账号角色无权执行该操作");
        }
        log.debug("✓ 权限校验通过: userId={}, userRole={}, requiredRoles={}",
            userId, userRole, Arrays.toString(requiredRoles));
    }
}
