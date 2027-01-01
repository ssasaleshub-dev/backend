package com.salescrm.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Call recordings and client documents cannot be opened by their saved link. Whoever may see them in the CRM gets a signed
 * link, which stops working by itself. Only the saved link is ever kept in the database. Nothing here asks the storage.
 */
@Service
public class PrivateFileLinks {

    /** With the folder names of the bucket used until January 2027. */
    private static final Pattern PRIVATE = Pattern.compile("(call-recordings?|client-documents|documents)/[^?#]+");
    private static final Duration VALID = Duration.ofHours(12);
    /** The same link is given out again for this long: a new one would stop a recording that is being played. */
    private static final Duration REUSED = Duration.ofHours(6);
    private static final int MOST = 5000;

    private record Link(String url, Instant reuseUntil) {}

    private final S3Presigner signer;
    private final String bucket;
    private final String saved;
    private final String signed;
    private final Map<String, Link> links = new ConcurrentHashMap<>();

    public PrivateFileLinks(
        S3Presigner signer,
        @Value("${cloudflare.r2.endpoint}") String endpoint,
        @Value("${cloudflare.r2.bucket-name}") String bucket,
        @Value("${cloudflare.r2.public-domain}") String publicDomain
    ) {
        this.signer = signer;
        this.bucket = bucket;
        this.saved = publicDomain.replaceAll("/+$", "") + "/";
        this.signed = endpoint.replaceAll("/+$", "") + "/" + bucket + "/";
    }

    /** The link to open a file with. Any other address stays as it is. */
    public String toOpen(String url) {
        if (url == null || !url.startsWith(saved)) return url;
        String key = url.substring(saved.length());
        if (!PRIVATE.matcher(key).matches()) return url;
        Instant now = Instant.now();
        if (links.size() >= MOST) links.clear();
        return links.compute(key, (k, old) -> old != null && now.isBefore(old.reuseUntil()) ? old : new Link(sign(k), now.plus(REUSED))).url();
    }

    /** The link to save, also when an app sends back one that was made to open the file. */
    public String toSave(String url) {
        return url == null || !url.startsWith(signed) ? url : saved + url.substring(signed.length()).replaceFirst("[?#].*$", "");
    }

    private String sign(String key) {
        return signer.presignGetObject(p -> p.signatureDuration(VALID).getObjectRequest(r -> r.bucket(bucket).key(key))).url().toString();
    }
}
