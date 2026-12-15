package com.salescrm.web.rest;

import com.salescrm.config.GeminiProperties;
import com.salescrm.security.SecurityUtils;
import com.salescrm.service.client.GeminiClient;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/** Staff help assistant: answers CRM questions and drafts candidate messages with Gemini. */
@RestController
@RequestMapping("/api/assistant")
public class AssistantResource {

    private final GeminiClient gemini;
    private final GeminiProperties properties;

    /** user login -> (day, questions asked that day). Resets itself when the day changes. */
    private final Map<String, int[]> usage = new ConcurrentHashMap<>();
    private final Map<String, LocalDate> usageDay = new ConcurrentHashMap<>();

    public AssistantResource(GeminiClient gemini, GeminiProperties properties) {
        this.gemini = gemini;
        this.properties = properties;
    }

    @GetMapping("/status")
    public Mono<Map<String, Object>> status() {
        return Mono.just(Map.of("enabled", properties.isEnabled(), "dailyLimit", properties.getDailyLimitPerUser()));
    }

    @PostMapping("/chat")
    public Mono<ResponseEntity<Map<String, Object>>> chat(@RequestBody Map<String, Object> request) {
        Object raw = request.get("message");
        String message = raw == null ? "" : raw.toString().trim();
        if (message.isEmpty()) {
            return Mono.just(ResponseEntity.badRequest().body(Map.of("error", "Type a question first.")));
        }
        if (!properties.isEnabled()) {
            return Mono.just(
                ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "The assistant is not switched on yet."))
            );
        }
        List<Map<String, String>> history = toHistory(request.get("history"));

        return SecurityUtils.getCurrentUserLogin()
            .defaultIfEmpty("anonymous")
            .flatMap(login -> {
                if (!tryUse(login)) {
                    return Mono.just(
                        ResponseEntity
                            .status(HttpStatus.TOO_MANY_REQUESTS)
                            .body(Map.<String, Object>of("error", "Daily question limit reached. Please try again tomorrow."))
                    );
                }
                return gemini
                    .ask(message, history)
                    .map(answer -> ResponseEntity.ok(Map.<String, Object>of("answer", answer)))
                    .onErrorResume(e ->
                        Mono.just(
                            ResponseEntity
                                .status(HttpStatus.BAD_GATEWAY)
                                .body(Map.<String, Object>of("error", "The assistant is busy right now. Please try again in a minute."))
                        )
                    );
            });
    }

    /** Turns a typed request (search, filter, or update) into a command the app carries out itself. Lead data never goes to Gemini. */
    @PostMapping("/command")
    public Mono<ResponseEntity<Map<String, Object>>> command(@RequestBody Map<String, Object> request) {
        Object raw = request.get("text");
        String text = raw == null ? "" : raw.toString().trim();
        if (text.isEmpty()) {
            return Mono.just(ResponseEntity.badRequest().body(Map.of("error", "Type what you want first.")));
        }
        if (!properties.isEnabled()) {
            return Mono.just(
                ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "The assistant is not switched on yet."))
            );
        }
        return SecurityUtils.getCurrentUserLogin()
            .defaultIfEmpty("anonymous")
            .flatMap(login -> {
                if (!tryUse(login)) {
                    return Mono.just(
                        ResponseEntity
                            .status(HttpStatus.TOO_MANY_REQUESTS)
                            .body(Map.<String, Object>of("error", "Daily question limit reached. Please try again tomorrow."))
                    );
                }
                return gemini
                    .askCommand(text)
                    .map(json -> {
                        try {
                            Object parsed = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Object.class);
                            return ResponseEntity.ok(Map.<String, Object>of("command", parsed));
                        } catch (Exception e) {
                            return ResponseEntity
                                .status(HttpStatus.BAD_GATEWAY)
                                .body(Map.<String, Object>of("error", "I could not understand that. Please say it in a different way."));
                        }
                    })
                    .onErrorResume(e ->
                        Mono.just(
                            ResponseEntity
                                .status(HttpStatus.BAD_GATEWAY)
                                .body(Map.<String, Object>of("error", "The assistant is busy right now. Please try again in a minute."))
                        )
                    );
            });
    }

    private synchronized boolean tryUse(String login) {
        LocalDate today = LocalDate.now();
        if (!today.equals(usageDay.get(login))) {
            usageDay.put(login, today);
            usage.put(login, new int[] { 0 });
        }
        int[] n = usage.computeIfAbsent(login, k -> new int[] { 0 });
        if (n[0] >= properties.getDailyLimitPerUser()) {
            return false;
        }
        n[0]++;
        return true;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> toHistory(Object raw) {
        List<Map<String, String>> out = new java.util.ArrayList<>();
        if (raw instanceof List<?> list) {
            int from = Math.max(0, list.size() - 10);
            for (Object o : list.subList(from, list.size())) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, String> turn = new HashMap<>();
                    turn.put("role", String.valueOf(m.get("role")));
                    turn.put("text", String.valueOf(m.get("text")));
                    out.add(turn);
                }
            }
        }
        return out;
    }
}
