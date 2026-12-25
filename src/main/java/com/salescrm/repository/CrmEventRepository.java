package com.salescrm.repository;

import com.salescrm.domain.CrmEvent;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Repository
public interface CrmEventRepository extends ReactiveCrudRepository<CrmEvent, UUID> {

    Flux<CrmEvent> findAllByUserIdOrderByEventDateAscEventTimeAsc(String userId);

    Flux<CrmEvent> findAllByOrderByEventDateAscEventTimeAsc();

    Flux<CrmEvent> findAllByCandidateId(Long candidateId);

    Flux<CrmEvent> findAllByCandidateIdIn(java.util.Collection<Long> candidateIds);

    @Query("SELECT * FROM crm_events_reminders WHERE is_completed = false AND notification_sent = false AND event_date <= :date")
    Flux<CrmEvent> findPendingReminders(LocalDate date);

    /** Returns 1 only for the one caller that gets to send this reminder. */
    @Modifying
    @Query("UPDATE crm_events_reminders SET notification_sent = true WHERE id = :id AND notification_sent = false AND is_completed = false")
    Mono<Integer> claimForDispatch(UUID id);
}
