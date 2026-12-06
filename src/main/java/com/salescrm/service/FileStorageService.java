package com.salescrm.service;

import java.nio.ByteBuffer;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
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
    static final long MAX_UPLOAD_BYTES = 25L * 1024 * 1024;

    /** Folders the app uploads into. Anything else is rejected. */
    private static final java.util.Set<String> ALLOWED_FOLDERS = java.util.Set.of("chat", "avatars", "documents", "uploads", "tones", "call-recordings");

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

    public Mono<FileUploadResponse> uploadFile(FilePart filePart, String folder) {
        String originalFilename = filePart.filename() != null ? filePart.filename() : "file";
        String extension = "";
        int dotIdx = originalFilename.lastIndexOf('.');
        if (dotIdx > 0) {
            extension = originalFilename.substring(dotIdx).toLowerCase();
        }
        String targetFolder = (folder == null || folder.isBlank()) ? "uploads" : folder.trim().toLowerCase();
        if (!ALLOWED_FOLDERS.contains(targetFolder)) {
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
        String key = targetFolder + "/" + UUID.randomUUID() + extension;
        java.util.concurrent.atomic.AtomicLong received = new java.util.concurrent.atomic.AtomicLong();

        return filePart
            .content()
            .map(dataBuffer -> {
                byte[] bytes = new byte[dataBuffer.readableByteCount()];
                dataBuffer.read(bytes);
                DataBufferUtils.release(dataBuffer);
                if (received.addAndGet(bytes.length) > MAX_UPLOAD_BYTES) {
                    throw badUpload(org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE, "Files must be 25 MB or smaller.");
                }
                return ByteBuffer.wrap(bytes);
            })
            .reduce((b1, b2) -> {
                ByteBuffer combined = ByteBuffer.allocate(b1.remaining() + b2.remaining());
                combined.put(b1).put(b2);
                combined.flip();
                return combined;
            })
            .flatMap(byteBuffer -> {
                long size = byteBuffer.remaining();
                PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucketName)
                    .key(key)
                    .contentType(contentType)
                    .build();

                return Mono.fromFuture(s3Client.putObject(request, AsyncRequestBody.fromByteBuffer(byteBuffer)))
                    .map(response -> {
                        String publicUrl = publicDomain.replaceAll("/+$", "") + "/" + key;
                        String mediaType = "FILE";
                        if (contentType.startsWith("image/")) {
                            mediaType = "IMAGE";
                        } else if (contentType.startsWith("video/")) {
                            mediaType = "VIDEO";
                        }
                        return new FileUploadResponse(publicUrl, key, originalFilename, mediaType, size);
                    });
            });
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
