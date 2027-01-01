package com.salescrm.service.impl;

import com.salescrm.domain.*;
import com.salescrm.domain.enumeration.LeadQuality;
import com.salescrm.domain.enumeration.LeadSource;
import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.repository.*;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadDetailedService;
import com.salescrm.service.dto.LeadDetailedDTO;
import java.time.Instant;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Service implementation enriching Leads with their complete relational hierarchy
 * and enforcing role-based visibility for staff (Work Visa, Study Visa, Domestic College Admission).
 */
@Service
public class LeadDetailedServiceImpl implements LeadDetailedService {

    private final LeadRepository leadRepository;
    private final LeadPreferenceRepository preferenceRepository;
    private final AdSetRepository adSetRepository;
    private final CampaignRepository campaignRepository;
    private final LeadAccessService leadAccessService;
    private final com.salescrm.service.client.MetaConversionsClient metaConversionsClient;

    public LeadDetailedServiceImpl(
        LeadRepository leadRepository,
        LeadPreferenceRepository preferenceRepository,
        AdSetRepository adSetRepository,
        CampaignRepository campaignRepository,
        LeadAccessService leadAccessService,
        com.salescrm.service.client.MetaConversionsClient metaConversionsClient
    ) {
        this.leadRepository = leadRepository;
        this.preferenceRepository = preferenceRepository;
        this.adSetRepository = adSetRepository;
        this.campaignRepository = campaignRepository;
        this.leadAccessService = leadAccessService;
        this.metaConversionsClient = metaConversionsClient;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.salescrm.service.SupportStaffService supportStaffService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.salescrm.service.LeadSourceService leadSourceService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.salescrm.service.LeadPersonalService leadPersonalService;

    @Override
    public Flux<LeadDetailedDTO> findAllDetailed() {
        return findAllDetailed(null);
    }

    @Override
    public Flux<LeadDetailedDTO> findAllDetailed(String visaTypeFilter) {
        return getAccessScope()
            .flatMapMany(scope -> loadLookups().flatMapMany(lk -> leadRepository.findAll()
                .map(lead -> lk.build(lead))
                .filter(lead ->
                    scope.seesAllLeads()
                        ? LeadAccessScope.matchesFilter(lead.getVisaType(), visaTypeFilter)
                        : scope.isVisible(lead.getId(), lead.getVisaType(), lead.getAssignedTo(), visaTypeFilter, createdOf(lead))
                )
                .sort(NEWEST_FIRST))
            );
    }

    /** The same order every time, so pages read one after another never repeat or miss a lead. */
    static final java.util.Comparator<LeadDetailedDTO> NEWEST_FIRST = java.util.Comparator.comparing(
        LeadDetailedServiceImpl::createdOf,
        java.util.Comparator.nullsLast(java.util.Comparator.<Instant>reverseOrder())
    ).thenComparing(LeadDetailedDTO::getId, java.util.Comparator.nullsLast(java.util.Comparator.<Long>reverseOrder()));

    @Override
    public Flux<LeadDetailedDTO> findAllForBackup() {
        return loadLookups().flatMapMany(lk -> leadRepository.findAll().map(lk::build)).sort(NEWEST_FIRST);
    }

    /** Preferences, ad sets and campaigns are read once for the whole list instead of once per lead. */
    private final class Lookups {
        final java.util.Map<Long, LeadPreference> prefs;
        final java.util.Map<Long, AdSet> adSets;
        final java.util.Map<Long, Campaign> campaigns;
        final java.util.Map<Long, String> support;
        final java.util.Map<Long, LeadSource> sources;
        final java.util.Map<Long, com.salescrm.service.dto.LeadPersonalDTO> personal;

        Lookups(
            java.util.Map<Long, LeadPreference> prefs,
            java.util.Map<Long, AdSet> adSets,
            java.util.Map<Long, Campaign> campaigns,
            java.util.Map<Long, String> support,
            java.util.Map<Long, LeadSource> sources,
            java.util.Map<Long, com.salescrm.service.dto.LeadPersonalDTO> personal
        ) {
            this.personal = personal;
            this.sources = sources;
            this.support = support;
            this.prefs = prefs;
            this.adSets = adSets;
            this.campaigns = campaigns;
        }

        LeadDetailedDTO build(Lead lead) {
            AdSet adSet = lead.getAd() != null && lead.getAd().getAdSetId() != null ? adSets.get(lead.getAd().getAdSetId()) : null;
            Campaign camp = adSet != null && adSet.getCampaignId() != null ? campaigns.get(adSet.getCampaignId()) : null;
            LeadDetailedDTO dto = buildDto(lead, prefs.get(lead.getId()), adSet, camp);
            dto.setSupportStaff(support.get(lead.getId()));
            dto.setSource(sources.getOrDefault(lead.getId(), dto.getSource()));
            if (personal.containsKey(lead.getId())) dto.setPersonal(personal.get(lead.getId()));
            return dto;
        }
    }

    private Mono<Lookups> loadLookups() {
        return Mono.zip(
            preferenceRepository.findAll().filter(p -> p.getLeadId() != null).collectMap(LeadPreference::getLeadId),
            adSetRepository.findAll().collectMap(AdSet::getId),
            campaignRepository.findAll().collectMap(Campaign::getId),
            supportStaffService == null ? Mono.just(java.util.Map.<Long, String>of()) : supportStaffService.byLead(),
            leadSourceService == null ? Mono.just(java.util.Map.<Long, LeadSource>of()) : leadSourceService.byLead(),
            leadPersonalService == null
                ? Mono.just(java.util.Map.<Long, com.salescrm.service.dto.LeadPersonalDTO>of())
                : leadPersonalService.byLead()
        ).map(t -> new Lookups(t.getT1(), t.getT2(), t.getT3(), t.getT4(), t.getT5(), t.getT6()));
    }

    @Override
    public Mono<LeadDetailedDTO> findDetailedById(Long id) {
        return getAccessScope()
            .flatMap(scope -> leadRepository.findById(id)
                .flatMap(this::enrichLead)
                .filter(lead -> scope.canAccess(lead.getId(), lead.getVisaType(), lead.getAssignedTo(), createdOf(lead)))
            );
    }

    @Override
    public Mono<LeadDetailedDTO> findForOverview(Long id) {
        return leadRepository.findById(id).flatMap(this::enrichLead);
    }

    private static java.time.Instant createdOf(LeadDetailedDTO lead) {
        return lead.getCreatedTime() != null ? lead.getCreatedTime() : lead.getCreatedAt();
    }

    @Override
    @Transactional
    public Mono<LeadDetailedDTO> updateStatus(Long id, LeadStatus status, String notes) {
        return getAccessScope()
            .flatMap(scope -> leadRepository.findById(id)
                .flatMap(this::enrichLead)
                .flatMap(enriched -> {
                    if (!scope.canAccess(enriched.getId(), enriched.getVisaType(), enriched.getAssignedTo(), createdOf(enriched))) {
                        return Mono.error(new AccessDeniedException("Unauthorized to modify this lead"));
                    }
                    return leadRepository.findById(id)
                        .flatMap(lead -> {
                            lead.setStatus(status);
                            lead.setUpdatedAt(Instant.now());
                            if (notes != null && !notes.isBlank()) {
                                lead.setNotes(notes);
                            }
                            return leadRepository.save(lead);
                        })
                        .flatMap(this::enrichLead)
                        .doOnNext(dto -> {
                            // Tell Meta about the new stage in the background; a failure here never blocks the user
                            if (dto.getStatus() != null) {
                                metaConversionsClient
                                    .sendStageChange(dto.getId(), dto.getStatus(), dto.getExternalId(), dto.getPhoneNumber(), dto.getEmail(), dto.getMetaPageId())
                                    .subscribe();
                            }
                        });
                })
            );
    }

    @Override
    @Transactional
    public Mono<LeadDetailedDTO> updateQuality(Long id, LeadQuality quality) {
        return getAccessScope()
            .flatMap(scope -> leadRepository.findById(id)
                .flatMap(this::enrichLead)
                .flatMap(lead -> {
                    if (!scope.canAccess(lead.getId(), lead.getVisaType(), lead.getAssignedTo(), createdOf(lead))) {
                        return Mono.error(new AccessDeniedException("Unauthorized to modify this lead"));
                    }
                    lead.setLeadQuality(quality);
                    return leadRepository.updateQuality(id, quality == null ? "" : quality.name()).thenReturn(lead);
                })
            );
    }

    @Override
    @Transactional
    public Mono<LeadDetailedDTO> updateSource(Long id, LeadSource source) {
        return getAccessScope()
            .flatMap(scope -> leadRepository.findById(id)
                .flatMap(this::enrichLead)
                .flatMap(lead -> {
                    if (!scope.canAccess(lead.getId(), lead.getVisaType(), lead.getAssignedTo(), createdOf(lead))) {
                        return Mono.error(new AccessDeniedException("Unauthorized to modify this lead"));
                    }
                    lead.setSource(source == null ? LeadSource.ofPlatform(lead.getPlatform()) : source);
                    return leadSourceService.save(id, source).thenReturn(lead);
                })
            );
    }

    @Override
    @Transactional
    public Mono<LeadDetailedDTO> updatePersonal(Long id, com.salescrm.service.dto.LeadPersonalDTO changed) {
        return getAccessScope()
            .flatMap(scope -> leadRepository.findById(id)
                .flatMap(this::enrichLead)
                .flatMap(lead -> {
                    if (!scope.canAccess(lead.getId(), lead.getVisaType(), lead.getAssignedTo(), createdOf(lead))) {
                        return Mono.error(new AccessDeniedException("Unauthorized to modify this lead"));
                    }
                    return leadPersonalService
                        .save(id, changed)
                        .then(leadPersonalService.ofLead(id).defaultIfEmpty(new com.salescrm.service.dto.LeadPersonalDTO(null, null, null)))
                        .doOnNext(lead::setPersonal)
                        .thenReturn(lead);
                })
            );
    }

    @Override
    @Transactional
    public Mono<LeadDetailedDTO> updateAssignment(Long id, String assignedTo) {
        // Only administrators may (re)assign leads to staff
        return leadAccessService
            .requireAdmin()
            .then(leadAccessService.checkCanBeResponsible(assignedTo))
            .then(leadRepository.findById(id))
            .flatMap(lead -> preferenceRepository.findOneByLeadId(id)
                .switchIfEmpty(
                    Mono.defer(() -> {
                        LeadPreference newPref = new LeadPreference();
                        newPref.setLeadId(id);
                        newPref.setCreatedAt(Instant.now());
                        return Mono.just(newPref);
                    })
                )
                .flatMap(pref -> {
                    pref.setAssignedTo(assignedTo);
                    return preferenceRepository.save(pref);
                })
                .then(findDetailedById(id))
            );
    }

    private Mono<LeadAccessScope> getAccessScope() {
        return leadAccessService.currentScope();
    }

    private Mono<LeadDetailedDTO> enrichLead(Lead lead) {
        Long adSetId = lead.getAd() != null ? lead.getAd().getAdSetId() : null;
        Mono<java.util.Optional<LeadPreference>> prefMono = preferenceRepository
            .findOneByLeadId(lead.getId())
            .map(java.util.Optional::of)
            .defaultIfEmpty(java.util.Optional.empty());
        Mono<java.util.Optional<AdSet>> adSetMono = adSetId == null
            ? Mono.just(java.util.Optional.<AdSet>empty())
            : adSetRepository.findById(adSetId).map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty());
        return Mono.zip(prefMono, adSetMono).flatMap(t -> {
            AdSet adSet = t.getT2().orElse(null);
            Mono<java.util.Optional<Campaign>> campMono = adSet != null && adSet.getCampaignId() != null
                ? campaignRepository.findById(adSet.getCampaignId()).map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty())
                : Mono.just(java.util.Optional.<Campaign>empty());
            return campMono.map(c -> buildDto(lead, t.getT1().orElse(null), adSet, c.orElse(null)));
        })
            .flatMap(dto ->
                supportStaffService == null
                    ? Mono.just(dto)
                    : supportStaffService.ofLead(dto.getId()).doOnNext(dto::setSupportStaff).thenReturn(dto)
            )
            .flatMap(dto ->
                leadSourceService == null
                    ? Mono.just(dto)
                    : leadSourceService.ofLead(dto.getId()).doOnNext(dto::setSource).thenReturn(dto)
            )
            .flatMap(dto ->
                leadPersonalService == null
                    ? Mono.just(dto)
                    : leadPersonalService.ofLead(dto.getId()).doOnNext(dto::setPersonal).thenReturn(dto)
            );
    }

    private LeadDetailedDTO buildDto(Lead lead, LeadPreference pref, AdSet adSet, Campaign camp) {
        LeadDetailedDTO dto = new LeadDetailedDTO();
        dto.setId(lead.getId());
        dto.setLeadNumber(lead.getLeadNumber());
        dto.setLeadQuality(lead.getLeadQuality());
        dto.setExternalId(lead.getExternalId());
        dto.setCreatedTime(lead.getCreatedTime());
        dto.setIsOrganic(lead.getIsOrganic());
        dto.setPlatform(lead.getPlatform());
        dto.setSource(LeadSource.ofPlatform(lead.getPlatform()));
        dto.setStatus(lead.getStatus());
        dto.setNotes(lead.getNotes());
        dto.setCreatedAt(lead.getCreatedAt());
        dto.setMetaPageId(lead.getMetaPageId());
        dto.setMetaFormResponses(lead.getMetaFormResponses());

        if (lead.getCustomer() != null) {
            Customer c = lead.getCustomer();
            dto.setCustomerId(c.getId());
            dto.setCustomerName(c.getFullName());
            dto.setPhoneNumber(c.getPhoneNumber());
            dto.setLocation(c.getLocation());
            dto.setCity(c.getLocation());
            dto.setEmail(c.getEmail());
        }

        if (lead.getLeadForm() != null) {
            LeadForm form = lead.getLeadForm();
            dto.setLeadFormId(form.getId());
            dto.setLeadFormName(form.getName());
            dto.setLeadFormExternalId(form.getExternalId());
        }

        if (lead.getAd() != null) {
            Ad ad = lead.getAd();
            dto.setAdId(ad.getId());
            dto.setAdName(ad.getName());
            dto.setAdExternalId(ad.getExternalId());
        }
        if (adSet != null) {
            dto.setAdSetId(adSet.getId());
            dto.setAdSetName(adSet.getName());
            dto.setAdSetExternalId(adSet.getExternalId());
        }
        if (camp != null) {
            dto.setCampaignId(camp.getId());
            dto.setCampaignName(camp.getName());
            dto.setCampaignExternalId(camp.getExternalId());
        }

        if (pref != null) {
            dto.setPreferenceId(pref.getId());
            dto.setVisaType(pref.getVisaType());
            dto.setAge(pref.getAge());
            dto.setEducationalQualification(pref.getEducationalQualification());
            dto.setAreYouInterested(pref.getAreYouInterested());
            dto.setAreYouWorking(pref.getAreYouWorking());
            dto.setLeadConfirm(pref.getLeadConfirm());
            dto.setAssignedTo(pref.getAssignedTo());

            // Financial settlement profile
            String rawBudget = pref.getBudgetRange();
            boolean isScore = rawBudget != null && (
                rawBudget.contains("%") ||
                rawBudget.toLowerCase().contains("cgpa") ||
                rawBudget.toLowerCase().contains("gpa")
            );

            if (isScore) {
                // Legacy record stored CGPA inside budget_range; rescue it into score
                String cleanedScore = rawBudget.replace("_", " ").trim();
                dto.setStudentPercentage(cleanedScore);
                dto.setCgpa(cleanedScore);
                dto.setBudgetRange(null);
                dto.setClientBudget(null);
            } else {
                dto.setBudgetRange(rawBudget);
                dto.setClientBudget(rawBudget);
            }

            String pStatus = pref.getPaymentStatus() != null && !pref.getPaymentStatus().isBlank() ? pref.getPaymentStatus() : "UNPAID";
            dto.setPaymentStatus(pStatus);
            dto.setPaymentDetails(pref.getPaymentDetails());

            dto.setPurchaseTimeline(pref.getPurchaseTimeline());
            dto.setClosingDate(pref.getPurchaseTimeline());
        }

        // Extract student percentage / CGPA from candidate notes if present
        if (lead.getNotes() != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?i)(?:what_is_your_cgpa_or_current_percentage|cgpa[\\s/]*(?:percentage|cgpa)|cgpa|percentage|score|marks)\\s*[:=?/]\\s*([^|\\n,;]+)"
            ).matcher(lead.getNotes());
            if (m.find()) {
                String score = m.group(1).trim().replace("_", " ");
                dto.setStudentPercentage(score);
                dto.setCgpa(score);
            }
        }

        return dto;
    }
}
