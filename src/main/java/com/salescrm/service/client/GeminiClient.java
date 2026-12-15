package com.salescrm.service.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.salescrm.config.GeminiProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    static final String COMMAND_PROMPT =
        "You turn a CRM staff member's request into one JSON object. Output ONLY JSON, no other text. " +
        "Schema: {\"intent\": \"search\"|\"update\"|\"help\", " +
        "\"filters\": {\"stages\": [..], \"program\": string|null, \"city\": string|null, \"name\": string|null, \"phone\": string|null, " +
        "\"source\": \"FACEBOOK\"|\"INSTAGRAM\"|null, \"owner\": \"me\"|\"unassigned\"|null, \"createdWithin\": \"today\"|\"7d\"|\"30d\"|null, " +
        "\"notCalled\": boolean|null, \"text\": string|null}, " +
        "\"update\": {\"type\": \"set_stage\"|\"add_note\", \"stage\": string|null, \"note\": string|null}|null, \"answer\": string|null}. " +
        "Stage values: CREATED (New Lead), CONTACTED, QUALIFIED, COUNSELLING_COMPLETED, PROPOSAL_SENT (Documents Received), " +
        "NEGOTIATION (Application Started), CONVERTED (Admission Confirmed), WON (Visa Success), LOST. " +
        "Program values: WORK_VISA, STUDY_VISA, LLB_ADMISSION, MBA_ADMISSION. " +
        "Use intent search to find or list leads, update to change the stage of the matching leads or add a note to them (filters say which leads), " +
        "help for any other question (put a short answer in answer). Words like <PHONE1> are placeholders for phone numbers: copy them as they are. " +
        "Only set the fields the request mentions; leave the rest null. Never invent names or numbers.";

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
        return call(body);
    }

    /** Turns a typed request into a JSON command (nothing but the typed text is sent). */
    public Mono<String> askCommand(String text) {
        if (!properties.isEnabled()) {
            return Mono.error(new IllegalStateException("assistant-disabled"));
        }
        Map<String, Object> body = Map.of(
            "systemInstruction", Map.of("parts", List.of(Map.of("text", COMMAND_PROMPT))),
            "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", clip(text, 600))))),
            "generationConfig", Map.of("temperature", 0.0, "maxOutputTokens", 500, "responseMimeType", "application/json")
        );
        return call(body);
    }

    /** Models tried in order when the first one is busy or not available. */
    private static final List<String> FALLBACK_MODELS =
        List.of("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash", "gemini-2.0-flash-lite");

    private List<String> modelsToTry() {
        Set<String> out = new LinkedHashSet<>();
        for (String m : properties.getModel().split(",")) {
            if (!m.isBlank()) {
                out.add(m.trim());
            }
        }
        out.addAll(FALLBACK_MODELS);
        return new ArrayList<>(out);
    }

    /** Tries each model one after another and uses the first one that answers. */
    private Mono<String> call(Map<String, Object> body) {
        Mono<String> chain = Mono.error(new IllegalStateException("assistant-failed"));
        List<String> models = modelsToTry();
        for (int i = models.size() - 1; i >= 0; i--) {
            Mono<String> next = chain;
            chain = callModel(models.get(i), body).onErrorResume(e -> next);
        }
        return chain;
    }

    private Mono<String> callModel(String model, Map<String, Object> body) {
        return webClient
            .post()
            .uri("/v1beta/models/{model}:generateContent", model)
            .header("x-goog-api-key", properties.getApiKey())
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(body)
            .retrieve()
            .bodyToMono(JsonNode.class)
            .timeout(Duration.ofSeconds(12))
            .map(GeminiClient::extractText)
            .doOnError(e -> {
                if (e instanceof WebClientResponseException w) {
                    LOG.warn("Gemini model {} failed: HTTP {}", model, w.getStatusCode().value());
                } else {
                    LOG.warn("Gemini model {} failed: {}", model, e.toString());
                }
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
