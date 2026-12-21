package io.github.mirotol.carebridge.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.mirotol.carebridge.audit.AuditUnavailableException;

/**
 * The answer of every endpoint that could not record what it was asked in the audit trail. It shows nothing and does
 * nothing then (ADR 22), so that nobody sees patient data, or tries a message again, without a record of it.
 */
@RestControllerAdvice
class AuditErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(AuditErrorHandler.class);

    @ExceptionHandler
    ProblemDetail auditUnavailable(AuditUnavailableException e) {
        log.error("{}. The request was refused", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "CareBridge could not record this in its audit trail, so it did nothing and shows nothing. "
                        + "Try again later");
    }
}
