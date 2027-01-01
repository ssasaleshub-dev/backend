package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.salescrm.domain.CallLog;
import com.salescrm.repository.CallLogRepository;
import com.salescrm.security.AuthoritiesConstants;
import com.salescrm.web.rest.CallRecordingDownloadResource;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

class CallRecordingDownloadServiceTest {

    private final CallLogRepository calls = mock(CallLogRepository.class);
    private final S3AsyncClient storage = mock(S3AsyncClient.class);
    private final S3Presigner signer = S3Presigner.builder()
        .region(Region.of("auto"))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("a", "b")))
        .build();
    private final CallRecordingDownloadService service = new CallRecordingDownloadService(calls, storage, signer, "bucket");

    private static CallLog call(String url, String key) {
        CallLog call = new CallLog();
        call.setId(7L);
        call.setRecordingUrl(url);
        call.setRecordingKey(key);
        call.setStartedAt(Instant.parse("2026-12-30T10:40:00Z"));
        return call;
    }

    @SuppressWarnings("unchecked")
    private void stored(CompletableFuture<HeadObjectResponse> answer) {
        when(storage.headObject(any(Consumer.class))).thenReturn(answer);
    }

    @Test
    void theLinkSavesTheFileAndEndsSoon() {
        when(calls.findById(7L)).thenReturn(Mono.just(call("https://x/call-recordings/a.m4a", null)));
        stored(CompletableFuture.completedFuture(HeadObjectResponse.builder().build()));

        assertThat(service.linkFor(7L).block())
            .contains("call-recordings/a.m4a")
            .contains("X-Amz-Expires=300")
            .contains("attachment")
            .contains("call-2026-12-30_16-10.m4a");
    }

    @Test
    void knowsTheFolderOfBothBuckets() {
        assertThat(CallRecordingDownloadService.keyOf(call("https://x/call-recording/a.m4a", null))).isEqualTo("call-recording/a.m4a");
        assertThat(CallRecordingDownloadService.keyOf(call("https://x/y", "call-recording/a.m4a"))).isEqualTo("call-recording/a.m4a");
        assertThat(CallRecordingDownloadService.keyOf(call("https://x/call-recordings/a.m4a", null))).isEqualTo("call-recordings/a.m4a");
    }

    @Test
    void onlyRecordingsCanBeDownloaded() {
        assertThat(CallRecordingDownloadService.keyOf(call("https://x/y", "documents/passport.pdf"))).isNull();
        assertThat(CallRecordingDownloadService.keyOf(call("https://x/y", "call-recordings/../documents/a.pdf"))).isNull();
        assertThat(CallRecordingDownloadService.keyOf(call("https://x/documents/a.pdf", null))).isNull();
        assertThat(CallRecordingDownloadService.keyOf(call(null, "call-recordings/a.m4a"))).isNull();
    }

    @Test
    void saysWhenTheRecordingIsGone() {
        when(calls.findById(1L)).thenReturn(Mono.empty());
        assertThatThrownBy(() -> service.linkFor(1L).block()).isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        when(calls.findById(7L)).thenReturn(Mono.just(call("https://x/call-recordings/a.m4a", null)));
        stored(CompletableFuture.failedFuture(NoSuchKeyException.builder().build()));
        assertThatThrownBy(() -> service.linkFor(7L).block()).isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void onlyForTheSuperAdmin() throws Exception {
        assertThat(
            CallRecordingDownloadResource.class.getMethod("getRecordingLink", Long.class).getAnnotation(PreAuthorize.class).value()
        ).isEqualTo("hasAuthority(\"" + AuthoritiesConstants.SUPER_ADMIN + "\")");
    }
}
