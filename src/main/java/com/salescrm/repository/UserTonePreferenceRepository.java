package com.salescrm.repository;

import com.salescrm.domain.UserTonePreference;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface UserTonePreferenceRepository extends ReactiveCrudRepository<UserTonePreference, String> {
}
