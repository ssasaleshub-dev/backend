package com.salescrm.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.salescrm.service.MarketingTeamService;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

class MarketingAccessFilterTest {

    private final MarketingTeamService team = mock(MarketingTeamService.class);
    private final MarketingAccessFilter filter = new MarketingAccessFilter(team);

    @BeforeEach
    void setUp() {
        when(team.isMarketing(anyString())).thenAnswer(i -> Mono.just("maya".equals(i.getArgument(0))));
    }

    /** How many times the request went on to the server: 1, or 0 when it was refused. */
    private int passes(String login, String path) {
        AtomicInteger passed = new AtomicInteger();
        WebFilterChain chain = exchange -> Mono.fromRunnable(passed::incrementAndGet);
        Mono<Void> run = filter.filter(MockServerWebExchange.from(MockServerHttpRequest.get(path)), chain);
        if (login != null) {
            run = run.contextWrite(ReactiveSecurityContextHolder.withAuthentication(new TestingAuthenticationToken(login, "x", "ROLE_USER")));
        }
        try {
            run.block();
            assertThat(passed).hasPositiveValue();
        } catch (AccessDeniedException refused) {
            assertThat(passed).hasValue(0);
        }
        return passed.get();
    }

    @Test
    void theMarketingTeamReachesOnlyItsOwnAccount() {
        for (String path : new String[] {
            "/api/leads/detailed",
            "/api/leads",
            "/api/customers/5",
            "/api/campaigns",
            "/api/events",
            "/api/messages",
            "/api/users",
            "/api/notifications",
            "/api/accounts",
            "/services/anything",
        }) {
            assertThat(passes("maya", path)).as(path).isZero();
        }
        for (String path : new String[] { "/api/account", "/api/account/change-password", "/api/user-settings/appearance", "/api/user-activity" }) {
            assertThat(passes("maya", path)).as(path).isEqualTo(1);
        }
    }

    @Test
    void everybodyElseGoesOnExactlyOnce() {
        assertThat(passes("ravi", "/api/leads/detailed")).isEqualTo(1);
        assertThat(passes(null, "/api/webhooks/facebook")).isEqualTo(1);
        assertThat(passes("boss", "/api/admin/users")).isEqualTo(1);
    }
}
