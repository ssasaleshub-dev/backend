package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadFollowUpService;
import com.salescrm.service.dto.LeadFollowUpDTO;
import com.salescrm.service.util.LeadIdCrypto;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class LeadFollowUpResourceTest {

    private final LeadFollowUpService service = mock(LeadFollowUpService.class);
    private final LeadAccessService access = mock(LeadAccessService.class);
    private final LeadFollowUpResource resource = new LeadFollowUpResource(service, access);

    @Test
    void savesAndAnswersWithAllFollowUps() {
        var change = List.of(new LeadFollowUpDTO(2, LocalDate.of(2026, 12, 26), LocalTime.of(10, 0), "Asked to call back", false));
        when(access.checkLeadAccess(958L)).thenReturn(Mono.empty());
        when(access.currentScope()).thenReturn(Mono.just(new LeadAccessScope("ravi1", Set.of())));
        when(service.save(958L, change, "ravi1")).thenReturn(Mono.empty());
        when(service.findByLead(958L)).thenReturn(Flux.fromIterable(change));
        assertThat(resource.save("958", change).block()).isEqualTo(change);
    }

    @Test
    void someoneWithoutThisLeadCanNeitherReadNorSave() {
        when(access.checkLeadAccess(958L)).thenReturn(Mono.error(new AccessDeniedException("no")));
        assertThatThrownBy(() -> resource.get("958").block()).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> resource.save("958", List.of()).block()).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }

    @Test
    void onlyThoseWhoSeeAllLeadsGetAllFollowUpsAndNeverTheDatabaseId() {
        var list = List.of(new LeadFollowUpDTO(1, null, null, "Will join in May", false));
        when(service.findAll()).thenReturn(Mono.just(Map.of(958L, list)));
        when(access.requireSeesAllLeads()).thenReturn(Mono.error(new AccessDeniedException("no")));
        assertThatThrownBy(() -> resource.getAll().block()).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);

        when(access.requireSeesAllLeads()).thenReturn(Mono.empty());
        assertThat(resource.getAll().block()).isEqualTo(Map.of(LeadIdCrypto.encrypt(958L), list)).doesNotContainKey("958");
    }

    @Test
    void onlyThoseWhoSeeAllLeadsGetTheNextActivitiesAndNeverTheDatabaseId() {
        var next = new LeadFollowUpService.NextActivity(LocalDate.of(2026, 12, 29), LocalTime.of(15, 0), "Call back", "Ravi");
        when(service.nextActivities()).thenReturn(Mono.just(Map.of(958L, next)));
        when(access.requireSeesAllLeads()).thenReturn(Mono.error(new AccessDeniedException("no")));
        assertThatThrownBy(() -> resource.getNextActivities().block()).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);

        when(access.requireSeesAllLeads()).thenReturn(Mono.empty());
        assertThat(resource.getNextActivities().block()).isEqualTo(Map.of(LeadIdCrypto.encrypt(958L), next)).doesNotContainKey("958");
    }

    @Test
    void refusesWrongNumbersAndTooLongFeedback() {
        for (var bad : List.of(
            new LeadFollowUpDTO(0, null, null, "x", false),
            new LeadFollowUpDTO(7, null, null, "x", false),
            new LeadFollowUpDTO(1, null, null, "x".repeat(LeadFollowUpService.MAX_FEEDBACK + 1), false)
        )) assertThatThrownBy(() -> resource.save("958", List.of(bad)).block()).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(service, access);
    }
}
