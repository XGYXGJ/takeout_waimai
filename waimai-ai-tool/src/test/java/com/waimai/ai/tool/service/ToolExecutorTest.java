package com.waimai.ai.tool.service;

import com.waimai.ai.tool.annotation.AiTool;
import com.waimai.ai.tool.core.ToolDefinition;
import com.waimai.ai.tool.core.ToolRegistry;
import com.waimai.ai.tool.dto.ToolRequest;
import com.waimai.ai.tool.dto.ToolResponse;
import com.waimai.ai.tool.mapper.ToolCallLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 工具执行引擎测试
 */
@SpringBootTest
class ToolExecutorTest {

    @Autowired
    private ToolExecutor toolExecutor;

    @Autowired
    private ToolRegistry toolRegistry;

    @MockBean
    private ToolCallLogMapper logMapper;

    private ToolRequest testRequest;

    @BeforeEach
    void setUp() {
        testRequest = new ToolRequest();
        testRequest.setToolName("executor_test_tool");
        testRequest.setArgs(new HashMap<>(Map.of("param", "World")));
        testRequest.setUserId(1001L);
        testRequest.setSessionId("sess_test");
    }

    @Test
    void testExecuteToolSuccess() {
        ToolDefinition tool = toolRegistry.getTool("executor_test_tool");
        assertNotNull(tool, "executor_test_tool 应已注册");

        ToolResponse response = toolExecutor.execute(testRequest);
        assertNotNull(response);
        assertTrue(response.isSuccess(), "工具应执行成功，实际: " + response.getErrorCode());
        assertNotNull(response.getData());
    }

    @Test
    void testExecuteNonExistentTool() {
        testRequest.setToolName("non_existent_tool");
        ToolResponse response = toolExecutor.execute(testRequest);

        assertNotNull(response);
        assertFalse(response.isSuccess());
        assertEquals("TOOL_NOT_FOUND", response.getErrorCode());
    }

    @Test
    void testUnauthorizedAccess() {
        // 创建需要权限的测试工具请求
        testRequest.setToolName("protected_tool");
        testRequest.setUserId(null); // 未登录

        ToolResponse response = toolExecutor.execute(testRequest);
        assertNotNull(response);
        assertFalse(response.isSuccess());
    }

    @Test
    void testProtectedToolFailClosedWhenRoleMissingOrMismatched() {
        testRequest.setToolName("protected_tool");
        testRequest.setUserId(1001L);

        // null 角色必须拒绝（fail-closed）
        testRequest.setUserRole(null);
        ToolResponse nullRoleResp = toolExecutor.execute(testRequest);
        assertFalse(nullRoleResp.isSuccess());

        // 空串角色必须拒绝
        testRequest.setUserRole("   ");
        ToolResponse blankRoleResp = toolExecutor.execute(testRequest);
        assertFalse(blankRoleResp.isSuccess());

        // 非 USER 角色必须拒绝
        testRequest.setUserRole("MERCHANT");
        ToolResponse wrongRoleResp = toolExecutor.execute(testRequest);
        assertFalse(wrongRoleResp.isSuccess());

        // 正确 USER 角色放行
        testRequest.setUserRole("USER");
        ToolResponse okResp = toolExecutor.execute(testRequest);
        assertTrue(okResp.isSuccess(), "USER 角色应放行，实际: " + okResp.getMessage());
    }

    @Test
    void testToolExecutionLogging() {
        // 验证工具执行日志被记录（logMapper 为 MockBean，只验证执行链路走通）
        ToolDefinition tool = toolRegistry.getTool("executor_test_tool");
        assertNotNull(tool, "executor_test_tool 应已注册");
        ToolResponse response = toolExecutor.execute(testRequest);
        assertNotNull(response);
        assertTrue(response.isSuccess());
    }

    @Test
    void testEarlyReturnBranchesAlwaysPopulateNonNullSuccessAndDuration() {
        // 1) TOOL_NOT_FOUND 早返回分支必须写入 success=false 与 duration>=0，避免 NOT NULL 约束 SQL 报错
        ToolRequest missingReq = new ToolRequest();
        missingReq.setToolName("missing_whitebox_tool");
        missingReq.setUserId(9901L);
        missingReq.setSessionId("wb_sess_1");
        ToolResponse r1 = toolExecutor.execute(missingReq);
        assertEquals("TOOL_NOT_FOUND", r1.getErrorCode());
        org.mockito.Mockito.verify(logMapper, org.mockito.Mockito.timeout(2000).times(1))
                .insert(org.mockito.ArgumentMatchers.argThat(logRow ->
                        Long.valueOf(9901L).equals(logRow.getUserId())
                                && Boolean.FALSE.equals(logRow.getSuccess())
                                && logRow.getDuration() != null && logRow.getDuration() >= 0
                                && logRow.getErrorMessage() != null));

        // 2) REQUIRES_CONFIRMATION 早返回分支同样必须写入 success=false 与 duration>=0
        ToolRequest confirmReq = new ToolRequest();
        confirmReq.setToolName("confirm_required_tool");
        confirmReq.setUserId(9902L);
        confirmReq.setSessionId("wb_sess_2");
        confirmReq.setConfirmed(false);
        ToolResponse r2 = toolExecutor.execute(confirmReq);
        assertEquals("REQUIRES_CONFIRMATION", r2.getErrorCode());
        org.mockito.Mockito.verify(logMapper, org.mockito.Mockito.timeout(2000).times(1))
                .insert(org.mockito.ArgumentMatchers.argThat(logRow ->
                        Long.valueOf(9902L).equals(logRow.getUserId())
                                && Boolean.FALSE.equals(logRow.getSuccess())
                                && logRow.getDuration() != null && logRow.getDuration() >= 0));
    }

    @Component("confirmRequiredTestTool")
    public static class ConfirmRequiredTestTool {

        @AiTool(
            name = "confirm_required_tool",
            description = "需要二次确认的测试工具",
            requiresConfirmation = true,
            requiredRoles = {},
            cardType = "test_card"
        )
        public ToolResponse execute(ToolRequest request) {
            return ToolResponse.success(Map.of("ok", true));
        }
    }

    /**
     * 测试工具示例
     */
    @Component("executorTestTool")
    public static class TestTool {

        @AiTool(
            name = "executor_test_tool",
            description = "执行引擎测试工具",
            requiredRoles = {},
            cardType = "test_card"
        )
        public ToolResponse execute(ToolRequest request) {
            String param = request.getString("param");
            return ToolResponse.success(Map.of("message", "Hello " + param));
        }
    }

    /**
     * 受保护的测试工具（需要权限）
     */
    @Component
    public static class ProtectedTestTool {

        @AiTool(
            name = "protected_tool",
            description = "受保护的测试工具",
            requiredRoles = {"USER"},
            cardType = "test_card"
        )
        public ToolResponse execute(ToolRequest request) {
            return ToolResponse.success(Map.of("message", "Protected"));
        }
    }
}
