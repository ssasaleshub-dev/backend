package com.salescrm.service.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.salescrm.config.GeminiProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

/** Asks Google Gemini a question for the staff help assistant. The API key goes in a header, never in the URL. */
@Component
public class GeminiClient {

    private static final Logger LOG = LoggerFactory.getLogger(GeminiClient.class);

    static final String SYSTEM_PROMPT =
        "You are the help assistant inside SSA Sales Hub CRM, used by staff of an overseas visa and study-abroad consultancy in India. " +
        "Help with: how to use the CRM (leads, stages New Lead, Contacted, Qualified, Counselling Completed, Documents Received, " +
        "Application Started, Admission Confirmed, Visa Success, Lost; Call result; reminders and calendar; board; contacts; attendance), " +
        "and with writing short, polite, professional WhatsApp or call messages to candidates. " +
        "Rules: answer in simple, short English (or Tamil if the user writes Tamil). Use steps when explaining how to do something. " +
        "Never invent customer details, never ask for or repeat phone numbers, passwords or personal data, and never promise visa approval. " +
        "If the question is not about the CRM or talking to candidates, say you can only help with the CRM and candidate messages.";

    private final GeminiProperties properties;
    private final WebClient webClient;

    public GeminiClient(GeminiProperties properties, WebClient.Builder builder) {
        this.properties = properties;
        this.webClient = builder.baseUrl(properties.getBaseUrl()).build();
    }

    /** history: earlier turns as {role: "user"|"model", text: "..."} (oldest first). */
    public Mono<String> ask(String message, List<Map<String, String>> history) {
        if (!properties.isEnabled()) {
            return Mono.error(new IllegalStateException("assistant-disabled"));
        }
        List<Map<String, Object>> contents = new ArrayList<>();
        if (history != null) {
            for (Map<String, String> turn : history) {
                String role = "model".equals(turn.get("role")) ? "model" : "user";
                String text = turn.get("text");
                if (text != null && !text.isBlank()) {
                    contents.add(Map.of("role", role, "parts", List.of(Map.of("text", clip(text, 1500)))));
                }
            }
        }
        contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", clip(message, 1500)))));

        Map<String, Object> body = Map.of(
            "systemInstruction", Map.of("parts", List.of(Map.of("text", SYSTEM_PROMPT))),
            "contents", contents,
            "generationConfig", Map.of("temperature", 0.4, "maxOutputTokens", 700)
        );

        return webClient
            .post()
            .uri("/v1beta/models/{model}:generateContent", properties.getModel())
            .header("x-goog-api-key", properties.getApiKey())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(body)
            .retrieve()
            .bodyToMono(JsonNode.class)
            .timeout(Duration.ofSeconds(30))
            .map(GeminiClient::extractText)
            .onErrorMap(e -> {
                if (e instanceof WebClientResponseException w) {
                    LOG.warn("Gemini request failed: HTTP {}", w.getStatusCode().value());
                } else {
                    LOG.warn("Gemini request failed: {}", e.toString());
                }
                return new IllegalStateException("assistant-failed");
            });
    }

    static String extractText(JsonNode root) {
        JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
        StringBuilder sb = new StringBuilder();
        if (parts.isArray()) {
            for (JsonNode p : parts) {
                if (p.hasNonNull("text")) {
                    sb.append(p.get("text").asText());
                }
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "Sorry, I could not answer that. Please try asking in a different way." : out;
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
