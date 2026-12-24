package com.salescrm.service;

import com.salescrm.service.dto.LeadDetailedDTO;
import io.r2dbc.spi.Readable;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.retry.Retry;

/**
 * Emails an Excel file with every lead once a day, for the day that just ended (12 AM to 12 AM India time).
 * Every day has one row in lead_backup_log, and only the caller that gets hold of that row sends the email.
 */
@Service
public class LeadBackupService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadBackupService.class);

    static final String ENABLED = "lead_backup_enabled";
    static final String EMAILS = "lead_backup_emails";
    private static final LocalTime FIRST_TRY = LocalTime.of(0, 10);
    private static final int MAX_ATTEMPTS = 12;
    private static final int MAX_EMAILS = 5;
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

    public record Entry(
        LocalDate date, boolean manual, String status, Integer totalLeads, Integer newLeads, String recipients, String error, Instant time
    ) {}

    public record Settings(boolean enabled, List<String> emails, List<Entry> history) {}

    private record Sent(int total, int fresh) {}

    private record Outcome(Sent sent, String error) {}

    private final DatabaseClient db;
    private final AppSettingService settings;
    private final LeadDetailedService leads;
    private final JavaMailSender mailSender;
    private final NotificationLogService notificationLog;
    private final Environment environment;
    private final Clock clock;
    private final String mailUsername;

    @Autowired
    public LeadBackupService(
        DatabaseClient db,
        AppSettingService settings,
        LeadDetailedService leads,
        JavaMailSender mailSender,
        NotificationLogService notificationLog,
        Environment environment,
        @Value("${spring.mail.username:}") String mailUsername
    ) {
        this(db, settings, leads, mailSender, notificationLog, environment, Clock.systemUTC(), mailUsername);
    }

    LeadBackupService(
        DatabaseClient db,
        AppSettingService settings,
        LeadDetailedService leads,
        JavaMailSender mailSender,
        NotificationLogService notificationLog,
        Environment environment,
        Clock clock,
        String mailUsername
    ) {
        this.db = db;
        this.settings = settings;
        this.leads = leads;
        this.mailSender = patient(mailSender);
        this.notificationLog = notificationLog;
        this.environment = environment;
        this.clock = clock;
        this.mailUsername = mailUsername;
    }

    /** Looks every 10 minutes, so a failed email or a server that was off at midnight is made up for. */
    @Scheduled(cron = "0 */10 * * * *", zone = "Asia/Kolkata")
    public void scheduled() {
        // Only the live server sends by itself, never a developer's computer
        if (!environment.acceptsProfiles(Profiles.of("prod"))) return;
        sendIfDue().subscribe(null, e -> LOG.error("[LeadBackup] Daily backup failed: {}", e.getMessage(), e));
    }

    /** Sends yesterday's backup when it is due and was not sent yet. True when an email went out. */
    Mono<Boolean> sendIfDue() {
        ZonedDateTime now = clock.instant().atZone(LeadBackupWorkbook.IST);
        if (now.toLocalTime().isBefore(FIRST_TRY)) return Mono.just(false);
        LocalDate day = now.toLocalDate().minusDays(1);
        return Mono.zip(settings.get(ENABLED), emails())
            .filter(t -> "true".equals(t.getT1()) && !t.getT2().isEmpty())
            .flatMap(t -> claim(day).flatMap(id -> deliver(id, day, t.getT2())))
            .map(entry -> "SENT".equals(entry.status()))
            .defaultIfEmpty(false);
    }

    /** Admin pressed "Send now": today's leads so far, without touching the daily one. */
    public Mono<Entry> sendNow() {
        LocalDate today = LocalDate.ofInstant(clock.instant(), LeadBackupWorkbook.IST);
        return emails()
            .flatMap(to -> {
                if (to.isEmpty()) return Mono.error(new IllegalArgumentException("Add an email ID first"));
                return db
                    .sql(
                        "INSERT INTO lead_backup_log (backup_date, kind, status) SELECT :d, 'MANUAL', 'SENDING' WHERE NOT EXISTS " +
                        "(SELECT 1 FROM lead_backup_log WHERE kind = 'MANUAL' AND started_at > now() - interval '1 minute') RETURNING id"
                    )
                    .bind("d", today)
                    .map(row -> row.get("id", Long.class))
                    .one()
                    .switchIfEmpty(Mono.error(new IllegalArgumentException("A backup was just sent. Please wait one minute.")))
                    // Runs to its end even when the admin closes the page
                    .flatMap(id -> Mono.fromFuture(() -> deliver(id, today, to).toFuture(), true));
            });
    }

    public Mono<Settings> getSettings() {
        Mono<List<Entry>> history = db
            .sql(
                "SELECT backup_date, kind, status, total_leads, new_leads, recipients, error, COALESCE(finished_at, started_at) AS at " +
                "FROM lead_backup_log WHERE status <> 'SKIPPED' ORDER BY started_at DESC LIMIT 15"
            )
            .map(LeadBackupService::toEntry)
            .all()
            .collectList();
        return Mono.zip(settings.get(ENABLED), emails(), history).map(t -> new Settings("true".equals(t.getT1()), t.getT2(), t.getT3()));
    }

    public Mono<Settings> saveSettings(boolean enabled, List<String> emails) {
        List<String> clean = emails == null
            ? List.of()
            : emails.stream().filter(e -> e != null && !e.isBlank()).map(e -> e.trim().toLowerCase(Locale.ROOT)).distinct().toList();
        for (String email : clean) {
            if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
                return Mono.error(new IllegalArgumentException("This email ID is not correct: " + email));
            }
        }
        if (clean.size() > MAX_EMAILS) return Mono.error(new IllegalArgumentException("Up to " + MAX_EMAILS + " email IDs"));
        if (enabled && clean.isEmpty()) return Mono.error(new IllegalArgumentException("Add an email ID first"));
        return settings
            .put(EMAILS, String.join(",", clean))
            .then(settings.put(ENABLED, String.valueOf(enabled)))
            .then(Mono.defer(this::getSettings));
    }

    private Mono<List<String>> emails() {
        return settings.get(EMAILS).map(v -> Arrays.stream(v.split(",")).map(String::trim).filter(e -> !e.isEmpty()).toList());
    }

    /** The row id when this call may send the day; empty when it was sent, is being sent, or failed too often. */
    private Mono<Long> claim(LocalDate day) {
        return db
            .sql(
                "INSERT INTO lead_backup_log AS b (backup_date, kind, status) VALUES (:d, 'DAILY', 'SENDING') " +
                "ON CONFLICT (backup_date) WHERE kind = 'DAILY' DO UPDATE SET status = 'SENDING', attempts = b.attempts + 1, started_at = now() " +
                "WHERE b.attempts < " + MAX_ATTEMPTS + " AND (b.status = 'FAILED' " +
                "OR (b.status = 'SENDING' AND b.started_at < now() - interval '30 minutes')) RETURNING id"
            )
            .bind("d", day)
            .map(row -> row.get("id", Long.class))
            .one();
    }

    private Mono<Entry> deliver(Long id, LocalDate day, List<String> to) {
        return Mono.zip(leads.findAllForBackup().collectList(), staffNames())
            .flatMap(t -> Mono.fromCallable(() -> email(day, to, t.getT1(), t.getT2())).subscribeOn(Schedulers.boundedElastic()))
            .map(sent -> new Outcome(sent, null))
            .onErrorResume(e -> {
                LOG.warn("[LeadBackup] Backup of {} not sent: {}", day, e.getMessage());
                return Mono.just(new Outcome(null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            })
            // Kept apart from sending: a database hiccup here must not mark an email that went out as failed, or it is sent again
            .flatMap(o ->
                Mono.defer(() -> finish(id, o.sent() == null ? "FAILED" : "SENT", o.sent(), to, o.error()))
                    .retryWhen(Retry.backoff(8, Duration.ofSeconds(1)).maxBackoff(Duration.ofMinutes(1)))
            );
    }

    private Sent email(LocalDate day, List<String> to, List<LeadDetailedDTO> all, Map<String, String> names) throws Exception {
        Instant from = day.atStartOfDay(LeadBackupWorkbook.IST).toInstant();
        Instant until = day.plusDays(1).atStartOfDay(LeadBackupWorkbook.IST).toInstant();
        List<LeadDetailedDTO> fresh = all
            .stream()
            .filter(l -> {
                Instant at = LeadBackupWorkbook.receivedAt(l);
                return at != null && !at.isBefore(from) && at.isBefore(until);
            })
            .toList();
        byte[] file = LeadBackupWorkbook.create(all, fresh, day, names);
        String subject = "Lead backup - " + DAY.format(day) + " (" + all.size() + " leads, " + fresh.size() + " new)";

        MimeMessage message = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
        helper.setFrom(new InternetAddress(mailUsername, "SSA Saleshub", StandardCharsets.UTF_8.name()));
        helper.setTo(to.toArray(String[]::new));
        helper.setSubject(subject);
        helper.setText(body(day, all.size(), fresh), true);
        helper.addAttachment(
            "SSA-Leads-" + DAY.format(day).replace(' ', '-') + ".xlsx",
            new ByteArrayResource(file),
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        );
        String recipients = String.join(", ", to);
        try {
            mailSender.send(message);
        } catch (Exception e) {
            notificationLog.record(NotificationLogService.EMAIL, "LEAD_BACKUP", recipients, subject, null, NotificationLogService.FAILED, e.getMessage(), null, null);
            throw e;
        }
        notificationLog.record(NotificationLogService.EMAIL, "LEAD_BACKUP", recipients, subject, null, NotificationLogService.SENT, null, null, null);
        LOG.info("[LeadBackup] Backup of {} sent: {} leads, {} new", day, all.size(), fresh.size());
        return new Sent(all.size(), fresh.size());
    }

    private static String body(LocalDate day, int total, List<LeadDetailedDTO> fresh) {
        Map<String, Integer> byCategory = new TreeMap<>();
        fresh.forEach(l -> byCategory.merge(LeadBackupWorkbook.category(l), 1, Integer::sum));
        StringBuilder rows = new StringBuilder();
        byCategory.forEach((name, count) -> rows.append(row(name, count)));
        return (
            "<div style=\"font-family:Arial,sans-serif;font-size:14px;color:#1c1e21;line-height:1.5\">" +
            "<p>Hello,</p><p>The lead backup for <b>" + DAY.format(day) + "</b> is attached as an Excel file.</p>" +
            "<table style=\"border-collapse:collapse;font-size:14px\">" + row("All leads", total) + row("New leads on this day", fresh.size()) + "</table>" +
            (rows.isEmpty() ? "" : "<p style=\"margin-bottom:4px\"><b>New leads by category</b></p><table style=\"border-collapse:collapse;font-size:14px\">" + rows + "</table>") +
            "<p>The file has two sheets: all leads as they are now, and the new leads of this day.</p>" +
            "<p style=\"color:#6b6f76;font-size:12px\">This file has customer details. Please do not forward it.</p></div>"
        );
    }

    private static String row(String name, int count) {
        return "<tr><td style=\"padding:3px 24px 3px 0\">" + HtmlUtils.htmlEscape(name) + "</td><td style=\"padding:3px 0\"><b>" + count + "</b></td></tr>";
    }

    private Mono<Entry> finish(Long id, String status, Sent sent, List<String> to, String error) {
        DatabaseClient.GenericExecuteSpec spec = db
            .sql(
                "UPDATE lead_backup_log SET status = :s, total_leads = :t, new_leads = :n, recipients = :r, error = :e, finished_at = now() " +
                "WHERE id = :id RETURNING backup_date, kind, status, total_leads, new_leads, recipients, error, finished_at AS at"
            )
            .bind("s", status)
            .bind("r", String.join(", ", to))
            .bind("id", id);
        spec = sent == null ? spec.bindNull("t", Integer.class).bindNull("n", Integer.class) : spec.bind("t", sent.total()).bind("n", sent.fresh());
        spec = error == null ? spec.bindNull("e", String.class) : spec.bind("e", error.length() > 500 ? error.substring(0, 500) : error);
        return spec.map(LeadBackupService::toEntry).one();
    }

    private Mono<Map<String, String>> staffNames() {
        return db
            .sql("SELECT LOWER(login) AS login, TRIM(CONCAT_WS(' ', first_name, last_name)) AS name FROM jhi_user")
            .map(row -> new String[] { row.get("login", String.class), row.get("name", String.class) })
            .all()
            .filter(u -> u[1] != null && !u[1].isBlank())
            .collectMap(u -> u[0], u -> u[1]);
    }

    private static Entry toEntry(Readable row) {
        OffsetDateTime at = row.get("at", OffsetDateTime.class);
        return new Entry(
            row.get("backup_date", LocalDate.class),
            "MANUAL".equals(row.get("kind", String.class)),
            row.get("status", String.class),
            row.get("total_leads", Integer.class),
            row.get("new_leads", Integer.class),
            row.get("recipients", String.class),
            row.get("error", String.class),
            at == null ? null : at.toInstant()
        );
    }

    /** The same mail account, but with more time: a file takes longer to send than a short message. */
    private static JavaMailSender patient(JavaMailSender sender) {
        if (!(sender instanceof JavaMailSenderImpl from)) return sender;
        JavaMailSenderImpl to = new JavaMailSenderImpl();
        to.setHost(from.getHost());
        to.setPort(from.getPort());
        to.setProtocol(from.getProtocol());
        to.setUsername(from.getUsername());
        to.setPassword(from.getPassword());
        to.setDefaultEncoding(from.getDefaultEncoding());
        Properties properties = new Properties();
        properties.putAll(from.getJavaMailProperties());
        properties.put("mail.smtp.connectiontimeout", "20000");
        properties.put("mail.smtp.timeout", "60000");
        properties.put("mail.smtp.writetimeout", "60000");
        to.setJavaMailProperties(properties);
        return to;
    }
}
