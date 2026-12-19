package io.github.mirotol.carebridge.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.mirotol.carebridge.fhir.FhirServerException;

/** The answer of every endpoint that looks something up on the FHIR server and cannot. */
@RestControllerAdvice
class FhirServerErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(FhirServerErrorHandler.class);

    @ExceptionHandler
    ProblemDetail fhirServerUnavailable(FhirServerException e) {
        log.warn("Patient lookup failed: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "The FHIR server did not complete the request");
    }
}
