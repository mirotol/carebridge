package io.github.mirotol.carebridge.ingestion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;

/** What happens to a message once a transport has delivered it. */
@Service
class MessageIntake {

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
        InboundMessage message = processor.process(messages.save(payload, retry.lease()));
        if (message.status() != MessageStatus.DUPLICATE) {
            return message;
        }
        log.info("Message {} repeats message {}", message.id(), message.duplicateOf());
        return messages.find(message.duplicateOf()).orElseThrow();
    }
}
