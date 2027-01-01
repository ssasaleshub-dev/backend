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
 * Writes call recordings down in Tamil with our own program (folder call-text), which runs in a container beside the CRM.
 * The CRM works the same without it: it is used while it answers, and starting or stopping the container switches it on or off.
 */
@Component
public class OwnCallTextClient {

    private static final Logger LOG = LoggerFactory.getLogger(OwnCallTextClient.class);
    /** A little more than the program gives itself for one recording */
    private static final Duration LONGEST = Duration.ofMinutes(62);

    /** Measuring only takes some seconds */
    private static final Duration LONGEST_WAVE = Duration.ofMinutes(3);

    /** It is there, but did not do this recording. */
    public static class Refused extends IllegalStateException {

        private static final long serialVersionUID = 1L;
        private final int status;

        Refused(int status) {
            super("Our own call text program answered " + status);
            this.status = status;
        }

        /** It is at work on another recording. */
        public boolean isBusy() {
            return status == 503;
        }

        /** The file itself: trying again does not help. */
        public boolean isForGood() {
            return status == 422;
        }
    }

    private final WebClient web;
    private final boolean wanted;
    private volatile boolean up;
    private volatile boolean measures;

    public OwnCallTextClient(@Value("${application.call-text.url:}") String url, WebClient.Builder builder) {
        this.wanted = !url.isBlank();
        this.web = builder.clone().baseUrl(url.trim()).codecs(c -> c.defaultCodecs().maxInMemorySize(4 * 1024 * 1024)).build();
    }

    /** Whether it answered when last asked. */
    public boolean isUp() {
        return up;
    }

    /** Whether it can also measure how loud a recording is; the first version could not. */
    public boolean canMeasure() {
        return up && measures;
    }

    /** Asks whether it is there. Never fails. */
    public Mono<Boolean> check() {
        if (!wanted) return Mono.just(false);
        return web
            .get()
            .uri("/health")
            .exchangeToMono(answer -> {
                if (!answer.statusCode().is2xxSuccessful()) return answer.releaseBody().thenReturn(false);
                return answer
                    .bodyToMono(JsonNode.class)
                    .doOnNext(can -> measures = can.path("wave").asBoolean())
                    .thenReturn(true);
            })
            .timeout(Duration.ofSeconds(3))
            .onErrorReturn(false)
            .doOnNext(now -> {
                if (now != up) LOG.info("Our own call text program {}", now ? "is there" : "does not answer");
                up = now;
            });
    }

    /**
     * What was said, in Tamil, one line per sentence. Blank when no speech was found.
     * Takes some minutes for a long call; only waits, nothing here is busy meanwhile.
     */
    public Mono<String> write(String recordingUrl) {
        return ask("/text", recordingUrl, LONGEST).map(json -> json.path("tamil").asText("").trim());
    }

    /** How loud the recording is, a sign for every tenth of a second from 0 (silence) to z. */
    public Mono<String> wave(String recordingUrl) {
        return ask("/wave", recordingUrl, LONGEST_WAVE).map(json -> json.path("wave").asText(""));
    }

    private Mono<JsonNode> ask(String job, String recordingUrl, Duration longest) {
        return web
            .post()
            .uri(job)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("url", recordingUrl))
            .exchangeToMono(answer -> {
                int status = answer.statusCode().value();
                if (status == 200) return answer.bodyToMono(JsonNode.class);
                return answer.releaseBody().then(Mono.error(new Refused(status)));
            })
            .timeout(longest);
    }
}
