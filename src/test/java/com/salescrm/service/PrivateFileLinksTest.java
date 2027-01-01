package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

public class PrivateFileLinksTest {

    private static final String FILES = "https://files.example.test/";

    private final PrivateFileLinks links = example();

    public static PrivateFileLinks example() {
        S3Presigner signer = S3Presigner.builder()
            .endpointOverride(URI.create("https://storage.example.test"))
            .region(Region.of("auto"))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("a", "b")))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .build();
        return new PrivateFileLinks(signer, "https://storage.example.test", "bucket", FILES);
    }

    @Test
    void recordingsAndDocumentsGetALinkThatEndsAndStaysTheSameMeanwhile() {
        for (String key : new String[] { "call-recording/a.m4a", "call-recordings/a.m4a", "client-documents/a.pdf", "documents/a.pdf" }) {
            String open = links.toOpen(FILES + key);
            assertThat(open).startsWith("https://storage.example.test/bucket/" + key + "?").contains("X-Amz-Expires=43200", "X-Amz-Signature=");
            assertThat(links.toOpen(FILES + key)).isEqualTo(open);
            assertThat(links.toSave(open)).isEqualTo(FILES + key);
        }
    }

    @Test
    void everythingElseStaysAsItIs() {
        for (String url : new String[] {
            FILES + "staff-user-asserts/a.jpg",
            FILES + "chat-files/a.png",
            FILES + "chat-files/client-documents/a.pdf",
            "https://elsewhere.test/client-documents/a.pdf",
            "",
            null,
        }) {
            assertThat(links.toOpen(url)).isEqualTo(url);
            assertThat(links.toSave(url)).isEqualTo(url);
        }
    }
}
