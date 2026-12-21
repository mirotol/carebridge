package io.github.mirotol.carebridge.ingestion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;

/** For tests in other packages that load the controllers of this one. The intake is not visible from there. */
@TestConfiguration(proxyBeanMethods = false)
public class IngestionStandIns {

    @Bean
    MessageIntake messageIntake() {
        MessageIntake intake = mock(MessageIntake.class);
        when(intake.receive(any())).thenReturn(new InboundMessage(
                UUID.randomUUID(), MessageStatus.RECEIVED, Instant.EPOCH, null, null, null, null, List.of()));
        return intake;
    }
}
