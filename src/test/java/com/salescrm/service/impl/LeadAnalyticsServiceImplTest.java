package com.salescrm.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.salescrm.service.dto.CrmAnalyticsDTO;
import com.salescrm.service.impl.LeadAnalyticsServiceImpl.Count;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LeadAnalyticsServiceImplTest {

    @Test
    void addsUpLabelsThatDifferOnlyInWriting() {
        CrmAnalyticsDTO dto = LeadAnalyticsServiceImpl.toDto(
            List.of(
                new Count("leads", null, 9),
                new Count("status", "CREATED", 9),
                new Count("location", "Chennai", 2),
                new Count("location", " chennai ", 3),
                new Count("location", " ", 4),
                new Count("payment", "", 5),
                new Count("payment", "unpaid", 1),
                new Count("payment", "PAID", 3)
            )
        );

        assertThat(dto.getTotalLeads()).isEqualTo(9);
        assertThat(dto.getLeadsByStatus()).isEqualTo(Map.of("CREATED", 9L));
        assertThat(dto.getLeadsByLocation()).isEqualTo(Map.of("chennai", 5L));
        assertThat(dto.getLeadsByPaymentStatus()).isEqualTo(Map.of("UNPAID", 6L, "PAID", 3L));
    }

    @Test
    void marksInTheBudgetFieldAreNotBudgets() {
        CrmAnalyticsDTO dto = LeadAnalyticsServiceImpl.toDto(
            List.of(new Count("budget", "75%", 1), new Count("budget", "8.1 CGPA", 1), new Count("budget", "5-10 lakh", 2))
        );

        assertThat(dto.getLeadsByBudget()).isEqualTo(Map.of("5-10 lakh", 2L));
    }

    @Test
    void nothingVisibleGivesZeros() {
        CrmAnalyticsDTO dto = LeadAnalyticsServiceImpl.toDto(List.of());

        assertThat(dto.getTotalLeads()).isZero();
        assertThat(dto.getLeadsByStatus()).isEmpty();
    }
}
