package com.salescrm.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.salescrm.service.dto.LeadDetailedDTO;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class LeadOrderTest {

    private static LeadDetailedDTO lead(Long id, String metaTime, String savedTime) {
        LeadDetailedDTO lead = new LeadDetailedDTO();
        lead.setId(id);
        lead.setCreatedTime(metaTime == null ? null : Instant.parse(metaTime));
        lead.setCreatedAt(savedTime == null ? null : Instant.parse(savedTime));
        return lead;
    }

    @Test
    void newestFirstAndAlwaysTheSameOrder() {
        LeadDetailedDTO old = lead(1L, "2026-12-01T00:00:00Z", null);
        LeadDetailedDTO addedByHand = lead(2L, null, "2026-12-03T00:00:00Z");
        LeadDetailedDTO sameTimeA = lead(3L, "2026-12-02T00:00:00Z", null);
        LeadDetailedDTO sameTimeB = lead(4L, "2026-12-02T00:00:00Z", null);
        LeadDetailedDTO noTime = lead(5L, null, null);
        assertThat(Stream.of(noTime, sameTimeA, old, sameTimeB, addedByHand).sorted(LeadDetailedServiceImpl.NEWEST_FIRST))
            .extracting(LeadDetailedDTO::getId)
            .containsExactly(2L, 4L, 3L, 1L, 5L);
    }
}
