package com.salescrm.service;

import java.time.Instant;
import java.util.List;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The documents and sent emails of a lead. Everyone who can open the lead sees the same ones.
 * Only the list is kept here: the files are in the file storage, and the emails were sent before.
 */
@Service
public class LeadRecordService {

    public record Document(Long id, String name, String docType, String url, Instant uploadedAt, Long size) {}

    public record Email(Long id, String from, String to, String subject, String body, Instant sentAt) {}

    private final DatabaseClient db;
    private final PrivateFileLinks fileLinks;

    public LeadRecordService(DatabaseClient db, PrivateFileLinks fileLinks) {
        this.db = db;
        this.fileLinks = fileLinks;
    }

    /** Newest first. */
    public Flux<Document> documents(Long leadId) {
        return db
            .sql(
                "SELECT id, name, doc_type, url, uploaded_at, size FROM lead_document WHERE lead_id = :lead ORDER BY uploaded_at DESC, id DESC"
            )
            .bind("lead", leadId)
            .map(row ->
                new Document(
                    row.get("id", Long.class),
                    row.get("name", String.class),
                    row.get("doc_type", String.class),
                    fileLinks.toOpen(row.get("url", String.class)),
                    row.get("uploaded_at", Instant.class),
                    row.get("size", Long.class)
                )
            )
            .all();
    }

    /** All or none. One that the lead already has is left out. */
    @Transactional
    public Mono<Void> addDocuments(Long leadId, List<Document> documents) {
        return Flux.fromIterable(documents)
            .concatMap(d -> {
                DatabaseClient.GenericExecuteSpec sql = db
                    .sql(
                        "INSERT INTO lead_document (lead_id, name, doc_type, url, size, uploaded_at) " +
                            "VALUES (:lead, LEFT(:name, 255), LEFT(:type, 100), :url, :size, :at) ON CONFLICT (lead_id, url) DO NOTHING"
                    )
                    .bind("lead", leadId)
                    .bind("name", or(d.name(), "Document"))
                    .bind("type", or(d.docType(), "Document"))
                    .bind("url", fileLinks.toSave(d.url()))
                    .bind("at", d.uploadedAt() == null ? Instant.now() : d.uploadedAt());
                return (d.size() == null ? sql.bindNull("size", Long.class) : sql.bind("size", d.size())).then();
            })
            .then();
    }

    /** Takes it off the list of this lead. */
    public Mono<Void> removeDocument(Long leadId, Long documentId) {
        return db.sql("DELETE FROM lead_document WHERE lead_id = :lead AND id = :id").bind("lead", leadId).bind("id", documentId).then();
    }

    /** Newest first. */
    public Flux<Email> emails(Long leadId) {
        return db
            .sql(
                "SELECT id, sender, recipient, subject, body, sent_at FROM lead_email WHERE lead_id = :lead ORDER BY sent_at DESC, id DESC"
            )
            .bind("lead", leadId)
            .map(row ->
                new Email(
                    row.get("id", Long.class),
                    row.get("sender", String.class),
                    row.get("recipient", String.class),
                    row.get("subject", String.class),
                    row.get("body", String.class),
                    row.get("sent_at", Instant.class)
                )
            )
            .all();
    }

    /** All or none. One that the lead already has is left out. */
    @Transactional
    public Mono<Void> addEmails(Long leadId, List<Email> emails) {
        return Flux.fromIterable(emails)
            .concatMap(e ->
                db
                    .sql(
                        "INSERT INTO lead_email (lead_id, sender, recipient, subject, body, sent_at) " +
                            "VALUES (:lead, LEFT(:from, 255), LEFT(:to, 255), LEFT(:subject, 500), :body, :at) " +
                            "ON CONFLICT (lead_id, recipient, sent_at) DO NOTHING"
                    )
                    .bind("lead", leadId)
                    .bind("from", or(e.from(), "Connected Gmail"))
                    .bind("to", or(e.to(), ""))
                    .bind("subject", or(e.subject(), ""))
                    .bind("body", or(e.body(), ""))
                    .bind("at", e.sentAt() == null ? Instant.now() : e.sentAt())
                    .then()
            )
            .then();
    }

    private static String or(String text, String other) {
        return text == null || text.isBlank() ? other : text.trim();
    }
}
