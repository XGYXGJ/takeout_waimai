package com.waimai.ai.engine;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.entity.AiModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 统一 LLM 调用网关（Java 原生实现，替代原 Python client.py + admin.py 模型探测逻辑）。
 *
 * <p>支持三类 provider 并按模型池优先级自动降级：
 * <ul>
 *   <li>{@code openai}：OpenAI 兼容接口（DeepSeek / 通义千问 / 自建网关），原生支持 Function Calling</li>
 *   <li>{@code ollama}：本地 Ollama {@code /api/chat}，支持 Function Calling（老模型自动回退纯对话）</li>
 *   <li>{@code zen}：OpenCode Zen 免费模型（SSE 流式 + 门禁请求头），不支持业务 tools 时自动纯文本兜底</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmGateway {

    private static final String ZEN_UPSTREAM = "https://opencode.ai/zen/v1/chat/completions";
    private static final String ZEN_MODELS_URL = "https://opencode.ai/inference/v1/models";
    private static final String ZEN_UA = "opencode/1.18.13";
    private static final Set<String> ZEN_FREE_WHITELIST = Set.of("big-pickle");
    private static final String JSON_HINT = "请严格输出合法 JSON，不要包含任何解释性文字或代码块标记。";

    private static final List<Map<String, Object>> ZEN_GATE_TOOLS = buildZenGateTools();

    private final LlmModelRegistry registry;
    private final ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    /** 守护取消监控线程：客户端断开 SSE 时及时关闭阻塞中的上游 InputStream，立即唤醒 readLine() 释放线程 */
    private static final ScheduledExecutorService STREAM_CANCEL_WATCHER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "llm-stream-cancel-watcher");
                t.setDaemon(true);
                return t;
            });

    private static ScheduledFuture<?> watchCancel(InputStream stream, BooleanSupplier cancelled) {
        if (stream == null || cancelled == null) return null;
        return STREAM_CANCEL_WATCHER.scheduleAtFixedRate(() -> {
            try {
                if (cancelled.getAsBoolean()) {
                    stream.close();
                }
            } catch (Exception ignored) {
            }
        }, 200, 200, TimeUnit.MILLISECONDS);
    }

    /** 简单文本/JSON 对话（沿模型池降级链依次尝试） */
    public String chat(List<Map<String, Object>> messages, boolean jsonMode, double temperature, int maxTokens) {
        List<AiModel> models = registry.enabled();
        if (models.isEmpty()) {
            throw new LlmException("无可用模型：模型池为空，或全部未启用 / 未填写 API Key");
        }
        List<String> errors = new ArrayList<>();
        for (AiModel m : models) {
            try {
                String text = dispatchSimple(m, messages, jsonMode, temperature, maxTokens);
                registry.record(m, true, "");
                return text;
            } catch (Exception e) {
                String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
                errors.add(m.getName() + "(" + m.getModelId() + ") " + msg);
                registry.record(m, false, msg);
            }
        }
        throw new LlmException("降级链全部失败 -> " + String.join(" | ", errors));
    }

    /** 单轮对话（可选 Function Calling；不支持工具的模型自动降级为纯文本回复） */
    public LlmTurn chatTurn(List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                            double temperature, int maxTokens) {
        List<AiModel> models = registry.enabled();
        if (models.isEmpty()) {
            throw new LlmException("无可用模型：模型池为空，或全部未启用 / 未填写 API Key");
        }
        List<String> errors = new ArrayList<>();
        for (AiModel m : models) {
            try {
                LlmTurn turn = dispatchTurn(m, messages, tools, temperature, maxTokens);
                registry.record(m, true, "");
                return turn;
            } catch (Exception e) {
                String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
                errors.add(m.getName() + "(" + m.getModelId() + ") " + msg);
                registry.record(m, false, msg);
            }
        }
        throw new LlmException("降级链全部失败 -> " + String.join(" | ", errors));
    }

    /**
     * 单轮真流式对话（沿模型池优先级降级）：
     * <ul>
     *   <li>OpenAI 兼容渠道：原生 {@code stream: true}，文本增量实时回调 {@code onDelta}，工具调用按 index 聚合分片后返回；</li>
     *   <li>Zen 渠道：原生 SSE 逐块回调 {@code onDelta}；</li>
     *   <li>Ollama 渠道：纯文本轮走原生 NDJSON 流式，工具轮走兼容非流式并在纯文本回复时推送；</li>
     *   <li><strong>首 token 降级边界</strong>：在尚未吐出任何有效 token 前失败可无缝切下一模型；
     *       一旦已向客户端推送过部分 token 后中途断流，抛出 {@link StreamInterruptedException}，绝不拼脏文本；</li>
     *   <li>当 {@code cancelled} 返回 true（客户端提前关闭页面）时立即中止读取并抛出 {@link StreamCancelledException}。</li>
     * </ul>
     */
    public LlmTurn chatTurnStream(List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                  double temperature, int maxTokens,
                                  Consumer<String> onDelta, BooleanSupplier cancelled) {
        BooleanSupplier cancelCheck = cancelled == null ? () -> false : cancelled;
        if (cancelCheck.getAsBoolean()) {
            throw new StreamCancelledException();
        }
        List<AiModel> models = registry.enabled();
        if (models.isEmpty()) {
            throw new LlmException("无可用模型：模型池为空，或全部未启用 / 未填写 API Key");
        }
        List<String> errors = new ArrayList<>();
        for (AiModel m : models) {
            if (cancelCheck.getAsBoolean()) {
                throw new StreamCancelledException();
            }
            AtomicBoolean emittedAny = new AtomicBoolean(false);
            Consumer<String> guardedDelta = chunk -> {
                if (chunk == null || chunk.isEmpty()) return;
                if (cancelCheck.getAsBoolean()) {
                    throw new StreamCancelledException();
                }
                emittedAny.set(true);
                if (onDelta != null) onDelta.accept(chunk);
            };
            try {
                LlmTurn turn = dispatchTurnStream(m, messages, tools, temperature, maxTokens, guardedDelta, cancelCheck);
                registry.record(m, true, "");
                return turn;
            } catch (StreamCancelledException ex) {
                throw ex;
            } catch (Exception e) {
                String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
                errors.add(m.getName() + "(" + m.getModelId() + ") " + msg);
                registry.record(m, false, msg);
                if (emittedAny.get()) {
                    // 首 token 已发出后中途失败：禁止切备用模型重头再吐造成拼接错乱，交由上层终止并不脏落库
                    throw new StreamInterruptedException("流式输出中途中断: " + msg, e);
                }
            }
        }
        throw new LlmException("降级链全部失败 -> " + String.join(" | ", errors));
    }

    /** 管理端连通性测试（不写库、不影响运行态冷却统计） */
    public Map<String, Object> testModel(AiModel model) {
        Map<String, Object> out = new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
        String provider = LlmModelRegistry.normalizeProvider(model.getProvider());
        if (model.getModelId() == null || model.getModelId().isBlank()) {
            out.put("ok", false);
            out.put("latencyMs", 0L);
            out.put("message", "模型标识为空");
            return out;
        }
        if ("openai".equals(provider) && (model.getApiKey() == null || model.getApiKey().isBlank())) {
            out.put("ok", false);
            out.put("latencyMs", 0L);
            out.put("message", "未填写 API Key");
            return out;
        }
        try {
            List<Map<String, Object>> msgs = List.of(Map.of("role", "user", "content", "只回复两个字：正常"));
            String text = dispatchSimple(model, msgs, false, 0.1, 60);
            String clean = text == null ? "" : text.trim();
            if (clean.length() > 60) clean = clean.substring(0, 60);
            out.put("ok", true);
            out.put("latencyMs", System.currentTimeMillis() - t0);
            out.put("message", "连通正常，模型返回：" + (clean.isEmpty() ? "(空)" : clean));
        } catch (Exception e) {
            String target = model.getBaseUrl() != null && !model.getBaseUrl().isBlank()
                    ? model.getBaseUrl()
                    : ("zen".equals(provider) ? "opencode.ai/zen" : "(未填地址)");
            String msg = "[" + provider + "] -> " + target + " : " + e.getClass().getSimpleName() + ": " + e.getMessage();
            if (msg.length() > 300) msg = msg.substring(0, 300);
            out.put("ok", false);
            out.put("latencyMs", System.currentTimeMillis() - t0);
            out.put("message", msg);
        }
        return out;
    }

    /** 拉取某服务商当前可用模型目录（供管理端下拉选择） */
    public Map<String, Object> fetchCatalog(String providerRaw, String baseUrl, String apiKey) {
        String provider = LlmModelRegistry.normalizeProvider(providerRaw == null ? "zen" : providerRaw);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", provider);
        try {
            List<Map<String, Object>> models = switch (provider) {
                case "zen" -> fetchZenModels();
                case "ollama" -> fetchOllamaModels(baseUrl == null || baseUrl.isBlank()
                        ? registry.defaultOllamaBaseUrl() : baseUrl);
                default -> fetchOpenAiModels(baseUrl, apiKey);
            };
            out.put("ok", true);
            out.put("models", models);
            out.put("message", "");
        } catch (Exception e) {
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (msg.length() > 300) msg = msg.substring(0, 300);
            out.put("ok", false);
            out.put("models", List.of());
            out.put("message", msg);
        }
        return out;
    }

    /* ================= 分发 ================= */

    private String dispatchSimple(AiModel m, List<Map<String, Object>> messages,
                                  boolean jsonMode, double temperature, int maxTokens) throws Exception {
        String provider = LlmModelRegistry.normalizeProvider(m.getProvider());
        return switch (provider) {
            case "zen" -> zenChat(m, stripToolMessages(messages), jsonMode, temperature, maxTokens);
            case "ollama" -> ollamaChatSimple(m, stripToolMessages(messages), jsonMode, temperature, maxTokens);
            default -> openAiChatSimple(m, messages, jsonMode, temperature, maxTokens);
        };
    }

    private LlmTurn dispatchTurn(AiModel m, List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                 double temperature, int maxTokens) throws Exception {
        String provider = LlmModelRegistry.normalizeProvider(m.getProvider());
        return switch (provider) {
            case "zen" -> new LlmTurn(
                    zenChat(m, stripToolMessages(messages), false, temperature, maxTokens),
                    List.of(), false);
            case "ollama" -> ollamaChatTurn(m, messages, tools, temperature, maxTokens);
            default -> openAiChatTurn(m, messages, tools, temperature, maxTokens);
        };
    }

    private LlmTurn dispatchTurnStream(AiModel m, List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                       double temperature, int maxTokens,
                                       Consumer<String> onDelta, BooleanSupplier cancelled) throws Exception {
        String provider = LlmModelRegistry.normalizeProvider(m.getProvider());
        return switch (provider) {
            case "zen" -> new LlmTurn(
                    zenChatStream(m, stripToolMessages(messages), false, temperature, maxTokens, onDelta, cancelled),
                    List.of(), false);
            case "ollama" -> ollamaChatTurnStream(m, messages, tools, temperature, maxTokens, onDelta, cancelled);
            default -> openAiChatTurnStream(m, messages, tools, temperature, maxTokens, onDelta, cancelled);
        };
    }

    /* ================= OpenAI 兼容 ================= */

    private String openAiChatSimple(AiModel m, List<Map<String, Object>> messages,
                                    boolean jsonMode, double temperature, int maxTokens) throws Exception {
        String base = trimSlash(m.getBaseUrl());
        if (base.isEmpty()) throw new IllegalStateException("未配置 API 地址");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", m.getModelId());
        payload.put("messages", messages);
        payload.put("temperature", temperature);
        payload.put("max_tokens", maxTokens);
        payload.put("stream", false);
        if (jsonMode) {
            payload.put("response_format", Map.of("type", "json_object"));
        }

        JsonNode root = postOpenAi(base, m.getApiKey(), payload, timeoutOf(m, 30));
        String content = root.path("choices").path(0).path("message").path("content").asText("");
        if (content.isBlank()) throw new IllegalStateException("模型返回空内容");
        return content.trim();
    }

    private LlmTurn openAiChatTurn(AiModel m, List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                   double temperature, int maxTokens) throws Exception {
        String base = trimSlash(m.getBaseUrl());
        if (base.isEmpty()) throw new IllegalStateException("未配置 API 地址");

        boolean hasTools = tools != null && !tools.isEmpty();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", m.getModelId());
        payload.put("messages", messages);
        payload.put("temperature", temperature);
        payload.put("max_tokens", maxTokens);
        payload.put("stream", false);
        if (hasTools) {
            payload.put("tools", tools);
            payload.put("tool_choice", "auto");
        }

        int timeout = timeoutOf(m, 30);
        int lastStatus = 0;
        for (String path : new String[]{"/chat/completions", "/v1/chat/completions"}) {
            HttpResponse<String> resp = sendJsonPost(base + path, m.getApiKey(), payload, timeout);
            lastStatus = resp.statusCode();
            if (lastStatus == 404) continue;
            // 若该模型/网关不支持 tools 参数返回 400，剥离 tools 重试一次纯文本
            if (lastStatus == 400 && hasTools) {
                Map<String, Object> fallback = new LinkedHashMap<>(payload);
                fallback.remove("tools");
                fallback.remove("tool_choice");
                fallback.put("messages", stripToolMessages(messages));
                HttpResponse<String> r2 = sendJsonPost(base + path, m.getApiKey(), fallback, timeout);
                ensure2xx(r2, base + path);
                JsonNode msg = objectMapper.readTree(r2.body()).path("choices").path(0).path("message");
                return new LlmTurn(msg.path("content").asText("").trim(), List.of(), false);
            }
            ensure2xx(resp, base + path);
            JsonNode msg = objectMapper.readTree(resp.body()).path("choices").path(0).path("message");
            List<ToolCall> calls = parseOpenAiToolCalls(msg.get("tool_calls"));
            String content = msg.path("content").asText("").trim();
            if (content.isEmpty() && calls.isEmpty()) {
                throw new IllegalStateException("模型返回空内容");
            }
            return new LlmTurn(content, calls, hasTools);
        }
        throw new IllegalStateException("两个路径都返回 404，请检查 API 地址：" + base + "（末次 " + lastStatus + "）");
    }

    private JsonNode postOpenAi(String base, String apiKey, Map<String, Object> payload, int timeout) throws Exception {
        int lastStatus = 0;
        for (String path : new String[]{"/chat/completions", "/v1/chat/completions"}) {
            HttpResponse<String> resp = sendJsonPost(base + path, apiKey, payload, timeout);
            lastStatus = resp.statusCode();
            if (lastStatus == 404) continue;
            ensure2xx(resp, base + path);
            return objectMapper.readTree(resp.body());
        }
        throw new IllegalStateException("两个路径都返回 404，请检查 API 地址：" + base + "（末次 " + lastStatus + "）");
    }

    private LlmTurn openAiChatTurnStream(AiModel m, List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                         double temperature, int maxTokens,
                                         Consumer<String> onDelta, BooleanSupplier cancelled) throws Exception {
        String base = trimSlash(m.getBaseUrl());
        if (base.isEmpty()) throw new IllegalStateException("未配置 API 地址");

        boolean hasTools = tools != null && !tools.isEmpty();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", m.getModelId());
        payload.put("messages", messages);
        payload.put("temperature", temperature);
        payload.put("max_tokens", maxTokens);
        payload.put("stream", true);
        if (hasTools) {
            payload.put("tools", tools);
            payload.put("tool_choice", "auto");
        }

        int timeout = timeoutOf(m, 60);
        int lastStatus = 0;
        for (String path : new String[]{"/chat/completions", "/v1/chat/completions"}) {
            HttpResponse<InputStream> resp = sendJsonPostStream(base + path, m.getApiKey(), payload, timeout);
            lastStatus = resp.statusCode();
            if (lastStatus == 404) {
                try { resp.body().close(); } catch (Exception ignored) {}
                continue;
            }
            if (lastStatus == 400 && hasTools) {
                try { resp.body().close(); } catch (Exception ignored) {}
                Map<String, Object> fallback = new LinkedHashMap<>(payload);
                fallback.remove("tools");
                fallback.remove("tool_choice");
                fallback.put("messages", stripToolMessages(messages));
                HttpResponse<InputStream> r2 = sendJsonPostStream(base + path, m.getApiKey(), fallback, timeout);
                return consumeOpenAiSseStream(r2, base + path, false, onDelta, cancelled);
            }
            return consumeOpenAiSseStream(resp, base + path, hasTools, onDelta, cancelled);
        }
        throw new IllegalStateException("两个路径都返回 404，请检查 API 地址：" + base + "（末次 " + lastStatus + "）");
    }

    private LlmTurn consumeOpenAiSseStream(HttpResponse<InputStream> resp, String url, boolean hasTools,
                                           Consumer<String> onDelta, BooleanSupplier cancelled) throws Exception {
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            String err = "";
            try (InputStream in = resp.body()) {
                err = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            throw new IllegalStateException("HTTP " + resp.statusCode() + " (" + url + ") " + abbreviate(err, 200));
        }

        StringBuilder contentBuf = new StringBuilder();
        Map<Integer, ToolCallAcc> toolAccMap = new TreeMap<>();
        InputStream stream = resp.body();
        ScheduledFuture<?> watcher = watchCancel(stream, cancelled);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (cancelled.getAsBoolean()) {
                    throw new StreamCancelledException();
                }
                String trimmed = line.trim();
                if (!trimmed.startsWith("data:")) continue;
                String data = trimmed.substring(5).trim();
                if (data.isEmpty()) continue;
                if ("[DONE]".equals(data)) break;
                JsonNode chunk;
                try {
                    chunk = objectMapper.readTree(data);
                } catch (Exception ignored) {
                    continue;
                }
                if (chunk.hasNonNull("error")) {
                    throw new IllegalStateException("上游流式错误: " + abbreviate(chunk.get("error").toString(), 200));
                }
                JsonNode choices = chunk.path("choices");
                if (!choices.isArray() || choices.isEmpty()) continue;
                JsonNode delta = choices.get(0).path("delta");

                JsonNode tcArr = delta.get("tool_calls");
                if (tcArr != null && tcArr.isArray()) {
                    for (JsonNode tc : tcArr) {
                        int idx = tc.path("index").asInt(toolAccMap.size());
                        ToolCallAcc acc = toolAccMap.computeIfAbsent(idx, k -> new ToolCallAcc());
                        String id = tc.path("id").asText("");
                        if (!id.isEmpty()) acc.id = id;
                        JsonNode fn = tc.path("function");
                        String name = fn.path("name").asText("");
                        if (!name.isEmpty()) acc.name.append(name);
                        String argPiece = fn.path("arguments").asText("");
                        if (!argPiece.isEmpty()) acc.arguments.append(argPiece);
                    }
                }

                String piece = delta.path("content").asText("");
                if (!piece.isEmpty()) {
                    contentBuf.append(piece);
                    // 仅当本轮未进入工具调用分片时才实时推给前端打字机
                    if (toolAccMap.isEmpty()) {
                        onDelta.accept(piece);
                    }
                }
            }
        } catch (IOException io) {
            if (cancelled.getAsBoolean()) {
                throw new StreamCancelledException();
            }
            throw io;
        } finally {
            if (watcher != null) watcher.cancel(false);
        }

        List<ToolCall> calls = new ArrayList<>();
        for (ToolCallAcc acc : toolAccMap.values()) {
            String name = acc.name.toString().trim();
            if (name.isEmpty()) continue;
            String id = (acc.id == null || acc.id.isBlank()) ? ("call_" + UUID.randomUUID().toString().substring(0, 8)) : acc.id;
            String rawArgs = acc.arguments.toString();
            Map<String, Object> parsedArgs = new LinkedHashMap<>();
            if (!rawArgs.isBlank()) {
                try {
                    parsedArgs = objectMapper.readValue(rawArgs, new TypeReference<>() {});
                } catch (Exception ignored) {
                }
            }
            calls.add(new ToolCall(id, name, parsedArgs, rawArgs.isBlank() ? "{}" : rawArgs));
        }

        String text = contentBuf.toString().trim();
        if (text.isEmpty() && calls.isEmpty()) {
            throw new IllegalStateException("模型流式返回空内容");
        }
        return new LlmTurn(text, calls, hasTools);
    }

    private HttpResponse<InputStream> sendJsonPostStream(String url, String apiKey,
                                                         Map<String, Object> payload, int timeoutSec) throws Exception {
        String json = objectMapper.writeValueAsString(payload);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(Math.max(10, timeoutSec)))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (apiKey != null && !apiKey.isBlank()) {
            b.header("Authorization", "Bearer " + apiKey.trim());
        }
        return httpClient.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    /* ================= OpenCode Zen 免费模型（SSE 流式） ================= */

    private String zenChat(AiModel m, List<Map<String, Object>> messages,
                           boolean jsonMode, double temperature, int maxTokens) throws Exception {
        return zenChatStream(m, messages, jsonMode, temperature, maxTokens, null, () -> false);
    }

    private String zenChatStream(AiModel m, List<Map<String, Object>> messages,
                                 boolean jsonMode, double temperature, int maxTokens,
                                 Consumer<String> onDelta, BooleanSupplier cancelled) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", m.getModelId());
        body.put("messages", withJsonHint(messages, jsonMode));
        body.put("temperature", temperature);
        body.put("max_tokens", Math.max(maxTokens * 6, 800));
        body.put("stream", true);
        body.put("tools", ZEN_GATE_TOOLS);

        String json = objectMapper.writeValueAsString(body);
        HttpRequest req = HttpRequest.newBuilder(URI.create(ZEN_UPSTREAM))
                .timeout(Duration.ofSeconds(timeoutOf(m, 60)))
                .header("Content-Type", "application/json")
                .header("User-Agent", ZEN_UA)
                .header("x-opencode-session", newZenSession())
                .header("Authorization", "Bearer public")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();

        HttpResponse<InputStream> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            String err;
            try (InputStream errIn = resp.body()) {
                err = new String(errIn.readAllBytes(), StandardCharsets.UTF_8);
            }
            throw new IllegalStateException("HTTP " + resp.statusCode() + " " + abbreviate(err, 200));
        }

        StringBuilder sb = new StringBuilder();
        InputStream stream = resp.body();
        ScheduledFuture<?> watcher = watchCancel(stream, cancelled);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new StreamCancelledException();
                }
                String trimmed = line.trim();
                if (!trimmed.startsWith("data:")) continue;
                String data = trimmed.substring(5).trim();
                if ("[DONE]".equals(data)) break;
                try {
                    JsonNode chunk = objectMapper.readTree(data);
                    for (JsonNode ch : chunk.path("choices")) {
                        String delta = ch.path("delta").path("content").asText("");
                        if (!delta.isEmpty()) {
                            sb.append(delta);
                            if (onDelta != null) onDelta.accept(delta);
                        }
                    }
                } catch (StreamCancelledException ex) {
                    throw ex;
                } catch (Exception ignored) {
                }
            }
        } catch (IOException io) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new StreamCancelledException();
            }
            throw io;
        } finally {
            if (watcher != null) watcher.cancel(false);
        }
        String text = sb.toString().trim();
        if (text.isEmpty()) {
            throw new IllegalStateException("模型返回空内容（可能被思考过程耗尽 token 预算）");
        }
        return text;
    }

    /* ================= 本地 Ollama ================= */

    private String ollamaChatSimple(AiModel m, List<Map<String, Object>> messages,
                                    boolean jsonMode, double temperature, int maxTokens) throws Exception {
        String base = trimSlash(m.getBaseUrl() == null || m.getBaseUrl().isBlank()
                ? registry.defaultOllamaBaseUrl() : m.getBaseUrl());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", m.getModelId());
        payload.put("messages", withJsonHint(messages, jsonMode));
        payload.put("stream", false);
        payload.put("options", Map.of(
                "temperature", temperature,
                "num_predict", Math.max(maxTokens * 6, 1024)
        ));

        HttpResponse<String> resp = sendJsonPost(base + "/api/chat", null, payload, timeoutOf(m, 30));
        ensure2xx(resp, base + "/api/chat");
        JsonNode root = objectMapper.readTree(resp.body());
        if (root.hasNonNull("error") && !root.get("error").asText("").isBlank()) {
            throw new IllegalStateException(abbreviate(root.get("error").asText(), 200));
        }
        JsonNode msg = root.path("message");
        String text = msg.path("content").asText("").trim();
        if (text.isEmpty()) {
            boolean hasThinking = msg.hasNonNull("thinking") && !msg.get("thinking").asText("").isBlank();
            throw new IllegalStateException("模型返回空内容" + (hasThinking ? "（思考过程占满了输出预算）" : ""));
        }
        return text;
    }

    private LlmTurn ollamaChatTurn(AiModel m, List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                   double temperature, int maxTokens) throws Exception {
        String base = trimSlash(m.getBaseUrl() == null || m.getBaseUrl().isBlank()
                ? registry.defaultOllamaBaseUrl() : m.getBaseUrl());
        boolean hasTools = tools != null && !tools.isEmpty();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", m.getModelId());
        payload.put("messages", messages);
        payload.put("stream", false);
        payload.put("options", Map.of(
                "temperature", temperature,
                "num_predict", Math.max(maxTokens * 6, 1024)
        ));
        if (hasTools) {
            payload.put("tools", tools);
        }

        HttpResponse<String> resp = sendJsonPost(base + "/api/chat", null, payload, timeoutOf(m, 30));
        if (resp.statusCode() == 400 && hasTools) {
            String text = ollamaChatSimple(m, stripToolMessages(messages), false, temperature, maxTokens);
            return new LlmTurn(text, List.of(), false);
        }
        ensure2xx(resp, base + "/api/chat");
        JsonNode root = objectMapper.readTree(resp.body());
        if (root.hasNonNull("error") && !root.get("error").asText("").isBlank()) {
            throw new IllegalStateException(abbreviate(root.get("error").asText(), 200));
        }
        JsonNode msg = root.path("message");
        List<ToolCall> calls = parseOpenAiToolCalls(msg.get("tool_calls"));
        String text = msg.path("content").asText("").trim();
        if (text.isEmpty() && calls.isEmpty()) {
            boolean hasThinking = msg.hasNonNull("thinking") && !msg.get("thinking").asText("").isBlank();
            throw new IllegalStateException("模型返回空内容" + (hasThinking ? "（思考过程占满了输出预算）" : ""));
        }
        return new LlmTurn(text, calls, hasTools);
    }

    private LlmTurn ollamaChatTurnStream(AiModel m, List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                         double temperature, int maxTokens,
                                         Consumer<String> onDelta, BooleanSupplier cancelled) throws Exception {
        boolean hasTools = tools != null && !tools.isEmpty();
        if (hasTools) {
            // Ollama 部分本地模型在 stream+tools 下格式不稳定，工具决策轮保持非流式，若直接产出文本则推送给前端
            LlmTurn turn = ollamaChatTurn(m, messages, tools, temperature, maxTokens);
            if ((turn.toolCalls() == null || turn.toolCalls().isEmpty())
                    && turn.content() != null && !turn.content().isEmpty() && onDelta != null) {
                onDelta.accept(turn.content());
            }
            return turn;
        }
        String base = trimSlash(m.getBaseUrl() == null || m.getBaseUrl().isBlank()
                ? registry.defaultOllamaBaseUrl() : m.getBaseUrl());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", m.getModelId());
        payload.put("messages", stripToolMessages(messages));
        payload.put("stream", true);
        payload.put("options", Map.of(
                "temperature", temperature,
                "num_predict", Math.max(maxTokens * 6, 1024)
        ));

        HttpResponse<InputStream> resp = sendJsonPostStream(base + "/api/chat", null, payload, timeoutOf(m, 60));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            String err = "";
            try (InputStream in = resp.body()) {
                err = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            throw new IllegalStateException("HTTP " + resp.statusCode() + " (" + base + "/api/chat) " + abbreviate(err, 200));
        }

        StringBuilder sb = new StringBuilder();
        InputStream stream = resp.body();
        ScheduledFuture<?> watcher = watchCancel(stream, cancelled);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (cancelled.getAsBoolean()) throw new StreamCancelledException();
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                JsonNode root = objectMapper.readTree(trimmed);
                if (root.hasNonNull("error") && !root.get("error").asText("").isBlank()) {
                    throw new IllegalStateException(abbreviate(root.get("error").asText(), 200));
                }
                String piece = root.path("message").path("content").asText("");
                if (!piece.isEmpty()) {
                    sb.append(piece);
                    if (onDelta != null) onDelta.accept(piece);
                }
                if (root.path("done").asBoolean(false)) break;
            }
        } catch (IOException io) {
            if (cancelled.getAsBoolean()) {
                throw new StreamCancelledException();
            }
            throw io;
        } finally {
            if (watcher != null) watcher.cancel(false);
        }
        String text = sb.toString().trim();
        if (text.isEmpty()) {
            throw new IllegalStateException("模型流式返回空内容");
        }
        return new LlmTurn(text, List.of(), false);
    }

    /* ================= 模型目录拉取 ================= */

    private List<Map<String, Object>> fetchZenModels() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(ZEN_MODELS_URL))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", ZEN_UA)
                .header("x-opencode-session", newZenSession())
                .GET()
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        ensure2xx(resp, ZEN_MODELS_URL);
        JsonNode data = objectMapper.readTree(resp.body()).path("data");
        List<Map<String, Object>> items = new ArrayList<>();
        for (JsonNode n : data) {
            String id = n.path("id").asText("");
            if (id.isBlank()) continue;
            boolean free = id.endsWith("-free") || ZEN_FREE_WHITELIST.contains(id);
            items.add(Map.of("id", id, "free", free));
        }
        items.sort(Comparator
                .comparing((Map<String, Object> m) -> !Boolean.TRUE.equals(m.get("free")))
                .thenComparing(m -> String.valueOf(m.get("id"))));
        return items;
    }

    private List<Map<String, Object>> fetchOpenAiModels(String baseUrl, String apiKey) throws Exception {
        String base = trimSlash(baseUrl);
        if (base.isEmpty()) throw new IllegalArgumentException("请先填写 API 地址");
        Exception last = null;
        for (String path : new String[]{"/models", "/v1/models"}) {
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                        .timeout(Duration.ofSeconds(20))
                        .GET();
                if (apiKey != null && !apiKey.isBlank()) {
                    b.header("Authorization", "Bearer " + apiKey.trim());
                }
                HttpResponse<String> resp = httpClient.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                ensure2xx(resp, base + path);
                JsonNode data = objectMapper.readTree(resp.body()).path("data");
                List<Map<String, Object>> items = new ArrayList<>();
                for (JsonNode n : data) {
                    String id = n.path("id").asText("");
                    if (!id.isBlank()) items.add(Map.of("id", id, "free", false));
                }
                return items;
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new IllegalStateException("未能获取模型列表");
    }

    private List<Map<String, Object>> fetchOllamaModels(String baseUrl) throws Exception {
        String url = trimSlash(baseUrl) + "/api/tags";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        ensure2xx(resp, url);
        JsonNode data = objectMapper.readTree(resp.body()).path("models");
        List<Map<String, Object>> items = new ArrayList<>();
        for (JsonNode n : data) {
            String name = n.path("name").asText("");
            if (!name.isBlank()) items.add(Map.of("id", name, "free", true));
        }
        return items;
    }

    /* ================= JSON 与工具解析辅助 ================= */

    /** 容错解析模型返回的 JSON（自动剥离 ```json 代码块与多余解释文字） */
    public JsonNode parseJson(String text) {
        String s = text == null ? "" : text.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl != -1) s = s.substring(nl + 1);
            s = s.trim();
            if (s.endsWith("```")) s = s.substring(0, s.length() - 3).trim();
        }
        try {
            return objectMapper.readTree(s);
        } catch (Exception ignored) {
        }
        for (char[] pair : new char[][]{{'[', ']'}, {'{', '}'}}) {
            int i = s.indexOf(pair[0]);
            int j = s.lastIndexOf(pair[1]);
            if (i != -1 && j > i) {
                try {
                    return objectMapper.readTree(s.substring(i, j + 1));
                } catch (Exception ignored) {
                }
            }
        }
        throw new IllegalArgumentException("模型返回的不是合法 JSON：" + abbreviate(s, 120));
    }

    private List<ToolCall> parseOpenAiToolCalls(JsonNode rawCalls) {
        if (rawCalls == null || !rawCalls.isArray() || rawCalls.isEmpty()) return List.of();
        List<ToolCall> out = new ArrayList<>();
        int idx = 0;
        for (JsonNode tc : rawCalls) {
            JsonNode fn = tc.path("function");
            String name = fn.path("name").asText("");
            if (name.isBlank()) continue;
            String id = tc.path("id").asText("call_" + idx++);
            JsonNode argsNode = fn.get("arguments");
            Map<String, Object> parsed = new LinkedHashMap<>();
            String rawArgs = "{}";
            if (argsNode != null) {
                if (argsNode.isObject()) {
                    parsed = objectMapper.convertValue(argsNode, new TypeReference<>() {});
                    try {
                        rawArgs = objectMapper.writeValueAsString(parsed);
                    } catch (Exception ignored) {
                    }
                } else if (argsNode.isTextual()) {
                    rawArgs = argsNode.asText("{}");
                    try {
                        JsonNode inner = objectMapper.readTree(rawArgs);
                        if (inner.isObject()) {
                            parsed = objectMapper.convertValue(inner, new TypeReference<>() {});
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            out.add(new ToolCall(id, name, parsed, rawArgs));
        }
        return out;
    }

    private HttpResponse<String> sendJsonPost(String url, String apiKey, Map<String, Object> payload, int timeoutSec)
            throws Exception {
        String body = objectMapper.writeValueAsString(payload);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSec))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (apiKey != null && !apiKey.isBlank()) {
            b.header("Authorization", "Bearer " + apiKey.trim());
        }
        return httpClient.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void ensure2xx(HttpResponse<String> resp, String url) {
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + resp.statusCode() + " (" + url + "): " + abbreviate(resp.body(), 200));
        }
    }

    private static List<Map<String, Object>> withJsonHint(List<Map<String, Object>> messages, boolean jsonMode) {
        if (!jsonMode) return messages;
        List<Map<String, Object>> out = new ArrayList<>(messages.size() + 1);
        boolean appended = false;
        for (Map<String, Object> msg : messages) {
            if (!appended && "system".equals(msg.get("role"))) {
                Map<String, Object> copy = new LinkedHashMap<>(msg);
                copy.put("content", String.valueOf(msg.getOrDefault("content", "")) + "\n" + JSON_HINT);
                out.add(copy);
                appended = true;
            } else {
                out.add(msg);
            }
        }
        if (!appended) {
            out.add(0, Map.of("role", "system", "content", JSON_HINT));
        }
        return out;
    }

    private static List<Map<String, Object>> stripToolMessages(List<Map<String, Object>> messages) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> msg : messages) {
            Object role = msg.get("role");
            if ("tool".equals(role)) continue;
            String content = msg.get("content") == null ? "" : String.valueOf(msg.get("content"));
            if ("assistant".equals(role) && content.isBlank() && msg.containsKey("tool_calls")) continue;
            out.add(Map.of("role", role == null ? "user" : role, "content", content));
        }
        return out;
    }

    private static List<Map<String, Object>> buildZenGateTools() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (String n : new String[]{"bash", "glob", "grep", "read"}) {
            list.add(Map.of(
                    "type", "function",
                    "function", Map.of(
                            "name", n,
                            "description", n,
                            "parameters", Map.of(
                                    "type", "object",
                                    "properties", Map.of("p", Map.of("type", "string")),
                                    "required", List.of("p")
                            )
                    )
            ));
        }
        return List.copyOf(list);
    }

    private static String newZenSession() {
        return "ses_" + UUID.randomUUID().toString().replace("-", "").substring(0, 26);
    }

    private static int timeoutOf(AiModel m, int fallback) {
        return m.getTimeout() != null && m.getTimeout() > 0 ? m.getTimeout() : fallback;
    }

    private static String trimSlash(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("/+$", "");
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        String clean = s.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }

    private static final class ToolCallAcc {
        String id;
        final StringBuilder name = new StringBuilder();
        final StringBuilder arguments = new StringBuilder();
    }

    public record ToolCall(String id, String name, Map<String, Object> arguments, String rawArguments) {}

    public record LlmTurn(String content, List<ToolCall> toolCalls, boolean supportsTools) {}

    public static class LlmException extends RuntimeException {
        public LlmException(String message) {
            super(message);
        }
    }

    /** 客户端提前断开 SSE 连接时主动中止上游流读取 */
    public static class StreamCancelledException extends RuntimeException {
        public StreamCancelledException() {
            super("client disconnected");
        }
    }

    /** 首 token 已向前端吐出后中途断流，禁止切备用模型重吐，由上层优雅结束且不脏落库 */
    public static class StreamInterruptedException extends RuntimeException {
        public StreamInterruptedException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
