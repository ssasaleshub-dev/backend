package com.salescrm.service;

import io.r2dbc.spi.Readable;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Permanent record of every notification the server sends. Rows are only ever inserted: clearing the
 * inbox does not touch them.
 */
@Service
public class NotificationLogService {

    public static final String PUSH = "PUSH";
    public static final String EMAIL = "EMAIL";
    public static final String IN_APP = "IN_APP";

    public static final String SENT = "SENT";
    public static final String FAILED = "FAILED";
    public static final String NO_DEVICE = "NO_DEVICE";

    private static final Logger LOG = LoggerFactory.getLogger(NotificationLogService.class);

    public record Entry(
        Long id,
        Instant createdAt,
        String channel,
        String type,
        String recipient,
        String title,
        String message,
        String status,
        String detail,
        String referenceType,
        String referenceId
    ) {}

    public record Filter(Instant from, Instant to, String channel, String status, String search) {}

    public record Summary(long total, long push, long email, long inApp, long notDelivered) {}

    public record Result(List<Entry> items, long total, Summary summary) {}

    private final DatabaseClient db;

    public NotificationLogService(DatabaseClient db) {
        this.db = db;
    }

    /** Fire and forget: failing to log must never stop a notification from going out. */
    public void record(
        String channel,
        String type,
        String recipient,
        String title,
        String message,
        String status,
        String detail,
        String referenceType,
        String referenceId
    ) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("channel", channel);
        values.put("type", cut(type, 60));
        values.put("recipient", cut(recipient, 255));
        values.put("title", cut(title, 255));
        // Private chats are logged as sent, never with what was said
        values.put("message", "CHAT".equalsIgnoreCase(type) ? "Chat message" : cut(message, 500));
        values.put("status", status);
        values.put("detail", cut(detail, 500));
        values.put("referenceType", cut(referenceType, 50));
        values.put("referenceId", cut(referenceId, 255));
        try {
            DatabaseClient.GenericExecuteSpec spec = db
                .sql(
                    "INSERT INTO notification_log (created_at, channel, type, recipient, title, message, status, detail, " +
                    "reference_type, reference_id) VALUES (:createdAt, :channel, :type, :recipient, :title, :message, :status, " +
                    ":detail, :referenceType, :referenceId)"
                )
                .bind("createdAt", utc(Instant.now()));
            for (Map.Entry<String, String> value : values.entrySet()) {
                spec = value.getValue() == null
                    ? spec.bindNull(value.getKey(), String.class)
                    : spec.bind(value.getKey(), value.getValue());
            }
            spec.then().subscribe(null, error -> LOG.warn("Could not write notification log: {}", error.getMessage()));
        } catch (Exception e) {
            LOG.warn("Could not write notification log: {}", e.getMessage());
        }
    }

    /** How often this alert was already put in the user's inbox, including entries they since cleared. */
    public Mono<Long> countInApp(String recipient, String referenceId, String type) {
        return db
            .sql(
                "SELECT COUNT(*) FROM notification_log WHERE channel = 'IN_APP' AND LOWER(recipient) = LOWER(:recipient) " +
                "AND reference_id = :referenceId AND type = :type"
            )
            .bind("recipient", recipient)
            .bind("referenceId", referenceId)
            .bind("type", type)
            .map(row -> row.get(0, Long.class))
            .one()
            .onErrorResume(error -> {
                LOG.warn("Could not read notification log: {}", error.getMessage());
                return Mono.just(0L);
            });
    }

    public Mono<Result> search(Filter filter, int page, int size) {
        int limit = Math.min(Math.max(size, 1), 1000);
        long offset = (long) Math.max(page, 0) * limit;

        // The cards count everything in the date range and search, so they stay put while the list is narrowed
        Map<String, Object> cardParams = new LinkedHashMap<>();
        String cardWhere = where(new Filter(filter.from(), filter.to(), null, null, filter.search()), cardParams);
        Map<String, Object> listParams = new LinkedHashMap<>();
        String listWhere = where(filter, listParams);

        Mono<Summary> summary = bind(
            db.sql(
                "SELECT COUNT(*), " +
                "COUNT(CASE WHEN channel = 'PUSH' THEN 1 END), " +
                "COUNT(CASE WHEN channel = 'EMAIL' THEN 1 END), " +
                "COUNT(CASE WHEN channel = 'IN_APP' THEN 1 END), " +
                "COUNT(CASE WHEN status <> 'SENT' THEN 1 END) FROM notification_log" +
                cardWhere
            ),
            cardParams
        )
            .map(row ->
                new Summary(
                    row.get(0, Long.class),
                    row.get(1, Long.class),
                    row.get(2, Long.class),
                    row.get(3, Long.class),
                    row.get(4, Long.class)
                )
            )
            .one();

        Mono<Long> total = bind(db.sql("SELECT COUNT(*) FROM notification_log" + listWhere), listParams)
            .map(row -> row.get(0, Long.class))
            .one();

        Mono<List<Entry>> items = bind(
            db.sql(
                "SELECT id, created_at, channel, type, recipient, title, message, status, detail, reference_type, reference_id " +
                "FROM notification_log" +
                listWhere +
                " ORDER BY created_at DESC, id DESC LIMIT " +
                limit +
                " OFFSET " +
                offset
            ),
            listParams
        )
            .map(NotificationLogService::toEntry)
            .all()
            .collectList();

        return Mono.zip(items, total, summary).map(t -> new Result(t.getT1(), t.getT2(), t.getT3()));
    }

    private static String where(Filter filter, Map<String, Object> params) {
        StringBuilder sql = new StringBuilder(" WHERE 1 = 1");
        if (filter.from() != null) {
            sql.append(" AND created_at >= :from");
            params.put("from", utc(filter.from()));
        }
        if (filter.to() != null) {
            sql.append(" AND created_at < :to");
            params.put("to", utc(filter.to()));
        }
        if (filter.channel() != null && !filter.channel().isBlank()) {
            sql.append(" AND channel = :channel");
            params.put("channel", filter.channel().trim().toUpperCase());
        }
        if (filter.status() != null && !filter.status().isBlank()) {
            sql.append(" AND status = :status");
            params.put("status", filter.status().trim().toUpperCase());
        }
        if (filter.search() != null && !filter.search().isBlank()) {
            sql.append(
                " AND (LOWER(recipient) LIKE :search OR LOWER(title) LIKE :search OR LOWER(message) LIKE :search " +
                "OR LOWER(type) LIKE :search)"
            );
            params.put("search", "%" + filter.search().trim().toLowerCase() + "%");
        }
        return sql.toString();
    }

    private static DatabaseClient.GenericExecuteSpec bind(DatabaseClient.GenericExecuteSpec spec, Map<String, Object> params) {
        for (Map.Entry<String, Object> param : params.entrySet()) {
            spec = spec.bind(param.getKey(), param.getValue());
        }
        return spec;
    }

    private static Entry toEntry(Readable row) {
        LocalDateTime createdAt = row.get("created_at", LocalDateTime.class);
        return new Entry(
            row.get("id", Long.class),
            createdAt == null ? null : createdAt.toInstant(ZoneOffset.UTC),
            row.get("channel", String.class),
            row.get("type", String.class),
            row.get("recipient", String.class),
            row.get("title", String.class),
            row.get("message", String.class),
            row.get("status", String.class),
            row.get("detail", String.class),
            row.get("reference_type", String.class),
            row.get("reference_id", String.class)
        );
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static String cut(String text, int max) {
        if (text == null || text.length() <= max) return text;
        return text.substring(0, max);
    }
}
