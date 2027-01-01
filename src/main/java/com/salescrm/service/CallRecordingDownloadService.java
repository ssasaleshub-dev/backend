package com.salescrm.service;

import com.salescrm.domain.CallLog;
import com.salescrm.repository.CallLogRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** A link that saves a call recording as a file. It works for a few minutes; the file comes from the storage, not through this server. */
@Service
public class CallRecordingDownloadService {

    /** "call-recordings" was the name in the bucket used until January 2027. */
    private static final Pattern FOLDER = Pattern.compile("call-recordings?/");
    private static final Duration VALID = Duration.ofMinutes(5);
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm").withZone(ZoneId.of("Asia/Kolkata"));

    private final CallLogRepository calls;
    private final S3AsyncClient storage;
    private final S3Presigner signer;
    private final String bucket;

    public CallRecordingDownloadService(
        CallLogRepository calls,
        S3AsyncClient storage,
        S3Presigner signer,
        @Value("${cloudflare.r2.bucket-name}") String bucket
    ) {
        this.calls = calls;
        this.storage = storage;
        this.signer = signer;
        this.bucket = bucket;
    }

    public Mono<String> linkFor(Long callId) {
        return calls
            .findById(callId)
            .flatMap(call -> {
                String key = keyOf(call);
                return key == null ? Mono.empty() : exists(key).thenReturn(link(key, fileName(call, key)));
            })
            .switchIfEmpty(Mono.error(() -> gone()));
    }

    private Mono<Void> exists(String key) {
        return Mono.fromFuture(() -> storage.headObject(r -> r.bucket(bucket).key(key)))
            .onErrorMap(NoSuchKeyException.class, e -> gone())
            .then();
    }

    private String link(String key, String fileName) {
        return signer
            .presignGetObject(p ->
                p
                    .signatureDuration(VALID)
                    .getObjectRequest(r ->
                        r.bucket(bucket).key(key).responseContentDisposition("attachment; filename=\"" + fileName + "\"")
                    )
            )
            .url()
            .toString();
    }

    /** Only files of the recordings folder: the key comes from the phone app. */
    static String keyOf(CallLog call) {
        String url = call.getRecordingUrl();
        if (url == null || url.isBlank()) return null;
        String key = call.getRecordingKey() != null && !call.getRecordingKey().isBlank()
            ? call.getRecordingKey().trim()
            : keyIn(url);
        return key != null && FOLDER.matcher(key).lookingAt() && !key.contains("..") ? key : null;
    }

    /** The part of a recording's link that names the file in the bucket. */
    public static String keyIn(String url) {
        Matcher folder = FOLDER.matcher(url);
        return folder.find() ? url.substring(folder.start()) : null;
    }

    /** When the call was, without a name or number. */
    static String fileName(CallLog call, String key) {
        Instant at = call.getStartedAt() != null ? call.getStartedAt() : call.getEndedAt();
        String extension = key.substring(key.lastIndexOf('.') + 1).toLowerCase();
        return "call-" + (at == null ? call.getId() : NAME.format(at)) + (extension.matches("[a-z0-9]{2,5}") ? "." + extension : "");
    }

    private static ResponseStatusException gone() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "This recording is no longer stored.");
    }
}
