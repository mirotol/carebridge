package io.github.mirotol.carebridge.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt;

@RestController
class MessageController {

    private final MessageStore messages;

    MessageController(MessageStore messages) {
        this.messages = messages;
    }

    @GetMapping("/api/messages/{id}")
    InboundMessage find(@PathVariable UUID id) {
        return messages.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No message has this ID"));
    }

    @GetMapping("/api/messages/{id}/attempts")
    List<ProcessingAttempt> findAttempts(@PathVariable UUID id) {
        find(id);
        return messages.findAttempts(id);
    }
}
