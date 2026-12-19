package io.github.mirotol.carebridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.mirotol.carebridge.ComposeFile;

/** Sends messages over HTTP to the running application, which stores them in a real PostgreSQL. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class MessageIntakeIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    @Autowired
    private RestTestClient http;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void savesAMessageAndLetsTheSenderLookItUp() throws Exception {
        byte[] admission = Files.readAllBytes(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/adt-a01-admission.hl7"));

        InboundMessage accepted = send(admission);

        assertThat(accepted.status()).isEqualTo(MessageStatus.RECEIVED);
        http.get().uri("/api/messages/{id}", accepted.id()).exchange()
                .expectStatus().isOk()
                .expectBody(InboundMessage.class).isEqualTo(accepted);
        assertThat(storedPayload(accepted.id())).isEqualTo(admission);
    }

    @Test
    void keepsBytesThatAreNotValidUtf8() {
        byte[] latin1 = "MSH|^~\\&|\rPID|||||M\u00fcller\r".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(storedPayload(send(latin1).id())).isEqualTo(latin1);
    }

    @Test
    void doesNotKnowAMessageThatWasNeverSent() {
        http.get().uri("/api/messages/{id}", UUID.randomUUID()).exchange().expectStatus().isNotFound();
    }

    private InboundMessage send(byte[] payload) {
        var result = http.post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(payload)
                .exchange()
                .expectStatus().isAccepted()
                .expectBody(InboundMessage.class)
                .returnResult();
        InboundMessage accepted = result.getResponseBody();
        assertThat(result.getResponseHeaders().getLocation()).hasToString("/api/messages/" + accepted.id());
        return accepted;
    }

    private byte[] storedPayload(UUID id) {
        return jdbc.sql("select payload from inbound_message where id = :id").param("id", id)
                .query(byte[].class).single();
    }
}
