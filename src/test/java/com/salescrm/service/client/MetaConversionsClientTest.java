package com.salescrm.service.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.salescrm.domain.enumeration.LeadStatus;
import org.junit.jupiter.api.Test;

class MetaConversionsClientTest {

    @Test
    void stageNamesMatchWhatTheClientApproved() {
        assertThat(MetaConversionsClient.eventName(LeadStatus.CREATED)).isEqualTo("Lead");
        assertThat(MetaConversionsClient.eventName(LeadStatus.QUALIFIED)).isEqualTo("Qualified");
        assertThat(MetaConversionsClient.eventName(LeadStatus.COUNSELLING_COMPLETED)).isEqualTo("Counselling Completed");
        assertThat(MetaConversionsClient.eventName(LeadStatus.PROPOSAL_SENT)).isEqualTo("Documents Received");
        assertThat(MetaConversionsClient.eventName(LeadStatus.NEGOTIATION)).isEqualTo("Application Started");
        assertThat(MetaConversionsClient.eventName(LeadStatus.CONVERTED)).isEqualTo("Admission Confirmed");
        assertThat(MetaConversionsClient.eventName(LeadStatus.WON)).isEqualTo("Visa Success");
    }

    @Test
    void contactDetailsAreNormalisedAndHashedTheWayMetaAsks() {
        assertThat(MetaConversionsClient.normalizePhone("98765 43210")).isEqualTo("919876543210");
        assertThat(MetaConversionsClient.normalizePhone("+91 98765-43210")).isEqualTo("919876543210");
        assertThat(MetaConversionsClient.normalizePhone("abc")).isNull();
        // SHA-256 of "test@example.com"
        assertThat(MetaConversionsClient.hash("test@example.com")).isEqualTo("973dfe463ec85785f5f95af5ba3906eedb2d931c24e69824a89ea65dba4e813b");
    }
}
