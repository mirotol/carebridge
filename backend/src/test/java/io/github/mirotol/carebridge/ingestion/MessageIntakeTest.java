package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;

class MessageIntakeTest {

    private static final byte[] PAYLOAD = {1};
    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final Claim CLAIM = new Claim(UUID.randomUUID(), 1, 0, Instant.EPOCH, PAYLOAD);

    private final MessageStore messages = mock();
    private final MessageProcessor processor = mock();
    private final MessageIntake intake = new MessageIntake(messages, processor, new RetryProperties(
            Duration.ofSeconds(1), LEASE, Duration.ofSeconds(10), Duration.ofMinutes(15), 5));

    @Test
    void answersWithTheResultOfTheFirstAttempt() {
        InboundMessage written = message(CLAIM.messageId(), MessageStatus.SUCCEEDED, null);
        when(messages.save(PAYLOAD, null, LEASE)).thenReturn(CLAIM);
        when(processor.process(CLAIM)).thenReturn(written);

        assertThat(intake.receive(PAYLOAD)).isEqualTo(written);
    }

    @Test
    void answersADuplicateWithTheFirstMessage() {
        InboundMessage first = message(UUID.randomUUID(), MessageStatus.RETRY_PENDING, null);
        when(messages.save(PAYLOAD, null, LEASE)).thenReturn(CLAIM);
        when(processor.process(CLAIM)).thenReturn(message(CLAIM.messageId(), MessageStatus.DUPLICATE, first.id()));
        when(messages.find(first.id())).thenReturn(Optional.of(first));

        assertThat(intake.receive(PAYLOAD)).isEqualTo(first);
    }

    private static InboundMessage message(UUID id, MessageStatus status, UUID duplicateOf) {
        return new InboundMessage(id, status, Instant.EPOCH, null, "hospital-a", "MSG1", duplicateOf, List.of());
    }
}
