package com.salescrm.web.rest;

import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.service.CallRecordingDownloadService;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Saving call recordings as files. */
@RestController
@RequestMapping("/api")
public class CallRecordingDownloadResource {

    private final CallRecordingDownloadService downloads;

    public CallRecordingDownloadResource(CallRecordingDownloadService downloads) {
        this.downloads = downloads;
    }

    /** {@code GET /api/call-logs/{callLogId}/recording-link} : A link that downloads the recording. Super admin only. */
    @GetMapping(value = "/call-logs/{callLogId}/recording-link", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")")
    public Mono<Map<String, String>> getRecordingLink(@PathVariable("callLogId") Long callLogId) {
        return downloads.linkFor(callLogId).map(url -> Map.of("url", url));
    }
}
