package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadOverviewService;
import com.salescrm.service.dto.LeadDetailedDTO;
import com.salescrm.service.util.LeadIdCrypto;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

class LeadOverviewResourceTest {

    private final LeadOverviewService service = mock(LeadOverviewService.class);
    private final LeadAccessService access = mock(LeadAccessService.class);
    private final LeadOverviewResource resource = new LeadOverviewResource(service, access);

    @Test
    void onlyThoseWhoSeeAllLeadsMayLookAtOne() {
        when(access.requireSeesAllLeads()).thenReturn(Mono.error(new AccessDeniedException("no")));
        assertThatThrownBy(() -> resource.get(LeadIdCrypto.encrypt(958L)).block()).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }

    @Test
    void givesTheLeadOrNotFound() {
        var overview = new LeadOverviewService.Overview(new LeadDetailedDTO(), List.of(), List.of(), List.of(), List.of());
        when(access.requireSeesAllLeads()).thenReturn(Mono.empty());
        when(service.find(958L)).thenReturn(Mono.just(overview));
        when(service.find(959L)).thenReturn(Mono.empty());

        assertThat(resource.get(LeadIdCrypto.encrypt(958L)).block()).isSameAs(overview);
        assertThatThrownBy(() -> resource.get(LeadIdCrypto.encrypt(959L)).block()).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> resource.get("wrong").block()).isInstanceOf(ResponseStatusException.class);
    }
}
