package com.salescrm.web.rest;

import com.salescrm.service.LeadAccessService;
import com.salescrm.service.LeadRecordService;
import com.salescrm.service.LeadRecordService.Document;
import com.salescrm.service.LeadRecordService.Email;
import com.salescrm.service.util.LeadIdCrypto;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * The documents and sent emails of a lead, for everyone who can open it. Every change answers with the whole list.
 */
@RestController
@RequestMapping("/api/leads/{id}")
public class LeadRecordResource {

    /** Older versions of the website kept the list in the browser and send it here in one go. */
    private static final int MOST = 500;
    private static final int LONGEST_URL = 1000;

    private final LeadRecordService records;
    private final LeadAccessService access;

    public LeadRecordResource(LeadRecordService records, LeadAccessService access) {
        this.records = records;
        this.access = access;
    }

    @GetMapping("/documents")
    public Mono<List<Document>> getDocuments(@PathVariable("id") String id) {
        return onLead(id, lead -> records.documents(lead).collectList());
    }

    @PostMapping("/documents")
    public Mono<List<Document>> addDocuments(@PathVariable("id") String id, @RequestBody List<Document> documents) {
        if (documents.size() > MOST || documents.stream().anyMatch(d -> d == null || !isWebAddress(d.url()))) {
            return wrong("These documents cannot be saved");
        }
        return onLead(id, lead -> records.addDocuments(lead, documents).then(Mono.defer(() -> records.documents(lead).collectList())));
    }

    @DeleteMapping("/documents/{documentId}")
    public Mono<List<Document>> removeDocument(@PathVariable("id") String id, @PathVariable("documentId") Long documentId) {
        return onLead(id, lead -> records.removeDocument(lead, documentId).then(Mono.defer(() -> records.documents(lead).collectList())));
    }

    @GetMapping("/emails")
    public Mono<List<Email>> getEmails(@PathVariable("id") String id) {
        return onLead(id, lead -> records.emails(lead).collectList());
    }

    @PostMapping("/emails")
    public Mono<List<Email>> addEmails(@PathVariable("id") String id, @RequestBody List<Email> emails) {
        if (emails.size() > MOST || emails.stream().anyMatch(Objects::isNull)) {
            return wrong("These emails cannot be saved");
        }
        return onLead(id, lead -> records.addEmails(lead, emails).then(Mono.defer(() -> records.emails(lead).collectList())));
    }

    /** People open these links, so nothing but a web address is taken. */
    private static boolean isWebAddress(String url) {
        return url != null && url.length() <= LONGEST_URL && (url.startsWith("https://") || url.startsWith("http://"));
    }

    private <T> Mono<T> onLead(String id, Function<Long, Mono<T>> work) {
        Long lead = LeadIdCrypto.decrypt(id);
        return lead == null
            ? Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND))
            : access.checkLeadAccess(lead).then(Mono.defer(() -> work.apply(lead)));
    }

    private static <T> Mono<T> wrong(String why) {
        return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, why));
    }
}
