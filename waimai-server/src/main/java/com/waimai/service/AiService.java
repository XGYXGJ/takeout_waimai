package com.waimai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.ai.engine.AiPrompts;
import com.waimai.ai.engine.BehaviorStatsService;
import com.waimai.ai.engine.LlmGateway;
import com.waimai.ai.tool.core.ToolRegistry;
import com.waimai.ai.tool.dto.CardData;
import com.waimai.ai.tool.dto.ToolRequest;
import com.waimai.ai.tool.dto.ToolResponse;
import com.waimai.ai.tool.service.ToolExecutor;
import com.waimai.dto.WebDTO;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 能力编排（全栈 Java 原生实现）：
 * 智能客服（进程内 Function Calling + 动态卡片）、每日推荐理由、评论情感分析、销量预测、推荐指标监控。
 * 统一处理 degraded 降级（模型池多级降级 → 内置话术/模板理由）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiService {

    /** 单轮对话最大工具调用轮次，防止模型死循环 */
    private static final int MAX_TOOL_ROUNDS = 3;

    private static final Map<String, String> TOOL_LABELS = Map.of(
            "cancel_order", "取消订单",
            "apply_refund", "申请退款",
            "notify_rider", "加急催单"
    );

    private final LlmGateway llmGateway;
    private final BehaviorStatsService behaviorStatsService;
    private final OrdersMapper ordersMapper;
    private final RiderMapper riderMapper;
    private final MerchantMapper merchantMapper;
    private final ReviewMapper reviewMapper;
    private final DishSalesDailyMapper dishSalesDailyMapper;
    private final DishMapper dishMapper;
    private final ChatSessionMapper chatSessionMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final StringRedisTemplate redis;
    private final RecommendService recommendService;
    private final ToolRegistry toolRegistry;
    private final ToolExecutor toolExecutor;
    private final ObjectMapper objectMapper;

    /* ---------- 智能客服（进程内 Function Calling） ---------- */

    public Map<String, Object> chat(Long userId, WebDTO.ChatSendReq req) {
        String message = req.getContent();
        if (message == null || message.isBlank()) {
            throw new com.waimai.common.exception.BizException("消息不能为空");
        }

        // 配额：每用户每日 50 次（安全拆箱 + Redis 短暂抖动/熔断降级不阻断对话）
        String quotaKey = "ai:quota:" + userId + ":" + LocalDate.now();
        if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            try {
                Long usedVal = redis.opsForValue().increment(quotaKey);
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                long used = usedVal == null ? 0L : usedVal;
                if (used == 1L) redis.expire(quotaKey, java.time.Duration.ofDays(1));
                if (used > 50L) throw new com.waimai.common.exception.BizException("今日 AI 客服使用次数已达上限");
            } catch (com.waimai.common.exception.BizException e) {
                throw e;
            } catch (Exception e) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                log.warn("ai quota check degraded (redis unavailable): {}", e.getMessage());
            }
        }

        ChatSession session = findOrCreateSession(userId);
        Map<String, Object> orderContext = buildOrderContext(userId);
        Map<String, Object> userLocation = (req.getLng() != null && req.getLat() != null)
                ? Map.of("lng", req.getLng(), "lat", req.getLat()) : null;
        String intent = guessIntent(message);

        // 拼装系统提示与上下文
        Map<String, Object> ctxBundle = new LinkedHashMap<>();
        if (orderContext != null) ctxBundle.put("activeOrder", orderContext);
        if (userLocation != null) ctxBundle.put("userLocation", userLocation);
        String ctxText = ctxBundle.isEmpty() ? "用户当前无进行中的订单" : toJsonQuietly(ctxBundle);

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system",
                "content", AiPrompts.CUSTOMER_SERVICE_SYSTEM.replace("{order_context}", ctxText)));
        for (Map<String, String> h : recentHistory(session.getId(), 6)) {
            messages.add(Map.of("role", h.get("role"), "content", h.get("content")));
        }
        messages.add(Map.of("role", "user", "content", message));

        // 进程内直接拉取 OpenAI Function Schema（零 HTTP 往返）
        List<Map<String, Object>> openAiTools = buildOpenAiTools();

        List<CardData> cards = new ArrayList<>();
        List<Map<String, Object>> pendingConfirmations = new ArrayList<>();
        List<Map<String, Object>> toolCallsTrace = new ArrayList<>();

        String reply = "";
        boolean degraded = false;

        try {
            boolean finished = false;
            for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
                LlmGateway.LlmTurn turn = llmGateway.chatTurn(
                        messages, openAiTools.isEmpty() ? null : openAiTools, 0.7, 400);
                List<LlmGateway.ToolCall> tcalls = turn.toolCalls();
                if (tcalls == null || tcalls.isEmpty()) {
                    reply = turn.content();
                    finished = true;
                    break;
                }

                // 写入 assistant 工具调用消息
                List<Map<String, Object>> assistantCalls = new ArrayList<>();
                for (LlmGateway.ToolCall tc : tcalls) {
                    assistantCalls.add(Map.of(
                            "id", tc.id(),
                            "type", "function",
                            "function", Map.of("name", tc.name(), "arguments", tc.rawArguments())
                    ));
                }
                Map<String, Object> assistantMsg = new LinkedHashMap<>();
                assistantMsg.put("role", "assistant");
                assistantMsg.put("content", turn.content() == null ? "" : turn.content());
                assistantMsg.put("tool_calls", assistantCalls);
                messages.add(assistantMsg);

                // 进程内直调 ToolExecutor（零网络回环，userId 严格取自已验签的 JWT）
                for (LlmGateway.ToolCall tc : tcalls) {
                    Map<String, Object> targs = new LinkedHashMap<>(tc.arguments());
                    if ("search_merchants".equals(tc.name()) && userLocation != null) {
                        targs.putIfAbsent("lng", userLocation.get("lng"));
                        targs.putIfAbsent("lat", userLocation.get("lat"));
                    }
                    ToolRequest toolReq = ToolRequest.builder()
                            .toolName(tc.name())
                            .args(targs)
                            .userId(userId)
                            .userRole(com.waimai.common.context.UserContext.role())
                            .sessionId(String.valueOf(session.getId()))
                            .confirmed(false)
                            .build();
                    ToolResponse res = toolExecutor.execute(toolReq);

                    Map<String, Object> trace = new LinkedHashMap<>();
                    trace.put("toolName", tc.name());
                    trace.put("success", res.isSuccess());
                    trace.put("errorCode", res.getErrorCode());
                    toolCallsTrace.add(trace);

                    if (res.getCard() != null) {
                        cards.add(res.getCard());
                    }
                    if ("REQUIRES_CONFIRMATION".equals(res.getErrorCode())) {
                        Map<String, Object> pc = new LinkedHashMap<>();
                        pc.put("toolName", tc.name());
                        pc.put("label", TOOL_LABELS.getOrDefault(tc.name(), tc.name()));
                        pc.put("args", targs);
                        pc.put("confirmText", buildConfirmText(tc.name(), targs, res));
                        pendingConfirmations.add(pc);
                    }

                    // 精简结果喂回 LLM（去掉前端渲染卡片结构，省 Token）
                    Map<String, Object> compact = new LinkedHashMap<>();
                    compact.put("success", res.isSuccess());
                    compact.put("message", res.getMessage());
                    compact.put("errorCode", res.getErrorCode());
                    compact.put("data", res.getData());
                    messages.add(Map.of(
                            "role", "tool",
                            "tool_call_id", tc.id(),
                            "content", toJsonQuietly(compact)
                    ));
                }
            }

            if (!finished) {
                // 达最大轮次后做一次纯文本收尾总结
                LlmGateway.LlmTurn finalTurn = llmGateway.chatTurn(messages, null, 0.7, 300);
                reply = finalTurn.content();
            }

            if (reply == null || reply.isBlank()) {
                if (!pendingConfirmations.isEmpty()) {
                    reply = "该操作涉及订单状态变更，请点击下方确认按钮继续处理。";
                } else if (!cards.isEmpty()) {
                    reply = "已为您查询到相关信息，请查看下方卡片~";
                } else {
                    reply = fallbackReply(message, orderContext, intent);
                }
            }
        } catch (LlmGateway.LlmException e) {
            log.warn("[AI] 智能客服模型全降级：{}", e.getMessage());
            degraded = true;
            attachFallbackCards(userId, com.waimai.common.context.UserContext.role(), session.getId(),
                    intent, cards, toolCallsTrace, null, null);
            reply = fallbackReply(message, orderContext, intent);
        }

        // 落库对话历史
        ChatMessage um = new ChatMessage();
        um.setSessionId(session.getId());
        um.setRole("user");
        um.setContent(message);
        chatMessageMapper.insert(um);

        ChatMessage am = new ChatMessage();
        am.setSessionId(session.getId());
        am.setRole("assistant");
        am.setContent(reply);
        if (!cards.isEmpty()) {
            am.setCardsJson(toJsonQuietly(cards));
        }
        chatMessageMapper.insert(am);

        if ("URGE".equals(intent) && orderContext != null && orderContext.get("orderNo") != null) {
            log.info("urge order {} triggered", orderContext.get("orderNo"));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reply", reply);
        result.put("intent", intent);
        result.put("degraded", degraded);
        result.put("cards", cards);
        result.put("pendingConfirmations", pendingConfirmations);
        result.put("toolCalls", toolCallsTrace);
        return result;
    }

    /**
     * AI 智能客服混合 SSE 流式对话（在独立异步线程池中运行，不阻塞 Tomcat 工作线程）：
     * <ul>
     *   <li>阶段状态（status）、工具调用轨迹（tool）、动态卡片（card）、二次确认（confirm）实时推送；</li>
     *   <li>文本回复通过 {@link LlmGateway#chatTurnStream} 逐 token 推送 delta 事件；</li>
     *   <li>严格落库边界：仅在完整生成完毕（或全降级兜底话术生成完毕）后才写入 chat_message，
     *       首 token 前模型失败切备用模型绝不写半截内容，客户端断连或流式中断也不脏落库。</li>
     * </ul>
     */
    public void chatStream(Long userId, WebDTO.ChatSendReq req, SseEmitter emitter, AtomicBoolean closed) {
        chatStream(userId, com.waimai.common.context.UserContext.role(), req, emitter, closed);
    }

    public void chatStream(Long userId, String userRole, WebDTO.ChatSendReq req, SseEmitter emitter, AtomicBoolean closed) {
        try {
            String message = req == null ? null : req.getContent();
            if (message == null || message.isBlank()) {
                sendSse(emitter, closed, "error", Map.of("message", "消息不能为空"));
                safeComplete(emitter, closed);
                return;
            }

            // 配额：每用户每日 50 次（与同步接口共用同一配额键）
            String quotaKey = "ai:quota:" + userId + ":" + LocalDate.now();
            long used = 1;
            if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
                try {
                    Long inc = redis.opsForValue().increment(quotaKey);
                    com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                    if (inc != null) {
                        used = inc;
                        if (used == 1) redis.expire(quotaKey, java.time.Duration.ofDays(1));
                    }
                } catch (Exception e) {
                    com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                    log.warn("[AI-SSE] 配额计数不可用，放行本次请求: {}", e.getMessage());
                }
            }
            if (used > 50) {
                sendSse(emitter, closed, "error", Map.of("message", "今日 AI 客服使用次数已达上限"));
                safeComplete(emitter, closed);
                return;
            }

            sendSse(emitter, closed, "status", Map.of("text", "正在理解你的问题…"));
            if (closed.get()) return;

            ChatSession session = findOrCreateSession(userId);
            Map<String, Object> orderContext = buildOrderContext(userId);
            Map<String, Object> userLocation = (req.getLng() != null && req.getLat() != null)
                    ? Map.of("lng", req.getLng(), "lat", req.getLat()) : null;
            String intent = guessIntent(message);

            Map<String, Object> ctxBundle = new LinkedHashMap<>();
            if (orderContext != null) ctxBundle.put("activeOrder", orderContext);
            if (userLocation != null) ctxBundle.put("userLocation", userLocation);
            String ctxText = ctxBundle.isEmpty() ? "用户当前无进行中的订单" : toJsonQuietly(ctxBundle);

            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system",
                    "content", AiPrompts.CUSTOMER_SERVICE_SYSTEM.replace("{order_context}", ctxText)));
            for (Map<String, String> h : recentHistory(session.getId(), 6)) {
                messages.add(Map.of("role", h.get("role"), "content", h.get("content")));
            }
            messages.add(Map.of("role", "user", "content", message));

            List<Map<String, Object>> openAiTools = buildOpenAiTools();

            List<CardData> cards = new ArrayList<>();
            List<Map<String, Object>> pendingConfirmations = new ArrayList<>();
            List<Map<String, Object>> toolCallsTrace = new ArrayList<>();

            String reply = "";
            boolean degraded = false;
            AtomicBoolean streamedText = new AtomicBoolean(false);
            StringBuilder streamedReplyBuf = new StringBuilder();
            AtomicBoolean needRoundBreak = new AtomicBoolean(false);

            java.util.function.Consumer<String> deltaEmitter = piece -> {
                if (piece == null || piece.isEmpty()) return;
                if (closed.get()) throw new LlmGateway.StreamCancelledException();
                // 若上一轮在触发工具调用前输出了过渡语，新轮次首片文本前自动补换行，确保排版与落库一致
                if (needRoundBreak.compareAndSet(true, false) && streamedReplyBuf.length() > 0) {
                    String sep = "\n\n";
                    streamedReplyBuf.append(sep);
                    if (!sendSse(emitter, closed, "delta", Map.of("text", sep))) {
                        throw new LlmGateway.StreamCancelledException();
                    }
                }
                streamedText.set(true);
                streamedReplyBuf.append(piece);
                if (!sendSse(emitter, closed, "delta", Map.of("text", piece))) {
                    throw new LlmGateway.StreamCancelledException();
                }
            };

            try {
                boolean finished = false;
                for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
                    if (closed.get()) return;
                    LlmGateway.LlmTurn turn = llmGateway.chatTurnStream(
                            messages, openAiTools.isEmpty() ? null : openAiTools, 0.7, 450,
                            deltaEmitter, closed::get);
                    List<LlmGateway.ToolCall> tcalls = turn.toolCalls();
                    if (tcalls == null || tcalls.isEmpty()) {
                        reply = turn.content();
                        finished = true;
                        break;
                    }

                    List<Map<String, Object>> assistantCalls = new ArrayList<>();
                    for (LlmGateway.ToolCall tc : tcalls) {
                        assistantCalls.add(Map.of(
                                "id", tc.id(),
                                "type", "function",
                                "function", Map.of("name", tc.name(), "arguments", tc.rawArguments())
                        ));
                    }
                    Map<String, Object> assistantMsg = new LinkedHashMap<>();
                    assistantMsg.put("role", "assistant");
                    assistantMsg.put("content", turn.content() == null ? "" : turn.content());
                    assistantMsg.put("tool_calls", assistantCalls);
                    messages.add(assistantMsg);

                    for (LlmGateway.ToolCall tc : tcalls) {
                        if (closed.get()) return;
                        sendSse(emitter, closed, "status", Map.of("text", "正在调用：" + streamToolHint(tc.name()) + "…"));
                        Map<String, Object> targs = new LinkedHashMap<>(tc.arguments());
                        if ("search_merchants".equals(tc.name()) && userLocation != null) {
                            targs.putIfAbsent("lng", userLocation.get("lng"));
                            targs.putIfAbsent("lat", userLocation.get("lat"));
                        }
                        ToolRequest toolReq = ToolRequest.builder()
                                .toolName(tc.name())
                                .args(targs)
                                .userId(userId)
                                .userRole(userRole)
                                .sessionId(String.valueOf(session.getId()))
                                .confirmed(false)
                                .build();
                        ToolResponse res = toolExecutor.execute(toolReq);

                        Map<String, Object> trace = new LinkedHashMap<>();
                        trace.put("toolName", tc.name());
                        trace.put("success", res.isSuccess());
                        trace.put("errorCode", res.getErrorCode());
                        toolCallsTrace.add(trace);
                        sendSse(emitter, closed, "tool", trace);

                        if (res.getCard() != null) {
                            cards.add(res.getCard());
                            sendSse(emitter, closed, "card", res.getCard());
                        }
                        if ("REQUIRES_CONFIRMATION".equals(res.getErrorCode())) {
                            Map<String, Object> pc = new LinkedHashMap<>();
                            pc.put("toolName", tc.name());
                            pc.put("label", TOOL_LABELS.getOrDefault(tc.name(), tc.name()));
                            pc.put("args", targs);
                            pc.put("confirmText", buildConfirmText(tc.name(), targs, res));
                            pendingConfirmations.add(pc);
                            sendSse(emitter, closed, "confirm", pc);
                        }

                        Map<String, Object> compact = new LinkedHashMap<>();
                        compact.put("success", res.isSuccess());
                        compact.put("message", res.getMessage());
                        compact.put("errorCode", res.getErrorCode());
                        compact.put("data", res.getData());
                        messages.add(Map.of(
                                "role", "tool",
                                "tool_call_id", tc.id(),
                                "content", toJsonQuietly(compact)
                        ));
                    }
                    if (streamedReplyBuf.length() > 0) {
                        needRoundBreak.set(true);
                    }
                    sendSse(emitter, closed, "status", Map.of("text", "已获取业务数据，正在组织回复…"));
                }

                if (!finished && !closed.get()) {
                    LlmGateway.LlmTurn finalTurn = llmGateway.chatTurnStream(
                            messages, null, 0.7, 350, deltaEmitter, closed::get);
                    reply = finalTurn.content();
                }

                // 优先以实际实时推送到前端气泡的累计文本为准，保证实时显示与刷新后历史记录 100% 一致
                if (streamedReplyBuf.length() > 0) {
                    reply = streamedReplyBuf.toString().trim();
                }

                if (reply == null || reply.isBlank()) {
                    if (!pendingConfirmations.isEmpty()) {
                        reply = "该操作涉及订单状态变更，请点击下方确认按钮继续处理。";
                    } else if (!cards.isEmpty()) {
                        reply = "已为您查询到相关信息，请查看下方卡片~";
                    } else {
                        reply = fallbackReply(message, orderContext, intent);
                    }
                    if (!streamedText.get()) {
                        emitFallbackChunks(emitter, closed, reply);
                    }
                }
            } catch (LlmGateway.StreamCancelledException ex) {
                // 客户端提前断开连接：静默中止，不落库半截内容
                log.debug("[AI-SSE] 客户端已断开连接，终止本次流式输出 userId={}", userId);
                return;
            } catch (LlmGateway.StreamInterruptedException ex) {
                // 首 token 已发出后中途断流：绝不写残缺半截内容到聊天历史表
                log.warn("[AI-SSE] 上游流式输出中途中断，不落库半截内容: {}", ex.getMessage());
                sendSse(emitter, closed, "error", Map.of("message", "网络波动导致回复中断，请重试"));
                safeComplete(emitter, closed);
                return;
            } catch (LlmGateway.LlmException e) {
                log.warn("[AI-SSE] 智能客服模型全降级：{}", e.getMessage());
                degraded = true;
                attachFallbackCards(userId, userRole, session.getId(),
                        intent, cards, toolCallsTrace, emitter, closed);
                reply = fallbackReply(message, orderContext, intent);
                emitFallbackChunks(emitter, closed, reply);
            }

            if (closed.get()) return;

            // 仅在完整回复生成完毕（或完整降级话术生成完毕）后统一落库
            ChatMessage um = new ChatMessage();
            um.setSessionId(session.getId());
            um.setRole("user");
            um.setContent(message);
            chatMessageMapper.insert(um);

            ChatMessage am = new ChatMessage();
            am.setSessionId(session.getId());
            am.setRole("assistant");
            am.setContent(reply);
            if (!cards.isEmpty()) {
                am.setCardsJson(toJsonQuietly(cards));
            }
            chatMessageMapper.insert(am);

            Map<String, Object> donePayload = new LinkedHashMap<>();
            donePayload.put("reply", reply);
            donePayload.put("intent", intent);
            donePayload.put("degraded", degraded);
            donePayload.put("cards", cards);
            donePayload.put("pendingConfirmations", pendingConfirmations);
            donePayload.put("toolCalls", toolCallsTrace);
            sendSse(emitter, closed, "done", donePayload);
            safeComplete(emitter, closed);
        } catch (Exception e) {
            if (!closed.get()) {
                log.warn("[AI-SSE] 流式对话异常: {}", e.getMessage());
                sendSse(emitter, closed, "error", Map.of("message", "客服暂时开小差了，请稍后重试"));
                safeComplete(emitter, closed);
            }
        }
    }

    private void emitFallbackChunks(SseEmitter emitter, AtomicBoolean closed, String text) {
        if (text == null || text.isEmpty() || closed.get()) return;
        int step = 8;
        for (int i = 0; i < text.length(); i += step) {
            if (closed.get()) return;
            String chunk = text.substring(i, Math.min(text.length(), i + step));
            if (!sendSse(emitter, closed, "delta", Map.of("text", chunk))) return;
        }
    }

    private boolean sendSse(SseEmitter emitter, AtomicBoolean closed, String event, Object data) {
        if (closed.get()) return false;
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
            return true;
        } catch (IOException | IllegalStateException e) {
            // 静默吞掉客户端提前关页面触发的 ClientAbortException / IOException
            closed.set(true);
            return false;
        }
    }

    private void safeComplete(SseEmitter emitter, AtomicBoolean closed) {
        if (closed.compareAndSet(false, true)) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
        }
    }

    private String streamToolHint(String toolName) {
        if (toolName == null) return "业务查询";
        return switch (toolName) {
            case "list_my_orders" -> "查询订单列表";
            case "query_order" -> "查询订单详情";
            case "search_merchants" -> "搜索附近商家";
            case "get_menu" -> "查看商家菜单";
            case "track_rider" -> "追踪骑手实时位置";
            case "notify_rider" -> "发送催单提醒";
            case "list_addresses" -> "查询收货地址";
            case "update_address" -> "更新收货地址";
            case "query_payment" -> "查询支付状态";
            case "retry_payment" -> "发起重新支付";
            case "cancel_order" -> "核验取消订单条件";
            case "apply_refund" -> "核验退款申请条件";
            default -> toolName;
        };
    }

    /**
     * 前端用户在聊天卡片上点击操作按钮或二次确认时调用。
     * userId 强制取自已验签的 JWT，绝不信任前端入参。
     */
    public ToolResponse executeToolForUser(Long userId, WebDTO.AiToolExecuteReq req) {
        if (req == null || req.getToolName() == null || req.getToolName().isBlank()) {
            throw new com.waimai.common.exception.BizException("工具名称不能为空");
        }
        ChatSession session = findOrCreateSession(userId);
        ToolRequest toolReq = ToolRequest.builder()
                .toolName(req.getToolName().trim())
                .args(req.getArgs() == null ? new HashMap<>() : req.getArgs())
                .userId(userId)
                .userRole(com.waimai.common.context.UserContext.role())
                .sessionId(String.valueOf(session.getId()))
                .confirmed(Boolean.TRUE.equals(req.getConfirmed()))
                .build();
        ToolResponse response = toolExecutor.execute(toolReq);

        if (response != null && response.isSuccess()) {
            ChatMessage am = new ChatMessage();
            am.setSessionId(session.getId());
            am.setRole("assistant");
            String title = response.getCard() != null && response.getCard().getTitle() != null
                    ? response.getCard().getTitle() : req.getToolName();
            String msg = response.getMessage() != null && !response.getMessage().isBlank()
                    ? response.getMessage() : "操作已完成";
            am.setContent("[" + title + "] " + msg);
            if (response.getCard() != null) {
                am.setCardsJson(toJsonQuietly(List.of(response.getCard())));
            }
            chatMessageMapper.insert(am);
        }
        return response;
    }

    /** 读取当前用户的 AI 客服持久化聊天记录（按时间升序，用于页面刷新/重进恢复） */
    public List<Map<String, Object>> chatHistory(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        List<ChatSession> sessions = chatSessionMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChatSession>()
                        .eq("user_id", userId).orderByDesc("created_at").last("limit 1"));
        if (sessions.isEmpty()) return List.of();
        List<ChatMessage> msgs = chatMessageMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChatMessage>()
                        .eq("session_id", sessions.get(0).getId())
                        .orderByDesc("id")
                        .last("limit " + safeLimit));
        List<Map<String, Object>> out = new ArrayList<>(msgs.size());
        java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        for (int i = msgs.size() - 1; i >= 0; i--) {
            ChatMessage m = msgs.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", m.getId());
            item.put("role", m.getRole());
            item.put("content", m.getContent());
            item.put("createdAt", m.getCreatedAt() == null ? null : fmt.format(m.getCreatedAt()));
            if (m.getCardsJson() != null && !m.getCardsJson().isBlank()) {
                try {
                    item.put("cards", objectMapper.readValue(m.getCardsJson(), List.class));
                } catch (Exception ignored) {
                    item.put("cards", List.of());
                }
            } else {
                item.put("cards", List.of());
            }
            out.add(item);
        }
        return out;
    }

    /** 清空当前用户的 AI 客服聊天记录 */
    public void clearChatHistory(Long userId) {
        List<ChatSession> sessions = chatSessionMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChatSession>()
                        .eq("user_id", userId));
        for (ChatSession s : sessions) {
            chatMessageMapper.delete(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChatMessage>()
                            .eq("session_id", s.getId()));
        }
    }

    private List<Map<String, Object>> buildOpenAiTools() {
        List<Map<String, Object>> raw = toolRegistry.toOpenAIFunctions();
        if (raw == null || raw.isEmpty()) return List.of();
        List<Map<String, Object>> out = new ArrayList<>(raw.size());
        for (Map<String, Object> fn : raw) {
            out.add(Map.of("type", "function", "function", fn));
        }
        return out;
    }

    private String buildConfirmText(String toolName, Map<String, Object> args, ToolResponse res) {
        if (res.getData() instanceof Map<?, ?> m && m.get("confirmText") != null) {
            return String.valueOf(m.get("confirmText"));
        }
        String label = TOOL_LABELS.getOrDefault(toolName, toolName);
        Object orderId = args.get("orderId");
        if (orderId != null) {
            return "确定要对订单 #" + orderId + " 执行「" + label + "」吗？";
        }
        return "确定要执行「" + label + "」操作吗？";
    }

    private ChatSession findOrCreateSession(Long userId) {
        List<ChatSession> list = chatSessionMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChatSession>()
                        .eq("user_id", userId).orderByDesc("created_at").last("limit 1"));
        if (!list.isEmpty()) return list.get(0);
        ChatSession s = new ChatSession();
        s.setUserId(userId);
        s.setTitle("在线客服");
        chatSessionMapper.insert(s);
        return s;
    }

    private List<Map<String, String>> recentHistory(Long sessionId, int n) {
        List<ChatMessage> msgs = chatMessageMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChatMessage>()
                        .eq("session_id", sessionId).orderByDesc("id").last("limit " + n * 2));
        List<Map<String, String>> out = new ArrayList<>();
        for (int i = msgs.size() - 1; i >= 0; i--) {
            ChatMessage m = msgs.get(i);
            Map<String, String> h = new HashMap<>();
            h.put("role", m.getRole());
            h.put("content", m.getContent());
            out.add(h);
        }
        return out;
    }

    private Map<String, Object> buildOrderContext(Long userId) {
        List<Orders> list = ordersMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Orders>()
                        .eq("user_id", userId)
                        .notIn("status", "DELIVERED", "CANCELLED", "REFUNDED")
                        .orderByDesc("created_at").last("limit 1"));
        if (list.isEmpty()) return null;
        Orders o = list.get(0);
        Merchant m = merchantMapper.selectById(o.getMerchantId());
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("orderId", o.getId());
        ctx.put("orderNo", o.getOrderNo());
        ctx.put("status", o.getStatus());
        ctx.put("statusText", orderStatusLabel(o.getStatus()));
        ctx.put("merchantName", m == null ? "" : m.getShopName());
        ctx.put("payAmount", o.getPayAmount());
        ctx.put("createdAt", o.getCreatedAt() == null ? "" : o.getCreatedAt().toString());
        if (o.getRiderId() != null) {
            Rider r = riderMapper.selectById(o.getRiderId());
            if (r != null) {
                ctx.put("riderName", r.getRealName());
                // 发往外部模型的上下文仅提供脱敏骑手手机号，避免明文 PII 外泄
                ctx.put("riderPhone", r.getPhone() == null ? "" : BidService.maskPhoneNumber(r.getPhone()));
            }
        }
        return ctx;
    }

    private static String orderStatusLabel(String status) {
        if (status == null || status.isBlank()) return "处理中";
        return switch (status.trim().toUpperCase(Locale.ROOT)) {
            case "PENDING_PAYMENT" -> "待支付";
            case "PAID" -> "待商家接单";
            case "ACCEPTED" -> "商家备餐中";
            case "WAITING_PICKUP" -> "待骑手取餐";
            case "DELIVERING" -> "骑手配送中";
            case "DELIVERED" -> "已送达";
            case "CANCELLED" -> "已取消";
            case "REFUNDED" -> "已退款";
            default -> status;
        };
    }

    /** 模型降级但用户明确查询订单时，直接通过进程内工具拉取近期订单卡片，避免只剩纯文本回复 */
    private void attachFallbackCards(Long userId, String userRole, Long sessionId, String intent,
                                     List<CardData> cards, List<Map<String, Object>> toolCallsTrace,
                                     SseEmitter emitter, AtomicBoolean closed) {
        if (!"ORDER_QUERY".equals(intent) || !cards.isEmpty() || toolExecutor == null) return;
        try {
            ToolRequest toolReq = ToolRequest.builder()
                    .toolName("list_my_orders")
                    .args(Map.of("limit", 5))
                    .userId(userId)
                    .userRole(userRole == null || userRole.isBlank() ? "USER" : userRole)
                    .sessionId(String.valueOf(sessionId))
                    .confirmed(false)
                    .build();
            ToolResponse res = toolExecutor.execute(toolReq);
            if (res == null) return;
            Map<String, Object> trace = new LinkedHashMap<>();
            trace.put("toolName", "list_my_orders");
            trace.put("success", res.isSuccess());
            trace.put("errorCode", res.getErrorCode());
            toolCallsTrace.add(trace);
            if (emitter != null && closed != null) {
                sendSse(emitter, closed, "tool", trace);
            }
            if (res.isSuccess() && res.getCard() != null) {
                cards.add(res.getCard());
                if (emitter != null && closed != null) {
                    sendSse(emitter, closed, "card", res.getCard());
                }
            }
        } catch (Exception ex) {
            log.debug("[AI] 降级订单卡片拉取跳过: {}", ex.getMessage());
        }
    }

    private String fallbackReply(String message, Map<String, Object> ctx, String intent) {
        if (intent == null) intent = guessIntent(message);
        return switch (intent) {
            case "ORDER_QUERY" -> {
                if (ctx != null && ctx.get("status") != null) {
                    String statusLabel = orderStatusLabel(String.valueOf(ctx.get("status")));
                    String shop = ctx.get("merchantName") != null && !String.valueOf(ctx.get("merchantName")).isBlank()
                            ? "「" + ctx.get("merchantName") + "」" : "";
                    yield "您最近一笔" + shop + "订单当前状态为「" + statusLabel + "」，订单号 "
                            + ctx.get("orderNo") + "，可在下方卡片查看或点击进入订单详情哦~";
                }
                yield "您当前没有进行中的订单，下方为您展示最近的订单记录哦~";
            }
            case "URGE" -> "已为您向商家催单，商家会尽快出餐哦~";
            case "REFUND" -> "商户未接单会自动全额退款；接单后请先与商户协商，或申请平台介入处理哦~";
            case "COUPON" -> "优惠券可在下单结算页选择使用，记得注意使用门槛和有效期哦~";
            default -> "这个问题我转人工客服为您处理啦~";
        };
    }

    private String guessIntent(String msg) {
        if (msg.contains("订单") || msg.contains("单号") || msg.contains("我的单") || msg.contains("送到哪")) return "ORDER_QUERY";
        if (msg.contains("催") || msg.contains("快点") || msg.contains("多久")) return "URGE";
        if (msg.contains("退") || msg.contains("取消")) return "REFUND";
        if (msg.contains("优惠券") || msg.contains("红包")) return "COUPON";
        return "OTHER";
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;

    /* ---------- 每日推荐（含 AI 推荐理由回填 + L1 60s 热点缓存） ---------- */

    @SuppressWarnings("unchecked")
    public Map<String, Object> dailyRecommend(Long userId, Double lng, Double lat) {
        String lngKey = lng != null ? String.format(Locale.ROOT, "%.2f", lng) : "0";
        String latKey = lat != null ? String.format(Locale.ROOT, "%.2f", lat) : "0";
        // 登录用户缓存 2 小时，匿名用户走 10 分钟短时通用缓存降低未登录首页冷启动耗时
        String cacheKey = userId != null
                ? "ai:daily:" + userId + ":" + LocalDate.now() + ":" + timeSlot() + ":" + lngKey + ":" + latKey
                : "ai:daily:anon:" + LocalDate.now() + ":" + timeSlot() + ":" + lngKey + ":" + latKey;
        if (hotCache != null) {
            Map<String, Object> l1Hit = hotCache.get(cacheKey);
            if (l1Hit != null) return l1Hit;
        }
        java.time.Duration cacheTtl = userId != null
                ? java.time.Duration.ofHours(2)
                : java.time.Duration.ofMinutes(10);
        if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            try {
                String cached = redis.opsForValue().get(cacheKey);
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                if (cached != null) {
                    Map<String, Object> res = objectMapper.readValue(cached, Map.class);
                    if (hotCache != null && res != null) hotCache.put(cacheKey, res, 60_000L);
                    return res;
                }
            } catch (Exception e) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            }
        }

        List<Map<String, Object>> candidates = recommendService.dailyRecommend(userId, lng, lat);

        // 精简候选与用户画像送给 LLM 生成推荐理由
        List<Map<String, Object>> slimCandidates = new ArrayList<>();
        for (int i = 0; i < Math.min(candidates.size(), 10); i++) {
            Map<String, Object> c = candidates.get(i);
            Map<String, Object> ac = new LinkedHashMap<>();
            ac.put("dishId", c.get("dishId"));
            ac.put("dishName", c.get("dishName"));
            ac.put("merchantName", c.get("merchantName"));
            ac.put("source", c.get("source"));
            ac.put("ctr", c.get("ctr"));
            slimCandidates.add(ac);
        }

        Map<String, Double> slimProfile = topProfileTags(userId);
        Map<String, Object> userMsg = new LinkedHashMap<>();
        userMsg.put("candidates", slimCandidates);
        userMsg.put("userProfile", slimProfile);
        userMsg.put("context", Map.of("weekday", weekday(), "timeSlot", timeSlot()));

        Map<Long, String> reasons = new HashMap<>();
        boolean degraded = false;
        if (!slimCandidates.isEmpty()) {
            try {
                String raw = llmGateway.chat(List.of(
                        Map.of("role", "system", "content", AiPrompts.RECOMMEND_SYSTEM),
                        Map.of("role", "user", "content", toJsonQuietly(userMsg))
                ), false, 0.7, 600);
                JsonNode parsed = llmGateway.parseJson(raw);
                JsonNode arr = parsed;
                if (parsed.isObject()) {
                    if (parsed.has("items")) arr = parsed.get("items");
                    else if (parsed.has("reasons")) arr = parsed.get("reasons");
                    else if (parsed.has("data")) arr = parsed.get("data");
                }
                if (arr != null && arr.isArray()) {
                    for (JsonNode item : arr) {
                        if (item.has("dishId") && item.has("reason")) {
                            reasons.put(item.get("dishId").asLong(), item.get("reason").asText());
                        }
                    }
                } else {
                    degraded = true;
                }
            } catch (Exception e) {
                log.warn("[AI] 推荐理由生成降级：{}", e.getMessage());
                degraded = true;
            }
        }

        for (Map<String, Object> c : candidates) {
            String reason = reasons.get(((Number) c.get("dishId")).longValue());
            if (reason != null && !reason.isBlank()) c.put("reason", reason);
        }

        Map<String, Object> result = new HashMap<>();
        result.put("items", candidates);
        result.put("degraded", degraded);
        if (hotCache != null) hotCache.put(cacheKey, result, 60_000L);
        if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            try {
                redis.opsForValue().set(cacheKey,
                        objectMapper.writeValueAsString(result),
                        cacheTtl);
                com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            } catch (Exception e) {
                com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            }
        }
        return result;
    }

    private Map<String, Double> topProfileTags(Long userId) {
        if (userId == null || com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return Map.of();
        Map<Object, Object> raw;
        try {
            raw = redis.opsForHash().entries("user:profile:" + userId);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            return Map.of();
        }
        if (raw == null || raw.isEmpty()) return Map.of();
        return raw.entrySet().stream()
                .filter(e -> !String.valueOf(e.getKey()).startsWith("cat:"))
                .map(e -> {
                    try {
                        return Map.entry(String.valueOf(e.getKey()), Double.parseDouble(String.valueOf(e.getValue())));
                    } catch (NumberFormatException ex) {
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(10)
                .collect(java.util.stream.Collectors.toMap(
                        Map.Entry::getKey,
                        e -> Math.round(e.getValue() * 100.0) / 100.0,
                        (a, b) -> a,
                        LinkedHashMap::new));
    }

    /** 冷启动画像初始化：新用户口味问卷同时写入持久偏好 user:pref 与即时画像 user:profile */
    public void initUserProfile(Long userId, List<String> tags) {
        if (userId == null || tags == null || tags.isEmpty()) return;
        Map<String, String> profile = new HashMap<>();
        double baseScore = 1.0;
        for (String tag : tags) {
            if (tag != null && !tag.isBlank()) {
                profile.put(tag.trim(), String.valueOf(baseScore));
            }
        }
        if (profile.isEmpty()) return;
        if (hotCache != null) hotCache.evictPrefix("ai:daily:" + userId + ":");
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            log.info("冷启动画像初始化（Redis 离线跳过缓存写入） userId={} tags={}", userId, tags);
            return;
        }
        try {
            String prefKey = "user:pref:" + userId;
            redis.delete(prefKey);
            redis.opsForHash().putAll(prefKey, profile);
            redis.expire(prefKey, java.time.Duration.ofDays(30));

            String key = "user:profile:" + userId;
            redis.opsForHash().putAll(key, profile);
            redis.expire(key, java.time.Duration.ofDays(7));

            // 立即失效该用户的每日推荐缓存（使用非阻塞 SCAN 替代 redis.keys，避免大实例阻塞主线程）
            org.springframework.data.redis.core.ScanOptions opts =
                    org.springframework.data.redis.core.ScanOptions.scanOptions()
                            .match("ai:daily:" + userId + ":*")
                            .count(100)
                            .build();
            List<String> stale = new ArrayList<>();
            try (org.springframework.data.redis.core.Cursor<String> cursor = redis.scan(opts)) {
                while (cursor != null && cursor.hasNext()) {
                    stale.add(cursor.next());
                }
            }
            if (!stale.isEmpty()) {
                redis.delete(stale);
            }
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("冷启动画像写入 Redis 降级跳过 userId={}: {}", userId, e.getMessage());
        }
        log.info("冷启动画像初始化 userId={} tags={}", userId, tags);
    }

    /** 推荐系统整体运行指标（管理端监控仪表板使用） */
    public Map<String, Object> recommendStats() {
        return behaviorStatsService.recommendStats();
    }

    private String weekday() {
        return switch (LocalDate.now().getDayOfWeek()) {
            case MONDAY -> "周一"; case TUESDAY -> "周二"; case WEDNESDAY -> "周三";
            case THURSDAY -> "周四"; case FRIDAY -> "周五"; case SATURDAY -> "周六"; case SUNDAY -> "周日";
        };
    }

    private String timeSlot() {
        int h = LocalDateTime.now().getHour();
        if (h < 10) return "早餐";
        if (h < 14) return "午餐";
        if (h < 17) return "下午茶";
        if (h < 21) return "晚餐";
        return "夜宵";
    }

    /* ---------- 评论情感分析 ---------- */

    @org.springframework.scheduling.annotation.Async
    public void analyzeSentimentAsync(Long reviewId) {
        analyzeSentiment(reviewId);
    }

    public void analyzeSentiment(Long reviewId) {
        Review r = reviewMapper.selectById(reviewId);
        if (r == null) return;
        boolean analyzed = false;
        if (r.getContent() != null && !r.getContent().isBlank()) {
            try {
                String content = r.getContent();
                String raw = llmGateway.chat(List.of(
                        Map.of("role", "system", "content", AiPrompts.SENTIMENT_SYSTEM),
                        Map.of("role", "user", "content", content)
                ), true, 0.2, 100);
                JsonNode node = llmGateway.parseJson(raw);
                if (node != null && node.has("sentiment")) {
                    String s = node.get("sentiment").asText("NEU").trim().toUpperCase();
                    if (!Set.of("POS", "NEU", "NEG").contains(s)) s = "NEU";
                    r.setSentiment(s);
                    if (node.has("score")) {
                        double rawScore = node.get("score").asDouble(0.5);
                        if (!Double.isFinite(rawScore)) rawScore = 0.5;
                        double clamped = Math.max(0.0, Math.min(1.0, rawScore));
                        r.setSentimentScore(java.math.BigDecimal.valueOf(clamped)
                                .setScale(2, java.math.RoundingMode.HALF_UP));
                    } else {
                        r.setSentimentScore(null);
                    }
                    reviewMapper.updateById(r);
                    analyzed = true;
                }
            } catch (Exception e) {
                log.warn("sentiment analyze error, fallback to rating-based label: {}", e.getMessage());
            }
        }
        // 外部模型异常或无文字评价时按星级兜底落库，确保评价治理统计与标签始终完整闭环
        if (!analyzed && (r.getSentiment() == null || r.getSentiment().isBlank())) {
            int star = r.getRating() == null ? 3 : r.getRating();
            String fb = star >= 4 ? "POS" : (star <= 2 ? "NEG" : "NEU");
            double fbScore = star >= 4 ? 0.85 : (star <= 2 ? 0.15 : 0.50);
            r.setSentiment(fb);
            r.setSentimentScore(java.math.BigDecimal.valueOf(fbScore).setScale(2, java.math.RoundingMode.HALF_UP));
            try {
                reviewMapper.updateById(r);
            } catch (Exception ignored) { }
        }
    }

    /* ---------- 销量预测 ---------- */

    public Map<String, Object> forecast(Long merchantUserId) {
        List<Merchant> list = merchantMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Merchant>()
                        .eq("user_id", merchantUserId).last("limit 1"));
        if (list.isEmpty()) {
            throw new com.waimai.common.exception.BizException("当前账号未绑定商户");
        }
        Long merchantId = list.get(0).getId();

        List<Dish> dishes = dishMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Dish>()
                        .eq("merchant_id", merchantId).eq("status", 1));
        if (dishes == null || dishes.isEmpty()) return Map.of("items", List.of());

        List<Long> dishIds = dishes.stream().map(Dish::getId).filter(Objects::nonNull).toList();
        List<DishSalesDaily> allSales = dishIds.isEmpty() ? List.of() : dishSalesDailyMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<DishSalesDaily>()
                        .in("dish_id", dishIds)
                        .ge("stat_date", LocalDate.now().minusDays(28))
                        .orderByAsc("stat_date"));
        Map<Long, List<DishSalesDaily>> salesByDish =
                com.waimai.common.util.BatchLoaders.groupBy(allSales, DishSalesDaily::getDishId);

        List<Map<String, Object>> result = new ArrayList<>(dishes.size());
        for (Dish d : dishes) {
            List<DishSalesDaily> sales = salesByDish.getOrDefault(d.getId(), List.of());
            int forecast = simpleForecast(sales);
            Map<String, Object> m = new HashMap<>();
            m.put("dishId", d.getId());
            m.put("dishName", d.getName());
            m.put("forecast", forecast);
            m.put("suggestion", (int) Math.ceil(forecast * 1.1));
            m.put("history", sales.stream().map(s -> Map.of(
                    "date", s.getStatDate().toString(), "qty", s.getQuantity())).toList());
            result.add(m);
        }
        return Map.of("items", result);
    }

    /**
     * 销量预测：Holt 阻尼双指数平滑（Level + Trend，α=0.6, β=0.4, φ=0.8）。
     * 相比等权 7 日均值，能及时响应近期周期波动与拐点，避免相位滞后导致的备货偏差。
     */
    private int simpleForecast(List<DishSalesDaily> sales) {
        if (sales.isEmpty()) return 0;
        if (sales.size() == 1) return Math.max(0, sales.get(0).getQuantity());
        double alpha = 0.6;
        double beta = 0.4;
        double phi = 0.8;
        double level = sales.get(0).getQuantity();
        double trend = sales.get(1).getQuantity() - level;
        for (int i = 1; i < sales.size(); i++) {
            double y = sales.get(i).getQuantity();
            double prevLevel = level;
            level = alpha * y + (1.0 - alpha) * (level + phi * trend);
            trend = beta * (level - prevLevel) + (1.0 - beta) * phi * trend;
        }
        return (int) Math.max(0, Math.round(level + phi * trend));
    }

    private String toJsonQuietly(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return String.valueOf(obj);
        }
    }
}
