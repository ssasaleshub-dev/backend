package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.salescrm.service.client.GroqClient;
import org.junit.jupiter.api.Test;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.ReactiveTransactionManager;

class CallTranscriptServiceTest {

    @Test
    void withoutAKeyNothingHappens() {
        DatabaseClient db = mock(DatabaseClient.class);
        CallTranscriptService service = new CallTranscriptService(db, mock(GroqClient.class), mock(ReactiveTransactionManager.class));

        service.run();

        assertThat(service.ask(1L, 2L).block()).isEqualTo("OFF");
        verifyNoInteractions(db);
    }
}
