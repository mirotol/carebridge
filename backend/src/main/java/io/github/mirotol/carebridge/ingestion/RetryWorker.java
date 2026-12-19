package io.github.mirotol.carebridge.ingestion;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.MessageStore;

/** Processes messages whose time for another attempt has come, and those that a crash left behind. */
@Component
class RetryWorker {

    private static final Logger log = LoggerFactory.getLogger(RetryWorker.class);

    private final MessageStore messages;
    private final MessageProcessor processor;
    private final RetryProperties retry;

    RetryWorker(MessageStore messages, MessageProcessor processor, RetryProperties retry) {
        this.messages = messages;
        this.processor = processor;
        this.retry = retry;
    }

    @Scheduled(fixedDelayString = "${carebridge.retry.poll-interval}")
    void processDueMessages() {
        try {
            for (Optional<Claim> due = messages.claimDue(retry.lease()); due.isPresent();
                    due = messages.claimDue(retry.lease())) {
                processor.process(due.get());
            }
        } catch (RuntimeException e) {
            // Most likely our own database. Nothing is lost: the messages stay due. The text of the
            // exception is left out, because it can quote a message.
            log.error("Looking for due messages failed ({})", e.getClass().getSimpleName());
        }
    }
}
