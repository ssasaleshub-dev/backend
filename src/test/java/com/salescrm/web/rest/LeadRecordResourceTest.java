package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadRecordService;
import com.salescrm.service.LeadRecordService.Document;
import com.salescrm.service.LeadRecordService.Email;
import com.salescrm.service.util.LeadIdCrypto;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class LeadRecordResourceTest {

    private static final Instant AT = Instant.parse("2027-01-01T05:00:00Z");
    private static final Document PASSPORT = new Document(
        1L,
        "passport.pdf",
        "Passport / ID",
        "https://files.example/documents/a.pdf",
        AT,
        12L
    );
    private static final Email MAIL = new Email(1L, "office@example.com", "asha@example.com", "Hello", "Text", AT);

    private final LeadRecordService service = mock(LeadRecordService.class);
    private final LeadAccessService access = mock(LeadAccessService.class);
    private final LeadRecordResource resource = new LeadRecordResource(service, access);
    private final String lead = LeadIdCrypto.encrypt(958L);

    private static Document at(String url) {
        return new Document(null, "x", "x", url, AT, null);
    }

    @Test
    void everyChangeAnswersWithTheWholeList() {
        when(access.checkLeadAccess(958L)).thenReturn(Mono.empty());
        when(service.documents(958L)).thenReturn(Flux.just(PASSPORT));
        when(service.emails(958L)).thenReturn(Flux.just(MAIL));
        when(service.addDocuments(958L, List.of(PASSPORT))).thenReturn(Mono.empty());
        when(service.removeDocument(958L, 2L)).thenReturn(Mono.empty());
        when(service.addEmails(958L, List.of(MAIL))).thenReturn(Mono.empty());

        assertThat(resource.getDocuments(lead).block()).containsExactly(PASSPORT);
        assertThat(resource.addDocuments(lead, List.of(PASSPORT)).block()).containsExactly(PASSPORT);
        assertThat(resource.removeDocument(lead, 2L).block()).containsExactly(PASSPORT);
        assertThat(resource.getEmails(lead).block()).containsExactly(MAIL);
        assertThat(resource.addEmails(lead, List.of(MAIL)).block()).containsExactly(MAIL);
    }

    @Test
    void someoneWithoutThisLeadCanDoNothing() {
        when(access.checkLeadAccess(anyLong())).thenReturn(Mono.error(new AccessDeniedException("no")));
        for (Mono<?> call : List.of(
            resource.getDocuments(lead),
            resource.addDocuments(lead, List.of(PASSPORT)),
            resource.removeDocument(lead, 1L),
            resource.getEmails(lead),
            resource.addEmails(lead, List.of(MAIL))
        ))
            assertThatThrownBy(call::block).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }

    @Test
    void takesOnlyWebAddresses() {
        when(access.checkLeadAccess(any())).thenReturn(Mono.empty());
        for (String url : new String[] {
            null,
            "",
            "javascript:alert(1)",
            "data:text/html,x",
            "/etc/passwd",
            "https://files.example/" + "a".repeat(1000),
        }) {
            assertThatThrownBy(() -> resource.addDocuments(lead, List.of(PASSPORT, at(url))).block())
                .as(String.valueOf(url))
                .isInstanceOf(ResponseStatusException.class);
        }
        assertThatThrownBy(() -> resource.addEmails(lead, Collections.nCopies(501, MAIL)).block()).isInstanceOf(
            ResponseStatusException.class
        );
        assertThatThrownBy(() -> resource.getDocuments("wrong").block()).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(service);
    }
}
