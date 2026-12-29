package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.salescrm.domain.LeadActivity;
import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.repository.LeadActivityRepository;
import com.salescrm.service.dto.LeadActivityDTO;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.r2dbc.core.DatabaseClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class LeadChangeLogServiceTest {

    private final DatabaseClient db = mock(DatabaseClient.class);
    private final LeadActivityService activities = mock(LeadActivityService.class);
    private final LeadActivityRepository repository = mock(LeadActivityRepository.class);
    private final LeadChangeLogService service = new LeadChangeLogService(db, activities, repository);

    private static LeadActivity line(String summary, String field, String user, Instant at) {
        LeadActivity a = new LeadActivity();
        a.setSummary(summary);
        a.setFieldName(field);
        a.setUserName(user);
        a.setCreatedAt(at);
        return a;
    }

    private static LeadActivityDTO page(String field) {
        LeadActivityDTO dto = new LeadActivityDTO();
        dto.setLeadId(5L);
        dto.setFieldName(field);
        dto.setSummary("Pipeline Stage Transition");
        return dto;
    }

    @Test
    void aStageIsNotedInWordsAndOnlyWhenItChanged() {
        when(activities.logActivity(any())).thenReturn(Mono.just(new LeadActivity()));
        service.stageChanged(5L, LeadStatus.CREATED, LeadStatus.CREATED).block();
        verify(activities, never()).logActivity(any());

        service.stageChanged(5L, LeadStatus.CREATED, LeadStatus.PROPOSAL_SENT).block();
        ArgumentCaptor<LeadActivityDTO> saved = ArgumentCaptor.forClass(LeadActivityDTO.class);
        verify(activities).logActivity(saved.capture());
        assertThat(saved.getValue().getDetails()).isEqualTo("New Lead to Documents Received");
        assertThat(saved.getValue().getFieldName()).isEqualTo("status");
    }

    @Test
    void aProblemWithTheHistoryNeverStopsTheChange() {
        when(activities.logActivity(any())).thenReturn(Mono.error(new IllegalStateException("no table")));
        service.stageChanged(5L, LeadStatus.CREATED, LeadStatus.LOST).block();

        when(db.sql(any(String.class))).thenThrow(new IllegalStateException("no database"));
        assertThat(service.track(5L, Mono.just("saved")).block()).isEqualTo("saved");
        assertThatThrownBy(() -> service.track(5L, Mono.error(new IllegalArgumentException("refused"))).block()).hasMessage("refused");
    }

    @Test
    void thePagesOwnLineTakesThePlaceOfTheFreshNoteOnly() {
        Instant now = Instant.now();
        LeadActivity fresh = line(LeadChangeLogService.STAGE_CHANGED, "status", "Mina", now);
        when(repository.save(any())).thenAnswer(i -> Mono.just(i.getArgument(0)));
        when(repository.findAllByLeadIdOrderByCreatedAtDesc(5L)).thenReturn(
            Flux.just(
                line(null, "status", "mina", now),
                line("Lead status changed", "status", "mina", now),
                line(LeadChangeLogService.PERSON_CHANGED, "assignedTo", "mina", now),
                line(LeadChangeLogService.STAGE_CHANGED, "status", "pavi", now),
                fresh,
                line(LeadChangeLogService.STAGE_CHANGED, "status", "mina", now.minusSeconds(300))
            )
        );
        assertThat(service.replaceOwnNote(page("status"), "mina").block()).isSameAs(fresh);
        assertThat(fresh.getSummary()).isEqualTo("Pipeline Stage Transition");

        // Its own line is there now, so a second one is saved as usual; so is a line about anything else
        assertThat(service.replaceOwnNote(page("status"), "mina").block()).isNull();
        assertThat(service.replaceOwnNote(page("notes"), "mina").block()).isNull();
    }
}
