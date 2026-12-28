package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class MarketingTeamServiceTest {

    private final AtomicInteger reads = new AtomicInteger();
    private Mono<Set<String>> inDatabase = Mono.just(Set.of("maya"));
    private final MarketingTeamService team = new MarketingTeamService(null) {
        @Override
        Mono<Set<String>> readLogins() {
            reads.incrementAndGet();
            return inDatabase;
        }
    };

    private boolean marketing(String login) {
        return team.isMarketing(login).block();
    }

    @Test
    void theTeamIsReadOnceAndAgainAfterAUserIsSaved() {
        assertThat(marketing(" Maya ")).isTrue();
        assertThat(marketing("ravi")).isFalse();
        assertThat(marketing(null)).isFalse();
        assertThat(reads).hasValue(1);

        inDatabase = Mono.just(Set.of("ravi"));
        assertThat(marketing("maya")).isTrue();
        team.forget();
        assertThat(marketing("maya")).isFalse();
        assertThat(marketing("ravi")).isTrue();
        assertThat(reads).hasValue(2);
    }

    @Test
    void aDatabaseProblemStopsNobody() {
        inDatabase = Mono.error(new IllegalStateException("down"));
        assertThat(marketing("ravi")).isFalse();
    }
}
