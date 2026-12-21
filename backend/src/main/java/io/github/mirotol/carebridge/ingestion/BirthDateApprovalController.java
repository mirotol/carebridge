package io.github.mirotol.carebridge.ingestion;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

/** Lets a supervisor approve a patient update with another birth date. Only supervisors get past the rules. */
@RestController
class BirthDateApprovalController {

    private final BirthDateApproval approval;

    BirthDateApprovalController(BirthDateApproval approval) {
        this.approval = approval;
    }

    /** Makes the approved attempt at once. The status of the returned message tells how it went. */
    @PostMapping("/api/messages/{id}/birth-date-approval")
    InboundMessage approve(@PathVariable UUID id, Actor actor) {
        return approval.approve(id, actor)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No message has this ID"));
    }

    @ExceptionHandler
    ProblemDetail refused(RestartRefusedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
