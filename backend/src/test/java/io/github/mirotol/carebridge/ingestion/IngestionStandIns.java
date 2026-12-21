package io.github.mirotol.carebridge.ingestion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;

/**
 * For tests in other packages that load the controllers of this one. The intake is not visible from there. The
 * parser is the real one, with the sources in application.yaml, because the HTTP intake asks it which source a
 * message names.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(MessageParser.class)
public class IngestionStandIns {

    @Bean
    MessageIntake messageIntake() {
        MessageIntake intake = mock(MessageIntake.class);
        when(intake.receive(any(), any())).thenReturn(new InboundMessage(
                UUID.randomUUID(), MessageStatus.RECEIVED, Instant.EPOCH, null, null, null, null, List.of()));
        return intake;
    }

    /** Finds no message, so an approval that gets past the rules ends in 404. */
    @Bean
    BirthDateApproval birthDateApproval() {
        return mock(BirthDateApproval.class);
    }
}
