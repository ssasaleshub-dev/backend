package com.salescrm.repository;

import com.salescrm.domain.UserDeviceToken;
import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Repository
public interface UserDeviceTokenRepository extends ReactiveCrudRepository<UserDeviceToken, Long> {

    Flux<UserDeviceToken> findAllByUserId(String userId);

    Mono<UserDeviceToken> findByToken(String token);

    /** Earlier tokens of the same phone or browser. */
    @Modifying
    @Query("DELETE FROM user_device_tokens WHERE device_id = :deviceId AND token <> :token")
    Mono<Long> deleteReplaced(String deviceId, String token);

    /** Keeps the 10 most recently used devices of a user. */
    @Modifying
    @Query(
        "DELETE FROM user_device_tokens WHERE user_id = :userId AND id NOT IN " +
        "(SELECT id FROM user_device_tokens WHERE user_id = :userId ORDER BY updated_at DESC NULLS LAST, id DESC LIMIT 10)"
    )
    Mono<Long> deleteAllButNewest(String userId);

    @Modifying
    @Query("DELETE FROM user_device_tokens WHERE token = :token")
    Mono<Long> deleteByToken(String token);

    @Modifying
    @Query("DELETE FROM user_device_tokens WHERE user_id = :userId")
    Mono<Long> deleteAllByUserId(String userId);
}
