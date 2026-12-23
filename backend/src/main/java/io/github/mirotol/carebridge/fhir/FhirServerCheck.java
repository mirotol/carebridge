package io.github.mirotol.carebridge.fhir;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;

/**
 * Asks the FHIR server now and then whether it works. Without this, an outage would stay hidden until the next message
 * arrives. Runs in the background, so that nobody who wants to know the answer has to wait for it.
 */
@Component
public class FhirServerCheck {

    private static final Logger log = LoggerFactory.getLogger(FhirServerCheck.class);

    /**
     * No patient has this ID, because the server gives out numbers. To know that, it has to ask its database. It answers
     * /metadata without one, with 2 MB, and a search would leave an entry in that database each time.
     */
    private static final String NOBODY = "carebridge-check";

    private final IGenericClient fhir;
    private volatile FhirServerState state = FhirServerState.UNKNOWN;

    FhirServerCheck(IGenericClient fhir) {
        this.fhir = fhir;
    }

    public FhirServerState state() {
        return state;
    }

    @Scheduled(fixedDelayString = "${carebridge.fhir.check-interval}")
    void check() {
        FhirServerState before = state;
        state = before.after(answers(), Instant.now());
        if (state != before) {
            if (state.reachable()) {
                log.info("The FHIR server answers");
            } else {
                log.warn("The FHIR server does not answer. Messages are kept, and written when it does");
            }
        }
    }

    /** Whether it can be used, so not if it answers only with an error of its own or refuses us. */
    private boolean answers() {
        try {
            fhir.read().resource("Patient").withId(NOBODY).execute();
            return true;
        } catch (ResourceNotFoundException | ResourceGoneException e) {
            return true;
        } catch (BaseServerResponseException e) {
            return false;
        } catch (RuntimeException e) {
            // An answer that is not FHIR, for example from something else on this port.
            log.debug("The check of the FHIR server ended with {}", e.getClass().getName());
            return false;
        }
    }
}
