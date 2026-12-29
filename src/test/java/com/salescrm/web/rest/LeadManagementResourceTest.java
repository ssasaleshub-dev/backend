package com.salescrm.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.salescrm.domain.enumeration.LeadQuality;
import com.salescrm.domain.enumeration.LeadSource;
import com.salescrm.domain.enumeration.PlatformType;
import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.service.LeadChangeLogService;
import com.salescrm.service.LeadDetailedService;
import com.salescrm.service.dto.LeadDetailedDTO;
import com.salescrm.service.dto.LeadQualityUpdateDTO;
import com.salescrm.service.dto.LeadStatusUpdateDTO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class LeadManagementResourceTest {

    @Mock
    private LeadDetailedService leadDetailedService;

    @Mock
    private LeadChangeLogService changeLog;

    private LeadManagementResource leadManagementResource;

    @BeforeEach
    void setUp() {
        leadManagementResource = new LeadManagementResource(leadDetailedService, changeLog);
        // Runs the update as it is
        lenient().when(changeLog.track(anyLong(), any())).thenAnswer(i -> i.getArgument(1));
    }

    private static LeadDetailedDTO contact(Long id, String phone, String email) {
        LeadDetailedDTO lead = new LeadDetailedDTO();
        lead.setId(id);
        lead.setPhoneNumber(phone);
        lead.setEmail(email);
        return lead;
    }

    @Test
    void duplicatesShareThePhoneOrTheEmail() {
        when(leadDetailedService.findDetailedById(1L)).thenReturn(Mono.just(contact(1L, "+91 98765 43210", "A@mail.com")));
        when(leadDetailedService.findAllDetailed(null)).thenReturn(
            reactor.core.publisher.Flux.just(
                contact(1L, "+91 98765 43210", "A@mail.com"),
                contact(2L, "9876543210", null),
                contact(3L, "9000000000", "a@mail.com "),
                contact(4L, "9000000001", ""),
                contact(5L, null, null)
            )
        );
        assertThat(leadManagementResource.getDuplicates("1").block().getBody()).extracting(LeadDetailedDTO::getId).containsExactly(2L, 3L);

        when(leadDetailedService.findDetailedById(9L)).thenReturn(Mono.empty()); // not allowed or not there
        assertThat(leadManagementResource.getDuplicates("9").block().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void personalDetailsAreCheckedAndShown() {
        com.salescrm.service.dto.LeadPersonalDTO good = new com.salescrm.service.dto.LeadPersonalDTO("Mrs", "4 Main Road", "Salem");
        assertThat(good.problem()).isNull();
        assertThat(new com.salescrm.service.dto.LeadPersonalDTO("", null, null).problem()).isNull();
        assertThat(new com.salescrm.service.dto.LeadPersonalDTO(null, "x".repeat(501), null).problem()).isNotNull();
        org.junit.jupiter.api.Assertions.assertThrows(
            org.springframework.web.server.ResponseStatusException.class,
            () -> leadManagementResource.updateLeadPersonal("958", new com.salescrm.service.dto.LeadPersonalDTO("Moon", null, null)).block()
        );

        LeadDetailedDTO lead = new LeadDetailedDTO();
        lead.setPersonal(good);
        when(leadDetailedService.updatePersonal(958L, good)).thenReturn(Mono.just(lead));
        LeadDetailedDTO saved = leadManagementResource.updateLeadPersonal("958", good).block().getBody();
        assertThat(saved.getSalutation() + "/" + saved.getAddress() + "/" + saved.getDistrict()).isEqualTo("Mrs/4 Main Road/Salem");
    }

    @Test
    void sourceIsReadAndWrittenTheWayTheAppShowsIt() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        Class<com.salescrm.service.dto.LeadSourceUpdateDTO> type = com.salescrm.service.dto.LeadSourceUpdateDTO.class;
        assertThat(json.readValue("{\"source\":\"Direct Walk-in\"}", type).source()).isEqualTo(LeadSource.WALK_IN);
        assertThat(json.readValue("{\"source\":null}", type).source()).isNull();
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> json.readValue("{\"source\":\"Moon\"}", type));

        assertThat(LeadSource.ofPlatform(PlatformType.IG)).isEqualTo(LeadSource.META_ADS);
        assertThat(LeadSource.ofPlatform(PlatformType.WHATSAPP)).isEqualTo(LeadSource.DIRECT_WHATSAPP);
        assertThat(LeadSource.ofPlatform(null)).isEqualTo(LeadSource.OTHER);

        LeadDetailedDTO lead = new LeadDetailedDTO();
        lead.setSource(LeadSource.CALLS);
        assertThat(json.valueToTree(lead).get("source").asText()).isEqualTo("Calls");
        when(leadDetailedService.updateSource(958L, LeadSource.CALLS)).thenReturn(Mono.just(lead));
        assertThat(
            leadManagementResource.updateLeadSource("958", new com.salescrm.service.dto.LeadSourceUpdateDTO(LeadSource.CALLS)).block().getBody()
        ).isSameAs(lead);
    }

    @Test
    void qualityIsReadAndWrittenTheWayTheAppShowsIt() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        LeadDetailedDTO hot = new LeadDetailedDTO();
        hot.setLeadQuality(LeadQuality.HOT);
        assertThat(json.valueToTree(hot).get("leadQuality").asText()).isEqualTo("Hot");
        assertThat(json.readValue("{\"quality\":\"Warm\"}", LeadQualityUpdateDTO.class).quality()).isEqualTo(LeadQuality.WARM);
        assertThat(json.readValue("{\"quality\":null}", LeadQualityUpdateDTO.class).quality()).isNull();
        org.junit.jupiter.api.Assertions.assertThrows(
            com.fasterxml.jackson.core.JsonProcessingException.class,
            () -> json.readValue("{\"quality\":\"Boiling\"}", LeadQualityUpdateDTO.class)
        );

        when(leadDetailedService.updateQuality(958L, LeadQuality.HOT)).thenReturn(Mono.just(hot));
        assertThat(leadManagementResource.updateLeadQuality("958", new LeadQualityUpdateDTO(LeadQuality.HOT)).block().getBody()).isSameAs(hot);
    }

    @Test
    void shouldUpdateStatusToProposalSent() {
        LeadStatusUpdateDTO dto = new LeadStatusUpdateDTO(LeadStatus.PROPOSAL_SENT, "Documents requested");
        LeadDetailedDTO resultDto = new LeadDetailedDTO();
        resultDto.setId(958L);
        resultDto.setStatus(LeadStatus.PROPOSAL_SENT);

        when(leadDetailedService.updateStatus(eq(958L), eq(LeadStatus.PROPOSAL_SENT), eq("Documents requested")))
            .thenReturn(Mono.just(resultDto));

        ResponseEntity<LeadDetailedDTO> response = leadManagementResource.updateLeadStatus("958", dto).block();

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(LeadStatus.PROPOSAL_SENT);
    }

    @Test
    void shouldUpdateStatusToNegotiation() {
        LeadStatusUpdateDTO dto = new LeadStatusUpdateDTO(LeadStatus.NEGOTIATION, "Processing application");
        LeadDetailedDTO resultDto = new LeadDetailedDTO();
        resultDto.setId(958L);
        resultDto.setStatus(LeadStatus.NEGOTIATION);

        when(leadDetailedService.updateStatus(eq(958L), eq(LeadStatus.NEGOTIATION), eq("Processing application")))
            .thenReturn(Mono.just(resultDto));

        ResponseEntity<LeadDetailedDTO> response = leadManagementResource.updateLeadStatus("958", dto).block();

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(LeadStatus.NEGOTIATION);
    }

    @Test
    void shouldUpdateStatusToWon() {
        LeadStatusUpdateDTO dto = new LeadStatusUpdateDTO(LeadStatus.WON, "Visa approved");
        LeadDetailedDTO resultDto = new LeadDetailedDTO();
        resultDto.setId(958L);
        resultDto.setStatus(LeadStatus.WON);

        when(leadDetailedService.updateStatus(eq(958L), eq(LeadStatus.WON), eq("Visa approved")))
            .thenReturn(Mono.just(resultDto));

        ResponseEntity<LeadDetailedDTO> response = leadManagementResource.updateLeadStatus("958", dto).block();

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(LeadStatus.WON);
    }
}
