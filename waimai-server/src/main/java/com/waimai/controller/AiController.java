package com.waimai.controller;

import com.waimai.ai.tool.dto.ToolResponse;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.dto.WebDTO;
import com.waimai.service.AiService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/ai")
public class AiController {

    private final AiService aiService;
    private final TaskExecutor aiStreamExecutor;

    public AiController(AiService aiService, @Qualifier("aiStreamExecutor") TaskExecutor aiStreamExecutor) {
        this.aiService = aiService;
        this.aiStreamExecutor = aiStreamExecutor;
    }

    /** AI 智能客服（同步兼容接口，保留供降级与历史客户端调用） */
    @PostMapping("/chat")
    public R<Map<String, Object>> chat(@RequestBody WebDTO.ChatSendReq req) {
        return R.ok(aiService.chat(UserContext.userId(), req));
    }

    /** AI 智能客服混合 SSE 流式打字机接口（独立异步线程池执行，不阻塞 Tomcat 工作线程） */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody WebDTO.ChatSendReq req, HttpServletResponse response) {
        Long userId = UserContext.userId();
        String userRole = UserContext.role();
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache, no-transform");

        SseEmitter emitter = new SseEmitter(120_000L);
        AtomicBoolean closed = new AtomicBoolean(false);
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> {
            closed.set(true);
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
        });
        emitter.onError(ex -> closed.set(true));

        aiStreamExecutor.execute(() -> aiService.chatStream(userId, userRole, req, emitter, closed));
        return emitter;
    }

    /** 获取当前用户的 AI 客服历史聊天记录 */
    @GetMapping("/history")
    public R<java.util.List<Map<String, Object>>> history(@RequestParam(defaultValue = "60") int limit) {
        return R.ok(aiService.chatHistory(UserContext.userId(), limit));
    }

    /** 清空当前用户的 AI 客服历史聊天记录 */
    @DeleteMapping("/history")
    public R<Void> clearHistory() {
        aiService.clearChatHistory(UserContext.userId());
        return R.ok();
    }

    /** AI 卡片按钮 / 高风险操作二次确认执行入口（JWT 鉴权，userId 由服务端注入） */
    @PostMapping("/tool/execute")
    public R<ToolResponse> executeTool(@RequestBody WebDTO.AiToolExecuteReq req) {
        return R.ok(aiService.executeToolForUser(UserContext.userId(), req));
    }
}
