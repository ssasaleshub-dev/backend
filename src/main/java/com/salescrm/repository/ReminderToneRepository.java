package com.salescrm.repository;

import com.salescrm.domain.ReminderTone;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Repository
public interface ReminderToneRepository extends ReactiveCrudRepository<ReminderTone, Long> {
    Flux<ReminderTone> findAllByOrderByCreatedAtAsc();

    Mono<ReminderTone> findFirstByIsDefaultTrue();
}
