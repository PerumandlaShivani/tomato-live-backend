package com.tomatolive.support;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomatolive.config.AppProperties;
import com.tomatolive.support.GroundedOrderFacts.DelayClassification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

@Component
public class OpenAiSupportClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiSupportClient.class);
    private static final int MAX_TOOL_ROUNDS = 4;

    private static final String SYSTEM_PROMPT = """
            You are Tomato Live's order support assistant.
            Rules:
            - ALWAYS call the provided tools before stating order status, timestamps, offers, rider details, location, or ETA.
            - NEVER invent, guess, or hallucinate statuses, rider names, coordinates, ETAs, or timestamps.
            - If a tool reports data is unavailable or unassigned, state that explicitly.
            - Be concise, factual, and mention the exact order status and ops delay classification provided in the context.
            """;

    private final String apiKey;
    private final String model;
    private final String completionsUrl;
    private final ObjectMapper objectMapper;
    private final SupportToolService toolService;
    private final HttpClient httpClient;

    public OpenAiSupportClient(
            AppProperties appProperties,
            @Value("${app.openai.model:gpt-4o-mini}") String model,
            @Value("${app.openai.url:https://api.openai.com/v1/chat/completions}") String completionsUrl,
            ObjectMapper objectMapper,
            SupportToolService toolService
    ) {
        String key = appProperties.openai() != null ? appProperties.openai().apiKey() : null;
        this.apiKey = key != null ? key.trim() : "";
        this.model = model != null && !model.isBlank() ? model.trim() : "gpt-4o-mini";
        this.completionsUrl = completionsUrl != null && !completionsUrl.isBlank()
                ? completionsUrl.trim()
                : "https://api.openai.com/v1/chat/completions";
        this.objectMapper = objectMapper;
        this.toolService = toolService;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public record OpenAiAnswer(String content, List<String> toolsUsed) {
    }

    public boolean isConfigured() {
        return !apiKey.isBlank();
    }

    public Optional<OpenAiAnswer> ask(
            String orderId,
            String question,
            DelayClassification delayClassification
    ) {
        if (!isConfigured()) {
            return Optional.empty();
        }

        try {
            ArrayNode messages = objectMapper.createArrayNode();
            messages.addObject()
                    .put("role", "system")
                    .put("content", SYSTEM_PROMPT
                            + "\nComputed ops delay_reason: " + delayClassification.reason()
                            + " (" + delayClassification.explanation() + ")");
            messages.addObject()
                    .put("role", "user")
                    .put("content", "Order ID: " + orderId + "\nQuestion: " + question);

            ArrayNode tools = buildToolDefinitions();
            Set<String> toolsUsed = new LinkedHashSet<>();

            for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
                ObjectNode payload = objectMapper.createObjectNode();
                payload.put("model", model);
                payload.put("temperature", 0);
                payload.set("messages", messages);
                payload.set("tools", tools);
                payload.put("tool_choice", round == 0 ? "required" : "auto");

                JsonNode responseNode = sendRequest(payload);
                if (responseNode == null) {
                    return Optional.empty();
                }

                JsonNode message = responseNode.path("choices").path(0).path("message");
                if (message.isMissingNode() || message.isNull()) {
                    log.warn("OpenAI response missing choices[0].message");
                    return Optional.empty();
                }

                JsonNode toolCalls = message.path("tool_calls");
                if (toolCalls.isArray() && !toolCalls.isEmpty()) {
                    messages.add(message);
                    for (JsonNode toolCall : toolCalls) {
                        String callId = toolCall.path("id").asText("");
                        String toolName = toolCall.path("function").path("name").asText("");
                        String toolResultJson = executeScopedTool(toolName, orderId, toolsUsed);
                        messages.addObject()
                                .put("role", "tool")
                                .put("tool_call_id", callId)
                                .put("content", toolResultJson);
                    }
                    continue;
                }

                String content = message.path("content").asText("").trim();
                if (!content.isEmpty()) {
                    return Optional.of(new OpenAiAnswer(content, new ArrayList<>(toolsUsed)));
                }
                log.warn("OpenAI returned empty assistant content");
                return Optional.empty();
            }

            log.warn("OpenAI exceeded max tool-calling rounds ({}) for order {}", MAX_TOOL_ROUNDS, orderId);
            return Optional.empty();
        } catch (Exception ex) {
            log.warn("OpenAI tool-calling request failed for order {}, falling back to deterministic answer: {}",
                    orderId, ex.getMessage());
            return Optional.empty();
        }
    }

    private String executeScopedTool(String toolName, String orderId, Set<String> toolsUsed) {
        try {
            Object result = toolService.invokeTool(toolName, orderId);
            toolsUsed.add(toolName);
            return objectMapper.writeValueAsString(result);
        } catch (Exception ex) {
            log.warn("Failed executing support tool {} for order {}: {}", toolName, orderId, ex.getMessage());
            ObjectNode errorNode = objectMapper.createObjectNode();
            errorNode.put("error", ex.getMessage() != null ? ex.getMessage() : "tool_error");
            return errorNode.toString();
        }
    }

    private JsonNode sendRequest(ObjectNode payload) throws Exception {
        String body = objectMapper.writeValueAsString(payload);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(completionsUrl))
                .timeout(Duration.ofSeconds(25))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            log.warn("OpenAI API returned HTTP {}: {}", response.statusCode(), truncate(response.body(), 300));
            return null;
        }
        return objectMapper.readTree(response.body());
    }

    private ArrayNode buildToolDefinitions() {
        ArrayNode tools = objectMapper.createArrayNode();
        tools.add(buildFunctionTool(
                SupportToolService.TOOL_ORDER_DETAILS,
                "Fetch real order state, payment info, items, dropoff location, and timestamps for the order."
        ));
        tools.add(buildFunctionTool(
                SupportToolService.TOOL_DISPATCH_OFFERS,
                "Fetch all dispatch delivery offers (pending, accepted, rejected, expired) and expiry timestamps for the order."
        ));
        tools.add(buildFunctionTool(
                SupportToolService.TOOL_RIDER_DETAILS,
                "Fetch assigned rider details (display name, capacity) and live Redis online status and GPS coordinates."
        ));
        tools.add(buildFunctionTool(
                SupportToolService.TOOL_LIVE_ETA,
                "Compute the live ETA in seconds and distance in kilometers for the order using real coordinates."
        ));
        return tools;
    }

    private ObjectNode buildFunctionTool(String name, String description) {
        ObjectNode tool = objectMapper.createObjectNode();
        tool.put("type", "function");
        ObjectNode fn = tool.putObject("function");
        fn.put("name", name);
        fn.put("description", description);
        ObjectNode params = fn.putObject("parameters");
        params.put("type", "object");
        ObjectNode props = params.putObject("properties");
        props.putObject("order_id")
                .put("type", "string")
                .put("description", "The order ID to inspect.");
        params.putArray("required").add("order_id");
        return tool;
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen) + "...";
    }
}
