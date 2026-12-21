package com.waimai.ai.tool.controller;

import com.waimai.ai.tool.annotation.AiTool;
import com.waimai.ai.tool.core.ToolRegistry;
import com.waimai.ai.tool.dto.CardData;
import com.waimai.ai.tool.dto.ToolRequest;
import com.waimai.ai.tool.dto.ToolResponse;
import com.waimai.ai.tool.mapper.ToolCallLogMapper;
import com.waimai.ai.tool.service.ToolExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.test.web.servlet.MockMvc;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 工具 API 控制器测试
 */
@SpringBootTest(properties = "waimai.ai-tool.internal-key=test-controller-key")
@AutoConfigureMockMvc
class ToolControllerTest {

    private static final String TEST_KEY = "test-controller-key";

    @MockBean
    private ToolCallLogMapper logMapper;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void testListTools() throws Exception {
        mockMvc.perform(get("/api/ai-tools/list").header("X-Internal-Key", TEST_KEY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total", isA(Integer.class)))
            .andExpect(jsonPath("$.tools", isA(List.class)));
    }

    @Test
    void testOpenAIFunctions() throws Exception {
        mockMvc.perform(get("/api/ai-tools/openai-functions").header("X-Internal-Key", TEST_KEY))
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$", isA(List.class)));
    }

    @Test
    void testGetToolInfo() throws Exception {
        mockMvc.perform(get("/api/ai-tools/test_tool").header("X-Internal-Key", TEST_KEY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").exists())
            .andExpect(jsonPath("$.description").exists());
    }

    @Test
    void testGetStats() throws Exception {
        mockMvc.perform(get("/api/ai-tools/stats").header("X-Internal-Key", TEST_KEY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalTools", isA(Integer.class)))
            .andExpect(jsonPath("$.toolNames", isA(List.class)));
    }

    @Test
    void testExecuteTool() throws Exception {
        Map<String, Object> request = new HashMap<>();
        request.put("toolName", "test_tool");
        request.put("args", Map.of("param", "World"));
        request.put("userId", 1001);
        request.put("sessionId", "sess_test");

        mockMvc.perform(post("/api/ai-tools/execute")
            .header("X-Internal-Key", TEST_KEY)
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(request)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").exists());
    }

    /**
     * 测试工具示例
     */
    @Component("controllerTestTool")
    public static class TestTool {

        @AiTool(
            name = "test_tool",
            description = "控制器测试工具",
            requiredRoles = {},
            cardType = "test_card"
        )
        public ToolResponse execute(ToolRequest request) {
            String param = request.getString("param");

            CardData card = CardData.builder()
                .cardType("test_card")
                .title("测试卡片")
                .data(Map.of("message", "Hello " + param))
                .build();

            return ToolResponse.success(Map.of("message", "Hello " + param), card);
        }
    }

    /**
     * 将对象转换为 JSON 字符串
     */
    private static String asJsonString(final Object obj) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(obj);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
