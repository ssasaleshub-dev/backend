package com.salescrm.service.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

class GroqClientTest {

    private final List<ClientRequest> asked = new ArrayList<>();
    private final Queue<ClientResponse> answers = new ArrayDeque<>();

    private GroqClient client(String key) {
        WebClient.Builder web = WebClient.builder().exchangeFunction(request -> {
            asked.add(request);
            return Mono.just(answers.remove());
        });
        return new GroqClient(key, "http://groq.test/v1", "ta", web);
    }

    private static ClientResponse says(String text) {
        return ClientResponse.create(HttpStatus.OK)
            .header("Content-Type", "application/json")
            .body("{\"choices\":[{\"message\":{\"content\":\"" + text + "\"}}]}")
            .build();
    }

    private static ClientResponse busy(String seconds) {
        return ClientResponse.create(HttpStatus.TOO_MANY_REQUESTS).header("retry-after", seconds).build();
    }

    @Test
    void isOffWithoutAKey() {
        assertThat(client(" ").isOn()).isFalse();
        assertThat(client("k").isOn()).isTrue();
    }

    @Test
    void leavesOutSilenceAndRepeats() throws Exception {
        String json =
            """
            {"segments":[
              {"text":" Hello ","no_speech_prob":0.01,"avg_logprob":-0.2},
              {"text":"Hello","no_speech_prob":0.01,"avg_logprob":-0.2},
              {"text":"Thank you for watching","no_speech_prob":0.9,"avg_logprob":-1.4},
              {"text":"How much is the fee?","no_speech_prob":0.7,"avg_logprob":-0.3}]}""";
        assertThat(GroqClient.spokenLines(new ObjectMapper().readTree(json))).isEqualTo("Hello\nHow much is the fee?");
        assertThat(GroqClient.spokenLines(new ObjectMapper().readTree("{}"))).isEmpty();
    }

    @Test
    void cutsLongCallsBetweenLinesAndLosesNothing() {
        String line = "word ".repeat(40).trim();
        String call = String.join("\n", java.util.Collections.nCopies(40, line));
        List<String> parts = GroqClient.parts(call, 2500);
        assertThat(parts).hasSizeGreaterThan(2).allMatch(p -> p.length() <= 2500);
        assertThat(String.join("\n", parts)).isEqualTo(call);
        assertThat(String.join("", GroqClient.parts("x".repeat(6000), 2500))).hasSize(6000);
        assertThat(GroqClient.parts("  ", 2500)).isEmpty();
    }

    @Test
    void waitsForTheMinuteLimitAndGoesOn() {
        answers.add(busy("0.2"));
        answers.add(says("Hello"));
        assertThat(client("k").toEnglish("வணக்கம்").block(Duration.ofSeconds(10))).isEqualTo("Hello");
        assertThat(asked).hasSize(2);
        assertThat(asked.get(0).headers().getFirst("Authorization")).isEqualTo("Bearer k");
    }

    @Test
    void aSummaryIsAFewPlainPoints() {
        answers.add(says("- **Client** has a BE.\\n2. Salary is 1.5 lakhs.\\n\\n1.5 years in Chennai."));
        assertThat(client("k").summarize("Hello").block()).isEqualTo("Client has a BE.\nSalary is 1.5 lakhs.\n1.5 years in Chennai.");
        assertThat(asked).hasSize(1);
        assertThat(GroqClient.points("a\nb\nc\nd\ne\nf")).isEqualTo("a\nb\nc\nd\ne");
    }

    @Test
    void aVeryLongCallIsSummarizedInPartsAndThenAsOne() {
        answers.add(says("First part"));
        answers.add(busy("0.2"));
        answers.add(says("Second part"));
        answers.add(says("Both parts"));
        assertThat(client("k").summarize("word ".repeat(4000)).block(Duration.ofSeconds(10))).isEqualTo("Both parts");
        assertThat(asked).hasSize(4);
    }

    @Test
    void theDayLimitAndAWrongKeyAreForLater() {
        answers.add(busy("864"));
        assertThatThrownBy(() -> client("k").toEnglish("a").block())
            .isInstanceOfSatisfying(GroqClient.NotNow.class, e -> assertThat(e.getWait()).isEqualTo(Duration.ofSeconds(864)));
        answers.add(ClientResponse.create(HttpStatus.UNAUTHORIZED).body("key k is wrong").build());
        assertThatThrownBy(() -> client("k").toEnglish("a").block())
            .isInstanceOfSatisfying(GroqClient.NotNow.class, e -> assertThat(e.getWait()).isEqualTo(Duration.ofHours(1)))
            .hasMessage("Groq answered 401");
        answers.add(says(""));
        assertThatThrownBy(() -> client("k").toEnglish("a").block()).isInstanceOf(IllegalStateException.class);
    }
}
