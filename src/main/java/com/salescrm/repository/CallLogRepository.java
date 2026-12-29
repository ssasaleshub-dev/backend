package com.salescrm.repository;

import com.salescrm.domain.CallLog;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Spring Data R2DBC repository for {@link CallLog}.
 */
@Repository
public interface CallLogRepository extends ReactiveCrudRepository<CallLog, Long> {
    Flux<CallLog> findByLeadIdOrderByEndedAtDesc(Long leadId);

    Flux<CallLog> findByAgentLoginOrderByEndedAtDesc(String agentLogin);

    Mono<CallLog> findFirstByAgentLoginAndDeviceCallId(String agentLogin, String deviceCallId);

    Flux<CallLog> findByRecordingHash(String recordingHash);

    @Query("SELECT * FROM call_log ORDER BY ended_at DESC LIMIT :limit OFFSET :offset")
    Flux<CallLog> findAllRecent(int limit, int offset);
}
