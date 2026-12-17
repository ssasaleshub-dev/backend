package com.salescrm.service;

import java.util.Set;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The program (work visa, USA visa, LLB, MBA, ...) an admin has set for each Meta campaign.
 * Setting it also re-files every lead that already came from that campaign.
 */
@Service
public class CampaignProgramService {

    public static final Set<String> PROGRAMS = Set.of(
        "WORK_VISA",
        "STUDY_VISA",
        "LLB_ADMISSION",
        "MBA_ADMISSION",
        "MPHARM_ADMISSION",
        "MPT_ADMISSION",
        "DOMESTIC_COLLEGE_ADMISSION"
    );

    public record Entry(Long campaignId, String visaType) {}

    private final DatabaseClient db;

    public CampaignProgramService(DatabaseClient db) {
        this.db = db;
    }

    public Flux<Entry> findAll() {
        return db
            .sql("SELECT campaign_id, visa_type FROM campaign_program")
            .map((row, meta) -> new Entry(row.get("campaign_id", Long.class), row.get("visa_type", String.class)))
            .all();
    }

    /** The admin's program for a campaign, looked up by Meta's own campaign id. Empty when none is set. */
    public Mono<String> visaTypeForExternalId(String externalId) {
        if (externalId == null || externalId.isBlank()) {
            return Mono.empty();
        }
        return db
            .sql(
                "SELECT cp.visa_type FROM campaign_program cp JOIN campaign c ON c.id = cp.campaign_id WHERE c.external_id = :ext"
            )
            .bind("ext", externalId.trim())
            .map((row, meta) -> row.get("visa_type", String.class))
            .one();
    }

    /**
     * Sets (or, for a blank / AUTO program, clears) a campaign's program. Returns how many existing
     * leads were moved to the new program.
     */
    public Mono<Long> setProgram(Long campaignId, String visaType, String updatedBy) {
        String vt = visaType == null ? "" : visaType.trim().toUpperCase();
        if (vt.isEmpty() || "AUTO".equals(vt)) {
            return db.sql("DELETE FROM campaign_program WHERE campaign_id = :id").bind("id", campaignId).fetch().rowsUpdated().thenReturn(0L);
        }
        if (!PROGRAMS.contains(vt)) {
            return Mono.error(new IllegalArgumentException("Unknown program: " + visaType));
        }
        return db
            .sql(
                "INSERT INTO campaign_program (campaign_id, visa_type, updated_by, updated_at) VALUES (:id, :vt, :by, now()) " +
                "ON CONFLICT (campaign_id) DO UPDATE SET visa_type = EXCLUDED.visa_type, updated_by = EXCLUDED.updated_by, updated_at = now()"
            )
            .bind("id", campaignId)
            .bind("vt", vt)
            .bind("by", updatedBy == null ? "" : updatedBy)
            .fetch()
            .rowsUpdated()
            .then(
                db
                    .sql(
                        "UPDATE lead_preference lp SET visa_type = :vt " +
                        "WHERE lp.lead_id IN (SELECT l.id FROM lead l JOIN ad a ON a.id = l.ad_id JOIN ad_set s ON s.id = a.ad_set_id WHERE s.campaign_id = :id) " +
                        "AND lp.visa_type IS DISTINCT FROM :vt"
                    )
                    .bind("vt", vt)
                    .bind("id", campaignId)
                    .fetch()
                    .rowsUpdated()
            );
    }
}
