package com.salescrm.service;

import com.salescrm.domain.CrmNotification;
import com.salescrm.security.LeadAccessScope;
import com.salescrm.service.SupportStaffService.LeadRow;
import com.salescrm.service.SupportStaffService.SupportPerson;
import com.salescrm.service.dto.LeadActivityDTO;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Gives leads to a support person, or takes them back. Allowed for admins and for the lead's responsible person,
 * and only with a support person who works under that responsible person.
 */
@Service
public class LeadSupportService {

    private static final Logger LOG = LoggerFactory.getLogger(LeadSupportService.class);
    public static final int MAX_LEADS = 1000;

    private final SupportStaffService support;
    private final LeadAccessService access;
    private final LeadActivityService activities;
    private final CrmNotificationService notifications;
    private final FirebasePushNotificationService push;

    public LeadSupportService(
        SupportStaffService support,
        LeadAccessService access,
        LeadActivityService activities,
        CrmNotificationService notifications,
        FirebasePushNotificationService push
    ) {
        this.support = support;
        this.access = access;
        this.activities = activities;
        this.notifications = notifications;
        this.push = push;
    }

    /** updated: leads that are now as asked; skipped: leads this user may not give to this person. */
    public record Result(int updated, int skipped) {}

    /** The support people this user can give leads to: all for admins, their own for staff, themselves for support staff. */
    public Mono<List<SupportPerson>> choices() {
        return access.currentScope().flatMap(scope -> {
            String me = SupportStaffService.clean(scope.getLogin());
            return support
                .people()
                .filter(p -> scope.isAdmin() || (scope.isSupport() ? p.login().equals(me) : p.staffLogin().equals(me)))
                .collectList();
        });
    }

    /** Who is on the leads, for those who may look at all of them. */
    public Mono<List<SupportStaffService.LeadPerson>> peopleOnLeads() {
        return access.requireSeesAllLeads().then(Mono.defer(() -> support.peopleOnLeads().collectList()));
    }

    /** @param login the support person; blank takes the leads back */
    public Mono<Result> assign(Collection<Long> leadIds, String login) {
        String to = SupportStaffService.clean(login);
        return access.currentScope().flatMap(scope -> {
            if (scope.isSupport() || scope.getLogin().isEmpty()) {
                return Mono.error(new AccessDeniedException("Support staff cannot give leads to others"));
            }
            return support
                .people()
                .collectMap(SupportPerson::login)
                .flatMap(people -> {
                    SupportPerson person = people.get(to);
                    if (!to.isEmpty() && person == null) {
                        return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "This support staff member is not available"));
                    }
                    if (person != null && !scope.isAdmin() && !person.staffLogin().equals(SupportStaffService.clean(scope.getLogin()))) {
                        return Mono.error(new AccessDeniedException("This support staff member does not work under you"));
                    }
                    return support
                        .leads(leadIds)
                        .collectList()
                        .flatMap(leads -> {
                            List<LeadRow> allowed = leads.stream().filter(l -> allowed(scope, l, person)).toList();
                            List<LeadRow> changed = allowed.stream().filter(l -> !to.equals(SupportStaffService.clean(l.support()))).toList();
                            Result result = new Result(allowed.size(), leadIds.size() - allowed.size());
                            return save(changed, person, scope.getLogin()).then(afterSave(changed, person, people, scope.getLogin())).thenReturn(result);
                        });
                });
        });
    }

    static boolean allowed(LeadAccessScope scope, LeadRow lead, SupportPerson person) {
        String responsible = SupportStaffService.clean(lead.assignedTo());
        if (!scope.canAccess(lead.id(), lead.visaType(), lead.assignedTo(), lead.created())) return false;
        if (!scope.isAdmin() && !responsible.equals(SupportStaffService.clean(scope.getLogin()))) return false;
        return person == null || person.staffLogin().equals(responsible);
    }

    private Mono<Void> save(List<LeadRow> changed, SupportPerson person, String by) {
        if (changed.isEmpty()) return Mono.empty();
        List<Long> ids = changed.stream().map(LeadRow::id).toList();
        return person == null ? support.takeBack(ids) : support.give(ids, person.login(), by);
    }

    /** The leads are saved by now; a problem here is only logged. */
    private Mono<Void> afterSave(List<LeadRow> changed, SupportPerson person, Map<String, SupportPerson> people, String by) {
        if (changed.isEmpty()) return Mono.empty();
        String to = person == null ? "Not assigned" : person.name();
        Mono<Void> log = Flux.fromIterable(changed)
            .concatMap(lead -> {
                SupportPerson old = people.get(SupportStaffService.clean(lead.support()));
                String from = old == null ? "Not assigned" : old.name();
                LeadActivityDTO act = new LeadActivityDTO();
                act.setLeadId(lead.id());
                act.setUserName(by);
                act.setActionType("DATA_MODIFY");
                act.setSummary("Support staff changed");
                act.setDetails(from + " to " + to);
                act.setFieldName("supportStaff");
                act.setOldValue(from);
                act.setNewValue(to);
                return activities.logActivity(act).then().onErrorResume(e -> warn("activity", e));
            })
            .then();
        Mono<Void> clean = support.removeAssignedMessages(changed.stream().map(LeadRow::id).toList()).onErrorResume(e -> warn("old messages", e));
        return log.then(clean).then(person == null ? Mono.empty() : Mono.defer(() -> tell(person.login(), changed)));
    }

    private Mono<Void> tell(String login, List<LeadRow> leads) {
        int count = leads.size();
        String title = count == 1 ? "New lead assigned to you" : count + " new leads assigned to you";
        String names = leads.stream().limit(3).map(l -> l.name() == null || l.name().isBlank() ? "Lead" : l.name().trim()).collect(Collectors.joining(", "));
        String body = count > 3 ? names + " and " + (count - 3) + " more" : names;
        String ref = count == 1 ? String.valueOf(leads.get(0).id()) : "support-" + System.currentTimeMillis();
        String refType = count == 1 ? "LEAD" : "LEAD_BATCH";

        Map<String, String> data = new HashMap<>();
        data.put("type", "LEAD_ASSIGNED");
        data.put("referenceId", ref);
        data.put("referenceType", refType);
        data.put("route", count == 1 ? "/leads/" + ref : "/leads");
        if (count == 1) data.put("leadId", ref);
        try {
            push.sendPushNotification(login, title, body, data);
        } catch (Exception e) {
            LOG.warn("Support staff push was not sent: {}", e.getMessage());
        }

        CrmNotification n = new CrmNotification();
        n.setUserId(login);
        n.setTitle(title);
        n.setMessage(body);
        n.setType("LEAD_ASSIGNED");
        n.setReferenceId(ref);
        n.setReferenceType(refType);
        n.setIsRead(Boolean.FALSE);
        n.setCreatedAt(Instant.now());
        return notifications.createNotification(n).then().onErrorResume(e -> warn("notification", e));
    }

    private static Mono<Void> warn(String what, Throwable e) {
        LOG.warn("Support staff {} was not saved: {}", what, e.getMessage());
        return Mono.empty();
    }
}
