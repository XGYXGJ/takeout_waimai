package com.waimai.ai.tool.controller;

import com.waimai.ai.tool.mapper.ToolCallLogMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 内部密钥校验测试（配置了 waimai.ai-tool.internal-key 的场景）
 */
@SpringBootTest(properties = "waimai.ai-tool.internal-key=test-secret")
@AutoConfigureMockMvc
class InternalKeyTest {

    @MockBean
    private ToolCallLogMapper logMapper;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void missingKeyIsRejected() throws Exception {
        mockMvc.perform(get("/api/ai-tools/list"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    @Test
    void wrongKeyIsRejected() throws Exception {
        mockMvc.perform(get("/api/ai-tools/list").header("X-Internal-Key", "nope"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void correctKeyIsAccepted() throws Exception {
        mockMvc.perform(get("/api/ai-tools/list").header("X-Internal-Key", "test-secret"))
            .andExpect(status().isOk());
    }

    @Test
    void emptyConfiguredKeyIsFailClosed() throws Exception {
        com.waimai.ai.tool.config.InternalKeyInterceptor interceptor =
                new com.waimai.ai.tool.config.InternalKeyInterceptor("");
        org.springframework.mock.web.MockHttpServletRequest req =
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/ai-tools/list");
        org.springframework.mock.web.MockHttpServletResponse resp =
                new org.springframework.mock.web.MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(req, resp, new Object());
        org.junit.jupiter.api.Assertions.assertFalse(allowed);
        org.junit.jupiter.api.Assertions.assertEquals(401, resp.getStatus());
    }
}
