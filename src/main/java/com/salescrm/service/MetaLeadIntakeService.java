package com.salescrm.service;

import com.salescrm.config.FacebookProperties;
import com.salescrm.domain.CrmNotification;
import com.salescrm.service.MetaLeadInboxService.Item;
import com.salescrm.service.client.FacebookGraphApiClient;
import com.salescrm.service.dto.facebook.FacebookWebhookPayloadDTO;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Makes sure no Meta lead is lost.
 * <ol>
 *   <li>A lead id from the webhook is stored first; only then is Meta told "received".</li>
 *   <li>Stored ids are turned into leads one by one and tried again until it works, also after a restart.</li>
 *   <li>At start and every 15 minutes Meta is asked for recent leads, and the missing ones are stored too.</li>
 *   <li>When this keeps failing (an expired token, for example) the admins are told, at most once a day.</li>
 * </ol>
 */
@Service
public class MetaLeadIntakeService {

    private static final Logger LOG = LoggerFactory.getLogger(MetaLeadIntakeService.class);

    private static final Duration LOOK_BACK = Duration.ofDays(3);
    /** Meta deletes leads after 90 days. */
    private static final Duration LONGEST_LOOK_BACK = Duration.ofDays(85);
    private static final Pattern META_MESSAGE = Pattern.compile("\"message\"\\s*:\\s*\"([^\"]+)\"");

    private final MetaLeadInboxService inbox;
    private final FacebookLeadService leadService;
    private final FacebookGraphApiClient metaClient;
    private final FacebookProperties properties;
    private final LeadAudienceService audience;
    private final CrmNotificationService notifications;
    private final FirebasePushNotificationService push;
    private final boolean checkEnabled;

    private final AtomicBoolean saving = new AtomicBoolean();
    private final AtomicBoolean checking = new AtomicBoolean();
    /** Failed checks in a row; a single one is not worth an alert. */
    private volatile int failedChecks;

    public MetaLeadIntakeService(
        MetaLeadInboxService inbox,
        FacebookLeadService leadService,
        FacebookGraphApiClient metaClient,
        FacebookProperties properties,
        LeadAudienceService audience,
        CrmNotificationService notifications,
        FirebasePushNotificationService push,
        @Value("${application.facebook.missed-lead-check:false}") boolean checkEnabled
    ) {
        this.inbox = inbox;
        this.leadService = leadService;
        this.metaClient = metaClient;
        this.properties = properties;
        this.audience = audience;
        this.notifications = notifications;
        this.push = push;
        this.checkEnabled = checkEnabled;
    }

    /** Stores every lead id of a webhook call. Fails when the database does, so Meta sends it again. */
    public Mono<Void> store(FacebookWebhookPayloadDTO payload) {
        List<Mono<Boolean>> inserts = new ArrayList<>();
        if (payload.getEntry() != null) {
            for (FacebookWebhookPayloadDTO.Entry entry : payload.getEntry()) {
                if (entry.getChanges() == null) continue;
                for (FacebookWebhookPayloadDTO.Change change : entry.getChanges()) {
                    FacebookWebhookPayloadDTO.LeadgenValue v = change.getValue();
                    if (!"leadgen".equalsIgnoreCase(change.getField()) || v == null || isBlank(v.getLeadgenId())) continue;
                    String page = isBlank(v.getPageId()) ? entry.getId() : v.getPageId();
                    inserts.add(inbox.add(v.getLeadgenId().trim(), page, v.getAdId(), v.getFormId(), "WEBHOOK"));
                }
            }
        }
        return Flux.concat(inserts).then();
    }

    /** Start saving stored leads in the background. */
    public void wake() {
        saveWaiting()
            .subscribeOn(Schedulers.boundedElastic())
            .subscribe(null, e -> LOG.error("Saving Meta leads stopped: {}", e.getMessage()));
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 15_000)
    public void saveWaitingOnSchedule() {
        wake();
    }

    /** Saves the waiting leads one after the other, so the same lead is never saved twice at once. */
    Mono<Void> saveWaiting() {
        return Mono.defer(() -> {
            if (!saving.compareAndSet(false, true)) {
                return Mono.empty();
            }
            AtomicBoolean more = new AtomicBoolean();
            return Mono.defer(() -> {
                more.set(false);
                return inbox
                    .nextDue()
                    .flatMap(item -> {
                        more.set(true);
                        return save(item);
                    });
            })
                .repeat(more::get)
                .then()
                .doFinally(s -> saving.set(false));
        });
    }

    private Mono<Void> save(Item item) {
        return Mono.defer(() -> leadService.processLead(item.leadgenId(), item.pageId(), item.adId(), item.formId()))
            .map(lead -> "SAVED")
            .defaultIfEmpty("SKIPPED")
            .flatMap(status -> inbox.markDone(item.leadgenId(), status))
            .onErrorResume(e -> {
                LOG.warn("Meta lead {} not saved yet (attempt {}): {}", item.leadgenId(), item.attempts() + 1, reason(e));
                return inbox.markFailed(item.leadgenId(), reason(e));
            });
    }

    @Scheduled(fixedDelay = 900_000, initialDelay = 45_000)
    public void checkOnSchedule() {
        if (!checkEnabled || !checking.compareAndSet(false, true)) {
            return;
        }
        findMissed()
            .onErrorResume(e -> Mono.just(reason(e)))
            .flatMap(this::alertIfNeeded)
            .doFinally(s -> checking.set(false))
            .subscribeOn(Schedulers.boundedElastic())
            .subscribe(null, e -> LOG.error("Missed Meta lead check failed: {}", e.getMessage()));
    }

    /** Stores recent leads the CRM never got. Gives the problem text, or "" when every page could be read. */
    Mono<String> findMissed() {
        Instant started = Instant.now();
        return Mono.zip(
            inbox.moment(MetaLeadInboxService.CHECK_FROM).defaultIfEmpty(started.minus(LOOK_BACK)),
            inbox.moment(MetaLeadInboxService.LAST_CHECK).defaultIfEmpty(started),
            pages()
        ).flatMap(t -> {
            Instant since = since(started, t.getT1(), t.getT2());
            return Flux.fromIterable(t.getT3())
                .concatMap(page -> checkPage(page, since))
                .collectList()
                .flatMap(results -> {
                    wake();
                    String problem = results.stream().filter(r -> !r.isEmpty()).findFirst().orElse("");
                    if (!problem.isEmpty()) {
                        return Mono.just(problem);
                    }
                    LOG.info("Missed Meta lead check done: {} page(s) read, leads since {}", results.size(), since);
                    return inbox.saveMoment(MetaLeadInboxService.LAST_CHECK, started).thenReturn("");
                });
        });
    }

    /** Three days back, or back to the last good check when that is longer ago. */
    static Instant since(Instant now, Instant checkFrom, Instant lastGood) {
        Instant since = now.minus(LOOK_BACK);
        Instant beforeLastGood = lastGood.minus(Duration.ofHours(1));
        if (beforeLastGood.isBefore(since)) since = beforeLastGood;
        if (since.isBefore(now.minus(LONGEST_LOOK_BACK))) since = now.minus(LONGEST_LOOK_BACK);
        return since.isBefore(checkFrom) ? checkFrom : since;
    }

    private Mono<Set<String>> pages() {
        List<String> pages = new ArrayList<>();
        for (FacebookProperties.MetaAccountConfig account : properties.getAccounts()) {
            if (account == null) continue;
            if (account.getPageId() != null) pages.addAll(List.of(account.getPageId().split(",")));
            if (account.getPageIds() != null) pages.addAll(account.getPageIds());
        }
        return inbox
            .knownPages()
            .collectList()
            .map(known -> {
                pages.addAll(known);
                Set<String> clean = new LinkedHashSet<>();
                pages.stream().filter(Objects::nonNull).map(String::trim).filter(MetaLeadIntakeService::isMetaId).forEach(clean::add);
                return clean;
            });
    }

    private Mono<String> checkPage(String page, Instant since) {
        String token = properties.resolvePageAccessToken(page);
        if (isBlank(token)) {
            return Mono.just("No Meta token for page " + page);
        }
        List<String> problems = new ArrayList<>();
        // The page's own list also has brand-new forms; forms we know still work when that list is not allowed
        Mono<List<String>> listed = metaClient
            .getActiveFormIds(page, token)
            .collectList()
            .onErrorResume(e -> {
                LOG.warn("Could not list the Meta forms of page {}: {}", page, reason(e));
                problems.add(reason(e));
                return Mono.just(List.of());
            });
        return Mono.zip(listed, inbox.recentForms(page).collectList()).flatMap(t -> {
            Set<String> forms = new LinkedHashSet<>(t.getT1());
            t.getT2().stream().filter(MetaLeadIntakeService::isMetaId).forEach(forms::add);
            if (!forms.isEmpty()) problems.clear();
            return Flux.fromIterable(forms)
                .concatMap(form -> checkForm(page, form, since, token, problems))
                .then(Mono.fromSupplier(() -> problems.isEmpty() ? "" : problems.get(0)));
        });
    }

    private Mono<Void> checkForm(String page, String form, Instant since, String token, List<String> problems) {
        return metaClient
            .getLeadsSince(form, since, token)
            .concatMap(lead ->
                inbox
                    .add(lead.id(), page, lead.adId(), form, "CHECK")
                    .filter(isNew -> isNew)
                    .doOnNext(n -> LOG.warn("Meta lead {} (form {}) was missing in the CRM, adding it now", lead.id(), form))
            )
            .then()
            .onErrorResume(e -> {
                LOG.warn("Could not read leads of Meta form {}: {}", form, reason(e));
                problems.add(reason(e));
                return Mono.empty();
            });
    }

    private Mono<Void> alertIfNeeded(String checkProblem) {
        failedChecks = checkProblem.isEmpty() ? 0 : failedChecks + 1;
        Mono<String> problem = failedChecks >= 2 ? Mono.just(checkProblem) : inbox.stuckReason();
        return problem.flatMap(text ->
            inbox
                .moment(MetaLeadInboxService.LAST_ALERT)
                .defaultIfEmpty(Instant.EPOCH)
                .filter(last -> last.isBefore(Instant.now().minus(Duration.ofHours(24))))
                .flatMap(last -> inbox.saveMoment(MetaLeadInboxService.LAST_ALERT, Instant.now()).then(tellAdmins(text)))
        );
    }

    private Mono<Void> tellAdmins(String problem) {
        LOG.error("Meta leads are not coming in: {}", problem);
        String title = "Meta leads are not coming in";
        String shortProblem = problem.length() > 120 ? problem.substring(0, 120) : problem;
        String body = "Reason: " + shortProblem + ". Missing leads are added by themselves once this is fixed. If it is about a token, renew the Meta token.";
        String reference = "meta-leads-" + Instant.now().getEpochSecond();
        return audience
            .recipientsFor(Set.of())
            .concatMap(admin -> {
                push.sendPushNotification(admin.login(), title, body, Map.of("type", "SYSTEM", "route", "/notifications"));
                CrmNotification n = new CrmNotification();
                n.setUserId(admin.login().toLowerCase());
                n.setTitle(title);
                n.setMessage(body);
                n.setType("SYSTEM");
                n.setReferenceId(reference);
                n.setReferenceType("SYSTEM");
                n.setIsRead(Boolean.FALSE);
                n.setCreatedAt(Instant.now());
                return notifications.createNotification(n).onErrorResume(e -> Mono.empty());
            })
            .then();
    }

    /** Meta's own sentence when there is one; never with a token in it. */
    static String reason(Throwable e) {
        String text = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        Matcher m = META_MESSAGE.matcher(text);
        if (m.find()) text = m.group(1);
        text = text.replaceAll("access_token=[^&\\s\"']+", "access_token=REDACTED");
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    private static boolean isMetaId(String id) {
        return id != null && id.matches("\\d{5,30}");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
