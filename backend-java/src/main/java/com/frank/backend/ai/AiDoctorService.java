package com.frank.backend.ai;

import com.frank.backend.auth.AuthContext;
import com.frank.backend.common.BusinessException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AiDoctorService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiDoctorService.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final ObjectMapper objectMapper;
    private final AiDoctorContextBuilder contextBuilder;
    private final HttpClient httpClient;
    private final boolean enabled;
    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final boolean thinkingEnabled;
    private final int thinkingBudget;
    private final int maxOutputTokens;
    private final int maxTurns;
    private final int maxQuestionLength;
    private final int streamTimeoutSeconds;
    private final String systemPrompt;
    private final Set<String> activeStreams = ConcurrentHashMap.newKeySet();

    public AiDoctorService(
            ObjectMapper objectMapper,
            AiDoctorContextBuilder contextBuilder,
            @Value("${adnc.ai.enabled:false}") boolean enabled,
            @Value("${adnc.ai.base-url:}") String baseUrl,
            @Value("${adnc.ai.api-key:}") String apiKey,
            @Value("${adnc.ai.model:qwen3.7-max-2026-06-08}") String model,
            @Value("${adnc.ai.thinking-enabled:true}") boolean thinkingEnabled,
            @Value("${adnc.ai.thinking-budget:4096}") int thinkingBudget,
            @Value("${adnc.ai.max-output-tokens:1600}") int maxOutputTokens,
            @Value("${adnc.ai.max-turns:20}") int maxTurns,
            @Value("${adnc.ai.max-question-length:2000}") int maxQuestionLength,
            @Value("${adnc.ai.stream-timeout-seconds:180}") int streamTimeoutSeconds
    ) throws IOException {
        this.objectMapper = objectMapper;
        this.contextBuilder = contextBuilder;
        this.enabled = enabled;
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
        this.thinkingEnabled = thinkingEnabled;
        this.thinkingBudget = Math.max(1, thinkingBudget);
        this.maxOutputTokens = Math.max(128, maxOutputTokens);
        this.maxTurns = Math.max(1, maxTurns);
        this.maxQuestionLength = Math.max(100, maxQuestionLength);
        this.streamTimeoutSeconds = Math.max(30, streamTimeoutSeconds);
        this.systemPrompt = new ClassPathResource("ai-doctor-system-prompt.txt")
                .getContentAsString(StandardCharsets.UTF_8);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public PreparedChat prepare(long taskId, ChatRequest request) throws Exception {
        ensureConfigured();
        if (request == null) {
            throw new BusinessException("聊天请求不能为空");
        }
        String message = normalizeContent(request.message(), maxQuestionLength, "问题");
        List<ChatMessage> history = normalizeHistory(request.history());
        int completedTurns = history.size() / 2;
        if (completedTurns >= maxTurns) {
            throw new BusinessException("当前预测页面最多允许 " + maxTurns + " 轮 AI 医生对话");
        }
        Map<String, Object> context = contextBuilder.build(taskId);
        String contextJson = objectMapper.writeValueAsString(context);
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(message("system", systemPrompt));
        messages.add(message("system", "<prediction_context>\n" + contextJson + "\n</prediction_context>"));
        history.forEach(item -> messages.add(message(item.role(), item.content())));
        messages.add(message("user", message));
        return new PreparedChat(messages);
    }

    public String acquireStream(long taskId) {
        String key = AuthContext.get().id() + ":" + taskId;
        if (!activeStreams.add(key)) {
            throw new BusinessException(HttpStatus.CONFLICT, "当前预测已有一条 AI 医生回答正在生成");
        }
        return key;
    }

    public void releaseStream(String key) {
        if (key != null) {
            activeStreams.remove(key);
        }
    }

    public void stream(PreparedChat prepared, SseEmitter emitter) {
        boolean completed = false;
        try {
            send(emitter, "status", Map.of("stage", thinkingEnabled ? "thinking" : "answering"));
            HttpRequest request = HttpRequest.newBuilder(chatCompletionsUri())
                    .timeout(Duration.ofSeconds(streamTimeoutSeconds))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody(prepared.messages()), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    String errorBody = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                    throw new IllegalStateException(providerError(response.statusCode(), errorBody));
                }
                completed = forwardProviderStream(body, emitter);
            }
            if (!completed) {
                send(emitter, "done", Map.of("finishReason", "completed"));
            }
            emitter.complete();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            emitter.complete();
        } catch (IOException exception) {
            LOGGER.debug("AI doctor stream closed: {}", exception.getMessage());
            emitter.complete();
        } catch (Exception exception) {
            LOGGER.error("AI doctor request failed", exception);
            sendError(emitter, safeErrorMessage(exception));
        }
    }

    public long emitterTimeoutMillis() {
        return Duration.ofSeconds(streamTimeoutSeconds + 15L).toMillis();
    }

    private boolean forwardProviderStream(InputStream input, SseEmitter emitter) throws IOException {
        boolean answering = false;
        boolean done = false;
        long lastHeartbeatNanos = System.nanoTime();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("AI doctor stream interrupted");
                }
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if (data.isBlank()) {
                    continue;
                }
                if ("[DONE]".equals(data)) {
                    if (!done) {
                        send(emitter, "done", Map.of("finishReason", "stop"));
                        done = true;
                    }
                    break;
                }
                Map<String, Object> payload = objectMapper.readValue(data, MAP_TYPE);
                String providerError = providerError(payload);
                if (providerError != null) {
                    throw new IllegalStateException(providerError);
                }
                Map<String, Object> delta = firstDelta(payload);
                String reasoning = text(delta.get("reasoning_content"));
                long now = System.nanoTime();
                if (!reasoning.isEmpty() && now - lastHeartbeatNanos >= Duration.ofSeconds(1).toNanos()) {
                    send(emitter, "heartbeat", Map.of("stage", "thinking"));
                    lastHeartbeatNanos = now;
                }
                String content = text(delta.get("content"));
                if (!content.isEmpty()) {
                    if (!answering) {
                        send(emitter, "status", Map.of("stage", "answering"));
                        answering = true;
                    }
                    send(emitter, "delta", Map.of("text", content));
                }
                String finishReason = finishReason(payload);
                if (!finishReason.isBlank() && !done) {
                    send(emitter, "done", Map.of("finishReason", finishReason));
                    done = true;
                }
            }
        }
        return done;
    }

    private String requestBody(List<Map<String, Object>> messages) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", true);
        body.put("max_tokens", maxOutputTokens);
        body.put("enable_thinking", thinkingEnabled);
        if (thinkingEnabled) {
            body.put("thinking_budget", thinkingBudget);
            body.put("preserve_thinking", false);
        }
        return objectMapper.writeValueAsString(body);
    }

    private List<ChatMessage> normalizeHistory(List<ChatMessage> rawHistory) {
        List<ChatMessage> raw = rawHistory == null ? List.of() : rawHistory;
        if (raw.size() > maxTurns * 2) {
            throw new BusinessException("对话历史超过允许的最大轮数");
        }
        if (raw.size() % 2 != 0) {
            throw new BusinessException("对话历史必须由完整的用户与 AI 回答组成");
        }
        List<ChatMessage> normalized = new ArrayList<>();
        for (int index = 0; index < raw.size(); index++) {
            ChatMessage item = raw.get(index);
            String expectedRole = index % 2 == 0 ? "user" : "assistant";
            if (item == null || !expectedRole.equals(item.role())) {
                throw new BusinessException("对话历史顺序无效");
            }
            int limit = "user".equals(expectedRole) ? maxQuestionLength : maxOutputTokens * 8;
            normalized.add(new ChatMessage(expectedRole,
                    normalizeContent(item.content(), Math.max(limit, 2000), "对话历史")));
        }
        return normalized;
    }

    private String normalizeContent(String value, int maximumLength, String label) {
        String content = value == null ? "" : value.trim();
        if (content.isBlank()) {
            throw new BusinessException(label + "不能为空");
        }
        if (content.length() > maximumLength) {
            throw new BusinessException(label + "不能超过 " + maximumLength + " 个字符");
        }
        return content;
    }

    private void ensureConfigured() {
        if (!enabled) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI 医生功能尚未启用");
        }
        if (baseUrl.isBlank() || apiKey.isBlank() || model.isBlank()) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI 医生 API 配置不完整");
        }
        try {
            chatCompletionsUri();
        } catch (Exception exception) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "AI 医生 API 地址无效");
        }
    }

    private URI chatCompletionsUri() {
        return URI.create(baseUrl + "/chat/completions");
    }

    private String providerError(int status, String body) {
        try {
            Map<String, Object> payload = objectMapper.readValue(body, MAP_TYPE);
            String error = providerError(payload);
            if (error != null) {
                return "外部模型服务请求失败（" + status + "）：" + error;
            }
        } catch (Exception ignored) {
        }
        return "外部模型服务请求失败（" + status + "）";
    }

    private String providerError(Map<String, Object> payload) {
        Object raw = payload.get("error");
        if (raw instanceof Map<?, ?> error) {
            Object message = error.get("message");
            if (message != null && !String.valueOf(message).isBlank()) {
                return String.valueOf(message);
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> firstDelta(Map<String, Object> payload) {
        Object choicesValue = payload.get("choices");
        if (!(choicesValue instanceof List<?> choices) || choices.isEmpty()) {
            return Map.of();
        }
        Object first = choices.getFirst();
        if (!(first instanceof Map<?, ?> choice)) {
            return Map.of();
        }
        Object delta = choice.get("delta");
        return delta instanceof Map<?, ?> raw ? (Map<String, Object>) raw : Map.of();
    }

    private String finishReason(Map<String, Object> payload) {
        Object choicesValue = payload.get("choices");
        if (!(choicesValue instanceof List<?> choices) || choices.isEmpty()) {
            return "";
        }
        Object first = choices.getFirst();
        if (!(first instanceof Map<?, ?> choice)) {
            return "";
        }
        return text(choice.get("finish_reason"));
    }

    private Map<String, Object> message(String role, String content) {
        return Map.of("role", role, "content", content);
    }

    private void send(SseEmitter emitter, String eventName, Object data) throws IOException {
        emitter.send(SseEmitter.event().name(eventName).data(data));
    }

    private void sendError(SseEmitter emitter, String message) {
        try {
            send(emitter, "error", Map.of("message", message));
            emitter.complete();
        } catch (Exception ignored) {
            emitter.complete();
        }
    }

    private String safeErrorMessage(Exception exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return "AI 医生暂时无法完成回答";
        }
        return message.length() > 300 ? message.substring(0, 300) : message;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String trimTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    public record ChatRequest(String message, List<ChatMessage> history) {
    }

    public record ChatMessage(String role, String content) {
    }

    public record PreparedChat(List<Map<String, Object>> messages) {
    }
}
