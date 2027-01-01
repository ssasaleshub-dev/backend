package com.salescrm.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@Service
public class FileStorageService {

    private final S3AsyncClient s3Client;

    @Value("${cloudflare.r2.bucket-name}")
    private String bucketName;

    @Value("${cloudflare.r2.public-domain}")
    private String publicDomain;

    public FileStorageService(S3AsyncClient s3Client) {
        this.s3Client = s3Client;
    }

    /** Largest upload accepted (bytes). */
    static final long MAX_UPLOAD_BYTES = 50L * 1024 * 1024;

    /** What the app calls a folder, and its name in the bucket. Anything else is rejected. */
    private static final java.util.Map<String, String> FOLDERS = java.util.Map.of(
        "call-recordings",
        "call-recording",
        "documents",
        "client-documents",
        "avatars",
        "staff-user-asserts",
        "chat",
        "chat-files",
        "tones",
        "reminder-tones",
        "uploads",
        "uploads"
    );

    /**
     * Allowed file extensions and the content type they are stored with. The type is decided here,
     * never taken from the client, so nothing can be served from the public bucket as a web page
     * or script (no .html, .svg, .js, etc.).
     */
    private static final java.util.Map<String, String> ALLOWED_TYPES = java.util.Map.ofEntries(
        java.util.Map.entry(".jpg", "image/jpeg"),
        java.util.Map.entry(".jpeg", "image/jpeg"),
        java.util.Map.entry(".png", "image/png"),
        java.util.Map.entry(".gif", "image/gif"),
        java.util.Map.entry(".webp", "image/webp"),
        java.util.Map.entry(".heic", "image/heic"),
        java.util.Map.entry(".mp4", "video/mp4"),
        java.util.Map.entry(".mov", "video/quicktime"),
        java.util.Map.entry(".webm", "video/webm"),
        java.util.Map.entry(".mp3", "audio/mpeg"),
        java.util.Map.entry(".m4a", "audio/mp4"),
        java.util.Map.entry(".ogg", "audio/ogg"),
        java.util.Map.entry(".wav", "audio/wav"),
        java.util.Map.entry(".amr", "audio/amr"),
        java.util.Map.entry(".aac", "audio/aac"),
        java.util.Map.entry(".3gp", "audio/3gpp"),
        java.util.Map.entry(".opus", "audio/opus"),
        java.util.Map.entry(".pdf", "application/pdf"),
        java.util.Map.entry(".doc", "application/msword"),
        java.util.Map.entry(".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        java.util.Map.entry(".xls", "application/vnd.ms-excel"),
        java.util.Map.entry(".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        java.util.Map.entry(".csv", "text/csv"),
        java.util.Map.entry(".ppt", "application/vnd.ms-powerpoint"),
        java.util.Map.entry(".pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        java.util.Map.entry(".txt", "text/plain")
    );

    private static org.springframework.web.server.ResponseStatusException badUpload(org.springframework.http.HttpStatus status, String message) {
        return new org.springframework.web.server.ResponseStatusException(status, message);
    }

    /** Asked before a file is stored. */
    @FunctionalInterface
    public interface UploadCheck {
        /** @param hash SHA-256 of the content: the same file has the same one, whatever its name */
        Mono<Boolean> store(String hash, long size);
    }

    public Mono<FileUploadResponse> uploadFile(FilePart filePart, String folder) {
        return uploadFile(filePart, folder, (hash, size) -> Mono.just(true));
    }

    /** Empty when the check says not to store the file. */
    public Mono<FileUploadResponse> uploadFile(FilePart filePart, String folder, UploadCheck check) {
        String originalFilename = filePart.filename() != null ? filePart.filename() : "file";
        String extension = "";
        int dotIdx = originalFilename.lastIndexOf('.');
        if (dotIdx > 0) {
            extension = originalFilename.substring(dotIdx).toLowerCase();
        }
        String targetFolder = (folder == null || folder.isBlank()) ? "uploads" : folder.trim().toLowerCase();
        if (!FOLDERS.containsKey(targetFolder)) {
            return Mono.error(badUpload(org.springframework.http.HttpStatus.BAD_REQUEST, "Unknown upload folder."));
        }
        String contentType = ALLOWED_TYPES.get(extension);
        if (contentType == null) {
            return Mono.error(badUpload(org.springframework.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE, "This file type is not allowed."));
        }
        if ("avatars".equals(targetFolder) && !contentType.startsWith("image/")) {
            return Mono.error(badUpload(org.springframework.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Profile photos must be images."));
        }
        if ("tones".equals(targetFolder) && !contentType.startsWith("audio/")) {
            return Mono.error(badUpload(org.springframework.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Reminder tones must be audio files."));
        }
        if ("call-recordings".equals(targetFolder) && !contentType.startsWith("audio/") && !contentType.startsWith("video/")) {
            return Mono.error(badUpload(org.springframework.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Call recordings must be audio files."));
        }
        String key = FOLDERS.get(targetFolder) + "/" + UUID.randomUUID() + extension;

        // Through a temporary file: big uploads would fill the server's memory
        return Mono.usingWhen(
            Mono.fromCallable(() -> Files.createTempFile("upload-", ".tmp")).subscribeOn(Schedulers.boundedElastic()),
            file -> save(filePart, file).filterWhen(saved -> check.store(saved.hash(), saved.size())).flatMap(saved -> {
                PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucketName)
                    .key(key)
                    .contentType(contentType)
                    .build();

                return Mono.fromFuture(s3Client.putObject(request, AsyncRequestBody.fromFile(file)))
                    .map(response -> {
                        String publicUrl = publicDomain.replaceAll("/+$", "") + "/" + key;
                        String mediaType = "FILE";
                        if (contentType.startsWith("image/")) {
                            mediaType = "IMAGE";
                        } else if (contentType.startsWith("video/")) {
                            mediaType = "VIDEO";
                        }
                        return new FileUploadResponse(publicUrl, key, originalFilename, mediaType, saved.size());
                    });
            }),
            file -> Mono.fromCallable(() -> Files.deleteIfExists(file)).subscribeOn(Schedulers.boundedElastic())
        );
    }

    private record Saved(long size, String hash) {}

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }

    /** Writes the upload to the file. Stops as soon as it is too big. Empty when nothing was sent. */
    private static Mono<Saved> save(FilePart filePart, Path file) {
        AtomicLong received = new AtomicLong();
        MessageDigest digest = sha256();
        Flux<DataBuffer> content = filePart
            .content()
            .handle((buffer, sink) -> {
                if (received.addAndGet(buffer.readableByteCount()) > MAX_UPLOAD_BYTES) {
                    DataBufferUtils.release(buffer);
                    sink.error(badUpload(org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE, "Files must be 50 MB or smaller."));
                } else {
                    try (DataBuffer.ByteBufferIterator parts = buffer.readableByteBuffers()) {
                        parts.forEachRemaining(digest::update);
                    }
                    sink.next(buffer);
                }
            });
        return DataBufferUtils.write(content, file)
            .then(Mono.fromSupplier(() -> new Saved(received.get(), HexFormat.of().formatHex(digest.digest()))))
            .filter(saved -> saved.size() > 0);
    }

    public Mono<Void> deleteFile(String key) {
        if (key == null || key.isBlank()) {
            return Mono.empty();
        }
        DeleteObjectRequest request = DeleteObjectRequest.builder()
            .bucket(bucketName)
            .key(key)
            .build();
        return Mono.fromFuture(s3Client.deleteObject(request))
            .onErrorResume(err -> Mono.empty())
            .then();
    }

    public record FileUploadResponse(String url, String key, String fileName, String mediaType, long fileSize) {}
}
