package com.waimai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.ai.engine.BehaviorStatsService;
import com.waimai.ai.engine.LlmGateway;
import com.waimai.ai.tool.core.ToolRegistry;
import com.waimai.ai.tool.dto.ToolResponse;
import com.waimai.ai.tool.service.ToolExecutor;
import com.waimai.dto.WebDTO;
import com.waimai.entity.ChatMessage;
import com.waimai.entity.ChatSession;
import com.waimai.mapper.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AI 客服混合 SSE 流式输出：落库、首 token 后断流保护与全降级兜底单测")
class AiChatStreamTest {

    @Mock private LlmGateway llmGateway;
    @Mock private BehaviorStatsService behaviorStatsService;
    @Mock private OrdersMapper ordersMapper;
    @Mock private RiderMapper riderMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private ReviewMapper reviewMapper;
    @Mock private DishSalesDailyMapper dishSalesDailyMapper;
    @Mock private DishMapper dishMapper;
    @Mock private ChatSessionMapper chatSessionMapper;
    @Mock private ChatMessageMapper chatMessageMapper;
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOps;
    @Mock private RecommendService recommendService;
    @Mock private ToolRegistry toolRegistry;
    @Mock private ToolExecutor toolExecutor;

    private AiService aiService;

    @BeforeEach
    void setUp() {
        lenient().when(redis.opsForValue()).thenReturn(valueOps);
        lenient().when(valueOps.increment(anyString())).thenReturn(1L);
        lenient().when(toolRegistry.toOpenAIFunctions()).thenReturn(List.of());
        lenient().when(ordersMapper.selectList(any())).thenReturn(List.of());

        ChatSession session = new ChatSession();
        session.setId(501L);
        session.setUserId(1L);
        lenient().when(chatSessionMapper.selectList(any())).thenReturn(List.of(session));
        lenient().when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        aiService = new AiService(
                llmGateway, behaviorStatsService, ordersMapper, riderMapper, merchantMapper,
                reviewMapper, dishSalesDailyMapper, dishMapper, chatSessionMapper, chatMessageMapper,
                redis, recommendService, toolRegistry, toolExecutor, new ObjectMapper()
        );
    }

    @Test
    @DisplayName("流式回复正常完成：逐段推送后一次性将完整问答写入 chat_message")
    @SuppressWarnings("unchecked")
    void chatStream_normalComplete_persistsCompleteReplyOnce() {
        when(llmGateway.chatTurnStream(anyList(), any(), anyDouble(), anyInt(), any(), any()))
                .thenAnswer(inv -> {
                    Consumer<String> onDelta = inv.getArgument(4);
                    onDelta.accept("您好，");
                    onDelta.accept("很高兴为您服务！");
                    return new LlmGateway.LlmTurn("您好，很高兴为您服务！", List.of(), true);
                });

        WebDTO.ChatSendReq req = new WebDTO.ChatSendReq();
        req.setContent("你好");
        SseEmitter emitter = new SseEmitter(10_000L);
        AtomicBoolean closed = new AtomicBoolean(false);

        aiService.chatStream(1L, req, emitter, closed);

        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageMapper, times(2)).insert(captor.capture());
        List<ChatMessage> saved = captor.getAllValues();
        assertEquals("user", saved.get(0).getRole());
        assertEquals("你好", saved.get(0).getContent());
        assertEquals("assistant", saved.get(1).getRole());
        assertEquals("您好，很高兴为您服务！", saved.get(1).getContent());
        assertTrue(closed.get());
    }

    @Test
    @DisplayName("首 token 后中途断流（StreamInterruptedException）：绝不向 chat_message 写入半截残缺内容")
    void chatStream_interruptedMidStream_doesNotPersistPartialReply() {
        when(llmGateway.chatTurnStream(anyList(), any(), anyDouble(), anyInt(), any(), any()))
                .thenThrow(new LlmGateway.StreamInterruptedException("upstream reset", new RuntimeException("eof")));

        WebDTO.ChatSendReq req = new WebDTO.ChatSendReq();
        req.setContent("帮我推荐一家店");
        SseEmitter emitter = new SseEmitter(10_000L);
        AtomicBoolean closed = new AtomicBoolean(false);

        aiService.chatStream(1L, req, emitter, closed);

        // 绝不能写入半截历史记录
        verify(chatMessageMapper, never()).insert(any());
        assertTrue(closed.get());
    }

    @Test
    @DisplayName("模型池全失败触发降级兜底：兜底完整话术生成完毕后再统一落库")
    void chatStream_allModelsDegraded_persistsFallbackReply() {
        when(llmGateway.chatTurnStream(anyList(), any(), anyDouble(), anyInt(), any(), any()))
                .thenThrow(new LlmGateway.LlmException("all models down"));

        WebDTO.ChatSendReq req = new WebDTO.ChatSendReq();
        req.setContent("我的外卖怎么还没到");
        SseEmitter emitter = new SseEmitter(10_000L);
        AtomicBoolean closed = new AtomicBoolean(false);

        aiService.chatStream(1L, req, emitter, closed);

        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageMapper, times(2)).insert(captor.capture());
        assertFalse(captor.getAllValues().get(1).getContent().isBlank());
        assertTrue(closed.get());
    }

    @Test
    @DisplayName("客户端提前断开（closed=true）：静默退出且不写库")
    void chatStream_clientAlreadyDisconnected_exitsSilentlyWithoutPersist() {
        WebDTO.ChatSendReq req = new WebDTO.ChatSendReq();
        req.setContent("查订单");
        SseEmitter emitter = new SseEmitter(10_000L);
        AtomicBoolean closed = new AtomicBoolean(true);

        aiService.chatStream(1L, req, emitter, closed);

        verify(llmGateway, never()).chatTurnStream(anyList(), any(), anyDouble(), anyInt(), any(), any());
        verify(chatMessageMapper, never()).insert(any());
    }

    @Test
    @DisplayName("工具调用前存在过渡语：落库内容与前端实时流式拼接文本完全一致（自动换行分隔）")
    @SuppressWarnings("unchecked")
    void chatStream_prefaceBeforeToolCall_persistedMatchesStreamedOutput() {
        when(toolRegistry.toOpenAIFunctions()).thenReturn(List.of(Map.of("name", "list_my_orders")));
        when(toolExecutor.execute(any())).thenReturn(
                ToolResponse.builder().success(true).message("查询成功").data(Map.of("count", 1)).build());

        AtomicInteger round = new AtomicInteger(0);
        when(llmGateway.chatTurnStream(anyList(), any(), anyDouble(), anyInt(), any(), any()))
                .thenAnswer(inv -> {
                    Consumer<String> onDelta = inv.getArgument(4);
                    if (round.getAndIncrement() == 0) {
                        onDelta.accept("好的，我帮您查一下最近的订单。");
                        return new LlmGateway.LlmTurn(
                                "好的，我帮您查一下最近的订单。",
                                List.of(new LlmGateway.ToolCall("call_1", "list_my_orders", Map.of(), "{}")),
                                true);
                    }
                    onDelta.accept("您有一笔正在配送中的订单。");
                    return new LlmGateway.LlmTurn("您有一笔正在配送中的订单。", List.of(), true);
                });

        WebDTO.ChatSendReq req = new WebDTO.ChatSendReq();
        req.setContent("查一下我的订单");
        SseEmitter emitter = new SseEmitter(10_000L);
        AtomicBoolean closed = new AtomicBoolean(false);

        aiService.chatStream(1L, req, emitter, closed);

        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageMapper, times(2)).insert(captor.capture());
        assertEquals(
                "好的，我帮您查一下最近的订单。\n\n您有一笔正在配送中的订单。",
                captor.getAllValues().get(1).getContent());
        assertTrue(closed.get());
    }
}
