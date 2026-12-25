package com.salescrm.service.impl;

import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadAnalyticsService;
import com.salescrm.service.dto.CrmAnalyticsDTO;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * CRM counts for the home pages, scoped to what the current user may see. The database does the
 * counting; no lead rows are loaded.
 */
@Service
public class LeadAnalyticsServiceImpl implements LeadAnalyticsService {

    /** Every category + assignee combination in use. A lead without a preference has neither. */
    private static final String GROUPS_SQL =
        """
        SELECT DISTINCT COALESCE(visa_type, '') AS visa, COALESCE(assigned_to, '') AS assignee FROM lead_preference
        UNION SELECT '', ''
        """;

    /** One row per number: what is counted, its value, how many. %s is the optional date limit. */
    private static final String COUNTS_SQL =
        """
        WITH allowed AS (
            SELECT * FROM unnest(CAST(:visas AS text[]), CAST(:assignees AS text[])) AS a(visa, assignee)
        ), visible AS (
            SELECT l.status, l.platform, l.customer_id, l.ad_id, s.campaign_id, c.location,
                   p.visa_type, p.assigned_to, p.budget_range,
                   CASE WHEN p.id IS NOT NULL THEN COALESCE(p.payment_status, '') END AS payment_status
            FROM lead l
            LEFT JOIN lead_preference p ON p.lead_id = l.id
            LEFT JOIN customer c ON c.id = l.customer_id
            LEFT JOIN ad ON ad.id = l.ad_id
            LEFT JOIN ad_set s ON s.id = ad.ad_set_id
            JOIN allowed a ON a.visa = COALESCE(p.visa_type, '') AND a.assignee = COALESCE(p.assigned_to, '')
            %s
        )
        SELECT 'leads' AS kind, NULL AS label, COUNT(*) AS total FROM visible
        UNION ALL SELECT 'customers', NULL, COUNT(DISTINCT customer_id) FROM visible
        UNION ALL SELECT 'campaigns', NULL, COUNT(DISTINCT campaign_id) FROM visible
        UNION ALL SELECT 'ads', NULL, COUNT(DISTINCT ad_id) FROM visible
        UNION ALL SELECT 'status', status, COUNT(*) FROM visible WHERE status IS NOT NULL GROUP BY status
        UNION ALL SELECT 'platform', platform, COUNT(*) FROM visible WHERE platform IS NOT NULL GROUP BY platform
        UNION ALL SELECT 'location', location, COUNT(*) FROM visible WHERE location IS NOT NULL GROUP BY location
        UNION ALL SELECT 'visa', visa_type, COUNT(*) FROM visible WHERE visa_type IS NOT NULL GROUP BY visa_type
        UNION ALL SELECT 'assignee', assigned_to, COUNT(*) FROM visible WHERE assigned_to IS NOT NULL GROUP BY assigned_to
        UNION ALL SELECT 'payment', payment_status, COUNT(*) FROM visible WHERE payment_status IS NOT NULL GROUP BY payment_status
        UNION ALL SELECT 'budget', budget_range, COUNT(*) FROM visible WHERE budget_range IS NOT NULL GROUP BY budget_range
        """;

    /** Support staff: only the leads given to them. */
    private static final String SUPPORT_LIMIT = "WHERE l.id = ANY(:leads)";

    private static final String CREATED_LIMIT = "WHERE COALESCE(l.created_time, l.created_at) >= :cutoff";

    private final DatabaseClient db;
    private final LeadAccessService leadAccessService;

    public LeadAnalyticsServiceImpl(DatabaseClient db, LeadAccessService leadAccessService) {
        this.db = db;
        this.leadAccessService = leadAccessService;
    }

    /** A category + assignee combination; the access rule depends only on these two and the date. */
    record Group(String visa, String assignee) {}

    record Count(String kind, String label, long total) {}

    @Override
    public Mono<CrmAnalyticsDTO> getDashboardAnalytics() {
        return getDashboardAnalytics(null);
    }

    @Override
    public Mono<CrmAnalyticsDTO> getDashboardAnalytics(String visaTypeFilter) {
        return leadAccessService
            .currentScope()
            .flatMap(scope ->
                db
                    .sql(GROUPS_SQL)
                    .map((row, meta) -> new Group(row.get("visa", String.class), row.get("assignee", String.class)))
                    .all()
                    // LeadAccessScope stays the only place that decides who sees what
                    .filter(g ->
                        scope.isSupport()
                            ? !scope.getSupportLeads().isEmpty() && LeadAccessScope.matchesFilter(g.visa(), visaTypeFilter)
                            : scope.isVisible(g.visa(), g.assignee(), visaTypeFilter)
                    )
                    .collectList()
                    .flatMap(groups -> groups.isEmpty() ? Mono.just(List.<Count>of()) : count(scope, groups))
            )
            .map(LeadAnalyticsServiceImpl::toDto);
    }

    private Mono<List<Count>> count(LeadAccessScope scope, List<Group> groups) {
        boolean limited = scope.getCreatedCutoff() != null;
        DatabaseClient.GenericExecuteSpec query = db
            .sql(COUNTS_SQL.formatted(scope.isSupport() ? SUPPORT_LIMIT : limited ? CREATED_LIMIT : ""))
            .bind("visas", groups.stream().map(Group::visa).toArray(String[]::new))
            .bind("assignees", groups.stream().map(Group::assignee).toArray(String[]::new));
        if (scope.isSupport()) {
            query = query.bind("leads", scope.getSupportLeads().toArray(Long[]::new));
        }
        if (limited) {
            query = query.bind("cutoff", LocalDateTime.ofInstant(scope.getCreatedCutoff(), ZoneOffset.UTC));
        }
        return query
            .map((row, meta) -> new Count(row.get("kind", String.class), row.get("label", String.class), row.get("total", Long.class)))
            .all()
            .collectList();
    }

    static CrmAnalyticsDTO toDto(List<Count> counts) {
        CrmAnalyticsDTO dto = new CrmAnalyticsDTO();
        for (Count c : counts) {
            String label = c.label();
            switch (c.kind()) {
                case "leads" -> dto.setTotalLeads(c.total());
                case "customers" -> dto.setTotalCustomers(c.total());
                case "campaigns" -> dto.setTotalCampaigns(c.total());
                case "ads" -> dto.setTotalAds(c.total());
                case "status" -> add(dto.getLeadsByStatus(), label, c.total());
                case "platform" -> add(dto.getLeadsByPlatform(), label, c.total());
                case "location" -> add(dto.getLeadsByLocation(), label.toLowerCase().trim(), c.total());
                case "visa" -> add(dto.getLeadsByVisaType(), label, c.total());
                case "assignee" -> add(dto.getLeadsByAssignedTo(), label, c.total());
                // A preference without a payment status counts as unpaid
                case "payment" -> add(dto.getLeadsByPaymentStatus(), label.isBlank() ? "UNPAID" : label.toUpperCase().trim(), c.total());
                case "budget" -> {
                    if (!isScore(label)) add(dto.getLeadsByBudget(), label, c.total());
                }
                default -> throw new IllegalStateException("Unknown count: " + c.kind());
            }
        }
        return dto;
    }

    private static void add(Map<String, Long> target, String label, long total) {
        if (!label.isBlank()) target.merge(label, total, Long::sum);
    }

    /** Old records hold a CGPA or percentage in the budget field; those are not budgets. */
    private static boolean isScore(String budget) {
        return budget.contains("%") || budget.toLowerCase().contains("gpa");
    }
}
