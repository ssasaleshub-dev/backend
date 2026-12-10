package com.salescrm.web.rest;

import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.service.NotificationLogService;
import java.time.Instant;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Read-only history of every notification sent. Super admins only. */
@RestController
@RequestMapping("/api/notification-log")
public class NotificationLogResource {

    private final NotificationLogService notificationLogService;

    public NotificationLogResource(NotificationLogService notificationLogService) {
        this.notificationLogService = notificationLogService;
    }

    @GetMapping("")
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")")
    public Mono<NotificationLogService.Result> search(
        @RequestParam(name = "from", required = false) Instant from,
        @RequestParam(name = "to", required = false) Instant to,
        @RequestParam(name = "channel", required = false) String channel,
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "search", required = false) String search,
        @RequestParam(name = "page", defaultValue = "0") int page,
        @RequestParam(name = "size", defaultValue = "50") int size
    ) {
        return notificationLogService.search(new NotificationLogService.Filter(from, to, channel, status, search), page, size);
    }

    /** What every staff member has scheduled. */
    @GetMapping("/reminders")
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")")
    public Mono<NotificationLogService.ReminderResult> reminders(
        @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "search", required = false) String search,
        @RequestParam(name = "page", defaultValue = "0") int page,
        @RequestParam(name = "size", defaultValue = "50") int size
    ) {
        return notificationLogService.reminders(from, to, status, search, page, size);
    }
}
