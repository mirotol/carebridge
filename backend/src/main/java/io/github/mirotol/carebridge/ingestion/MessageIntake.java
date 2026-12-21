package io.github.mirotol.carebridge.ingestion;

import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

/** What happens to a message once a transport has delivered it. */
@Service
class MessageIntake {

    /**
     * Far above a normal message, and low enough that a sender cannot exhaust memory. Each transport
     * enforces it while reading, so that no more than this is ever in memory.
     */
    static final int MAX_MESSAGE_BYTES = 256 * 1024;

    private static final Logger log = LoggerFactory.getLogger(MessageIntake.class);

    private final MessageStore messages;
    private final MessageProcessor processor;
    private final RetryProperties retry;

    MessageIntake(MessageStore messages, MessageProcessor processor, RetryProperties retry) {
        this.messages = messages;
        this.processor = processor;
        this.retry = retry;
    }

    /**
     * Saves the message and makes the first attempt at once, so that the sender usually learns the final
     * outcome. Whatever goes wrong after saving, the {@link RetryWorker} takes over.
     *
     * <p>A sender that repeats a message gets the first one back, with whatever has become of it, because
     * it probably never saw our first answer.
     */
    InboundMessage receive(byte[] payload) {
        return receive(payload, null);
    }

    /** @param sentBy the name of the sender token that the message came with, or null if it came without one */
    InboundMessage receive(byte[] payload, String sentBy) {
        InboundMessage message = processor.process(messages.save(payload, sentBy, retry.lease()));
        if (message.status() != MessageStatus.DUPLICATE) {
            return message;
        }
        log.info("Message {} repeats message {}", message.id(), message.duplicateOf());
        return messages.find(message.duplicateOf()).orElseThrow();
    }

    /**
     * Restarts a message that CareBridge has given up on, and makes the first attempt at once. Returns
     * nothing if there is no such message.
     *
     * @throws RestartRefusedException if it has not failed, or if it could undo a newer message
     */
    Optional<InboundMessage> retry(UUID id) {
        return messages.claimForRestart(id, retry.lease()).map(processor::process);
    }
}
