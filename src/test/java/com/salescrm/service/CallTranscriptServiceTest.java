package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.salescrm.service.client.GroqClient;
import com.salescrm.service.client.OwnCallTextClient;
import org.junit.jupiter.api.Test;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.ReactiveTransactionManager;
import reactor.core.publisher.Mono;

class CallTranscriptServiceTest {

    @Test
    void withoutAKeyNothingHappensAlsoWhenOurOwnProgramIsThere() {
        DatabaseClient db = mock(DatabaseClient.class);
        OwnCallTextClient own = mock(OwnCallTextClient.class);
        when(own.check()).thenReturn(Mono.just(true));
        when(own.isUp()).thenReturn(true);
        CallTranscriptService service = new CallTranscriptService(
            db,
            mock(GroqClient.class),
            own,
            mock(PrivateFileLinks.class),
            mock(CallWaveService.class),
            mock(ReactiveTransactionManager.class)
        );

        service.run();
        service.run();

        assertThat(service.ask(1L, 2L).block()).isEqualTo("OFF");
        verifyNoInteractions(db);
    }
}
