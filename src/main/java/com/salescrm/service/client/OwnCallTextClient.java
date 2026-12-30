package com.salescrm.service.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * Turns call recordings into text with our own program (folder call-text), which runs in a container beside the CRM.
 * The CRM works the same without it: it is used while it answers, and starting or stopping the container switches it on or off.
 */
@Component
public class OwnCallTextClient {

    /** What was said, in Tamil and in English, one line per sentence. Blank when no speech was found. */
    public record Spoken(String tamil, String english) {}

    private static final Logger LOG = LoggerFactory.getLogger(OwnCallTextClient.class);
    /** A little more than the program gives itself for one recording */
    private static final Duration LONGEST = Duration.ofMinutes(62);

    private final WebClient web;
    private final boolean wanted;
    private volatile boolean up;

    public OwnCallTextClient(@Value("${application.call-text.url:}") String url, WebClient.Builder builder) {
        this.wanted = !url.isBlank();
        this.web = builder.clone().baseUrl(url.trim()).codecs(c -> c.defaultCodecs().maxInMemorySize(4 * 1024 * 1024)).build();
    }

    /** Whether it answered when last asked. */
    public boolean isUp() {
        return up;
    }

    /** Asks whether it is there. Never fails. */
    public Mono<Boolean> check() {
        if (!wanted) return Mono.just(false);
        return web
            .get()
            .uri("/health")
            .exchangeToMono(answer -> answer.releaseBody().thenReturn(answer.statusCode().is2xxSuccessful()))
            .timeout(Duration.ofSeconds(3))
            .onErrorReturn(false)
            .doOnNext(now -> {
                if (now != up) LOG.info("Our own call text program {}", now ? "is there" : "does not answer");
                up = now;
            });
    }

    /** Takes some minutes for a long call; only waits, nothing here is busy meanwhile. */
    public Mono<Spoken> write(String recordingUrl) {
        return web
            .post()
            .uri("/text")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("url", recordingUrl))
            .exchangeToMono(answer -> {
                int status = answer.statusCode().value();
                if (status == 200) return answer.bodyToMono(JsonNode.class);
                return answer.releaseBody().then(Mono.error(new IllegalStateException("Our own call text program answered " + status)));
            })
            .timeout(LONGEST)
            .map(json -> new Spoken(json.path("tamil").asText("").trim(), json.path("english").asText("").trim()));
    }
}
