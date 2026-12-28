package com.salescrm.web.rest;

import com.salescrm.service.LeadSupportService;
import com.salescrm.service.SupportStaffService.LeadPerson;
import com.salescrm.service.SupportStaffService.SupportPerson;
import com.salescrm.service.util.LeadIdCrypto;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/** Support staff of leads: who can be picked, and giving one or many leads to them. */
@RestController
@RequestMapping("/api")
public class LeadSupportResource {

    private final LeadSupportService leadSupportService;

    public LeadSupportResource(LeadSupportService leadSupportService) {
        this.leadSupportService = leadSupportService;
    }

    /** @param leadIds lead ids as the lead list gives them; login null or blank takes the leads back */
    public record SupportRequest(List<String> leadIds, String login) {}

    /** {@code GET /api/support-staff} : the support people the current user can give leads to. */
    @GetMapping("/support-staff")
    public Mono<List<SupportPerson>> getSupportStaff() {
        return leadSupportService.choices();
    }

    /** {@code GET /api/lead-people} : names and photos of the people on the leads, for the marketing team's pages. */
    @GetMapping("/lead-people")
    public Mono<List<LeadPerson>> getLeadPeople() {
        return leadSupportService.peopleOnLeads();
    }

    /** {@code PATCH /api/leads/support} : give the leads to a support person, or take them back. */
    @PatchMapping("/leads/support")
    public Mono<LeadSupportService.Result> assignSupport(@RequestBody SupportRequest request) {
        Set<Long> ids = request.leadIds() == null
            ? Set.of()
            : request.leadIds().stream().filter(Objects::nonNull).map(LeadIdCrypto::decrypt).filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty() || ids.size() > LeadSupportService.MAX_LEADS) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pick 1 to " + LeadSupportService.MAX_LEADS + " leads"));
        }
        return leadSupportService.assign(ids, request.login());
    }
}
