package io.github.mirotol.carebridge.ingestion;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

/** Lets a person restart a message that CareBridge has given up on. */
@RestController
class RetryController {

    private final MessageIntake intake;

    RetryController(MessageIntake intake) {
        this.intake = intake;
    }

    /** Makes one attempt at once. The status of the returned message tells how it went. */
    @PostMapping("/api/messages/{id}/retry")
    InboundMessage retry(@PathVariable UUID id) {
        return intake.retry(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No message has this ID"));
    }

    @ExceptionHandler
    ProblemDetail refused(RestartRefusedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
