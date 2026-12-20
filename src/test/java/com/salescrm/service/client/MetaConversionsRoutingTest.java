package com.salescrm.service.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.salescrm.config.MetaCapiProperties;
import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.service.MetaCapiEventService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/** Each lead's stage must reach the Meta account its page belongs to. Nothing here calls Meta. */
class MetaConversionsRoutingTest {

    private final List<String> calls = new ArrayList<>();
    private final MetaCapiEventService log = mock(MetaCapiEventService.class);
    private final MetaCapiProperties properties = new MetaCapiProperties();
    private final MetaCapiProperties.Account second = new MetaCapiProperties.Account();
    private MetaConversionsClient client;

    @BeforeEach
    void setUp() {
        properties.setDatasetId("111");
        properties.setAccessToken("main-token");
        second.setPageIds("900, 901");
        second.setDatasetId("222");
        second.setAccessToken("second-token");
        properties.setAccounts(List.of(second));
        when(log.alreadySent(any(), anyString())).thenReturn(Mono.just(false));
        when(log.record(any(), anyString(), anyString(), anyString())).thenReturn(Mono.just(5L));
        when(log.markSent(anyLong())).thenReturn(Mono.empty());
        when(log.markFailed(anyLong(), anyString())).thenReturn(Mono.empty());
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> {
            calls.add(request.url().getPath() + "?" + request.url().getQuery());
            return Mono.just(ClientResponse.create(HttpStatus.OK).build());
        });
        client = new MetaConversionsClient(properties, builder, log);
    }

    private void send(String pageId) {
        client.sendStageChange(1L, LeadStatus.QUALIFIED, null, "9876543210", null, pageId).block();
    }

    @Test
    void leadFromTheSecondAccountsPageGoesToItsOwnDataset() {
        send("901");
        assertThat(calls).containsExactly("/v27.0/222/events?access_token=second-token");
        verify(log).record(eq(1L), eq("Qualified"), anyString(), eq("222"));
    }

    @Test
    void otherPagesAndLeadsWithoutAPageGoToTheMainDataset() {
        send("555");
        send(null);
        assertThat(calls).hasSize(2).allMatch(c -> c.equals("/v27.0/111/events?access_token=main-token"));
    }

    @Test
    void halfFilledAccountIsIgnored() {
        second.setAccessToken("");
        send("900");
        assertThat(calls).containsExactly("/v27.0/111/events?access_token=main-token");
        assertThat(properties.targets()).hasSize(1);
    }

    @Test
    void secondAccountWorksAloneAndMainLeadsAreNotSentToIt() {
        properties.setAccessToken("");
        assertThat(properties.isEnabled()).isTrue();
        send("555");
        assertThat(calls).isEmpty();
        send("900");
        assertThat(calls).hasSize(1);
    }

    @Test
    void retryGoesToTheSameDatasetAsTheFirstTime() {
        client.resend(5L, "{}", "222").block();
        client.resend(6L, "{}", null).block();
        assertThat(calls).containsExactly("/v27.0/222/events?access_token=second-token", "/v27.0/111/events?access_token=main-token");
        client.resend(7L, "{}", "333").block();
        assertThat(calls).hasSize(2);
        verify(log).markFailed(eq(7L), contains("not set up"));
    }
}
