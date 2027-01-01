package com.salescrm.service.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayDeque;
import java.util.Queue;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

class OwnCallTextClientTest {

    private final Queue<Mono<ClientResponse>> answers = new ArrayDeque<>();

    private OwnCallTextClient client(String url) {
        return new OwnCallTextClient(url, WebClient.builder().exchangeFunction(request -> answers.remove()));
    }

    private static Mono<ClientResponse> says(HttpStatus status, String json) {
        return Mono.just(ClientResponse.create(status).header("Content-Type", "application/json").body(json).build());
    }

    @Test
    void knowsWhetherTheProgramIsThere() {
        OwnCallTextClient own = client("http://call-text:8000");
        assertThat(own.isUp()).isFalse();
        answers.add(says(HttpStatus.OK, "{}"));
        assertThat(own.check().block()).isTrue();
        assertThat(own.isUp()).isTrue();
        answers.add(Mono.error(new java.net.UnknownHostException("call-text")));
        assertThat(own.check().block()).isFalse();
        assertThat(own.isUp()).isFalse();
    }

    @Test
    void measuresOnlyWhenTheProgramSaysItCan() {
        OwnCallTextClient own = client("http://call-text:8000");
        answers.add(says(HttpStatus.OK, "{}"));
        own.check().block();
        assertThat(own.canMeasure()).isFalse();
        answers.add(says(HttpStatus.OK, "{\"wave\":true}"));
        own.check().block();
        assertThat(own.canMeasure()).isTrue();
        answers.add(says(HttpStatus.OK, "{\"wave\":\"00az\"}"));
        assertThat(own.wave("https://a/b.m4a").block()).isEqualTo("00az");
        answers.add(says(HttpStatus.SERVICE_UNAVAILABLE, "{}"));
        assertThatThrownBy(() -> own.wave("https://a/b.m4a").block()).isInstanceOfSatisfying(OwnCallTextClient.Refused.class, e ->
            assertThat(e.isBusy()).isTrue()
        );
        answers.add(Mono.error(new java.net.UnknownHostException("call-text")));
        own.check().block();
        assertThat(own.canMeasure()).isFalse();
    }

    @Test
    void isNeverAskedWithoutAnAddress() {
        assertThat(client(" ").check().block()).isFalse();
    }

    @Test
    void readsWhatWasSaidAndReportsProblems() {
        OwnCallTextClient own = client("http://call-text:8000");
        answers.add(says(HttpStatus.OK, "{\"tamil\":\"வணக்கம்\\nசரி\"}"));
        assertThat(own.write("https://a/b.m4a").block()).isEqualTo("வணக்கம்\nசரி");
        answers.add(says(HttpStatus.OK, "{\"tamil\":\"\"}"));
        assertThat(own.write("https://a/b.m4a").block()).isEmpty();
        answers.add(says(HttpStatus.UNPROCESSABLE_ENTITY, "{\"problem\":\"gone\"}"));
        assertThatThrownBy(() -> own.write("https://a/b.m4a").block()).hasMessage("Our own call text program answered 422");
    }
}
