package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

class FileStorageServiceTest {

    private static final int PIECE = 8 * 1024;

    private final S3AsyncClient s3 = mock(S3AsyncClient.class);
    private final AtomicLong stored = new AtomicLong();
    private FileStorageService service;

    @BeforeEach
    void setUp() {
        service = new FileStorageService(s3);
        ReflectionTestUtils.setField(service, "bucketName", "bucket");
        ReflectionTestUtils.setField(service, "publicDomain", "https://files.example.test/");
        when(s3.putObject(any(PutObjectRequest.class), any(AsyncRequestBody.class))).thenAnswer(call ->
            Flux.from(call.<AsyncRequestBody>getArgument(1))
                .doOnNext(part -> stored.addAndGet(part.remaining()))
                .then()
                .toFuture()
                .thenApply(done -> PutObjectResponse.builder().build())
        );
    }

    private static FilePart recording(long size) {
        FilePart part = mock(FilePart.class);
        when(part.filename()).thenReturn("Call 1.m4a");
        Flux<DataBuffer> content = Flux.range(0, (int) ((size + PIECE - 1) / PIECE)).map(i ->
            DefaultDataBufferFactory.sharedInstance.wrap(new byte[(int) Math.min(PIECE, size - (long) i * PIECE)])
        );
        when(part.content()).thenReturn(content);
        return part;
    }

    private static Set<Path> tempFiles() throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(f -> f.getFileName().toString().matches("upload-.*\\.tmp")).collect(Collectors.toSet());
        }
    }

    @Test
    void storesAFileOfExactlyTheLargestSizeAndLeavesNoTemporaryFile() throws IOException {
        Set<Path> before = tempFiles();
        long size = FileStorageService.MAX_UPLOAD_BYTES;

        var saved = service.uploadFile(recording(size), "call-recordings").block();

        assertThat(saved.fileSize()).isEqualTo(size).isEqualTo(50L * 1024 * 1024);
        assertThat(stored.get()).isEqualTo(size);
        assertThat(saved.fileName()).isEqualTo("Call 1.m4a");
        assertThat(saved.url()).startsWith("https://files.example.test/call-recording/").endsWith(".m4a");
        assertThat(tempFiles()).isEqualTo(before);
    }

    @Test
    void everyKindOfFileHasItsFolder() {
        Map.of(
            "call-recordings",
            "call-recording/",
            "documents",
            "client-documents/",
            "chat",
            "chat-files/",
            "tones",
            "reminder-tones/"
        ).forEach((asked, folder) -> {
            var saved = service.uploadFile(recording(10), asked).block();
            assertThat(saved.key()).startsWith(folder);
            assertThat(saved.url()).isEqualTo("https://files.example.test/" + saved.key());
        });
        assertThatThrownBy(() -> service.uploadFile(recording(10), "other").block()).hasMessageContaining("Unknown upload folder");
    }

    @Test
    void refusesOneByteMoreAndLeavesNoTemporaryFile() throws IOException {
        Set<Path> before = tempFiles();

        assertThatThrownBy(() -> service.uploadFile(recording(FileStorageService.MAX_UPLOAD_BYTES + 1), "call-recordings").block())
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE))
            .hasMessageContaining("50 MB");

        verifyNoInteractions(s3);
        assertThat(tempFiles()).isEqualTo(before);
    }

    @Test
    void asksWithTheHashOfTheContentAndStoresNothingWhenToldNotTo() throws Exception {
        Set<Path> before = tempFiles();
        long size = 3 * PIECE + 5;
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[(int) size]));

        var saved = service.uploadFile(recording(size), "call-recordings", (hash, length) -> {
            assertThat(hash).isEqualTo(expected);
            assertThat(length).isEqualTo(size);
            return Mono.just(false);
        });

        assertThat(saved.block()).isNull();
        verifyNoInteractions(s3);
        assertThat(tempFiles()).isEqualTo(before);
    }

    @Test
    void failsAndCleansUpWhenTheStorageFails() throws IOException {
        Set<Path> before = tempFiles();
        when(s3.putObject(any(PutObjectRequest.class), any(AsyncRequestBody.class))).thenReturn(
            CompletableFuture.failedFuture(new IllegalStateException("storage down"))
        );

        assertThatThrownBy(() -> service.uploadFile(recording(100), "call-recordings").block()).hasMessageContaining("storage down");

        assertThat(tempFiles()).isEqualTo(before);
    }
}
