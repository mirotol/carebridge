package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_PATIENT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_VISIT;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Service;

import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.exceptions.ResourceVersionConflictException;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Writes an admission to the FHIR server: reads what is there, applies the changes, and sends the
 * patient and the visit in one transaction, so that the server never holds half an admission.
 *
 * <p>Writing the same admission again changes nothing, so it is safe to repeat after a timeout, when
 * we cannot know whether the first attempt arrived.
 */
@Service
public class AdmissionWriter {

    static final int MAX_ATTEMPTS = 5;

    private final IGenericClient client;
    private final ResourceValidator validator;

    AdmissionWriter(IGenericClient client, ResourceValidator validator) {
        this.client = client;
        this.validator = validator;
    }

    /**
     * Returns the reasons why this admission must not be written, or an empty list once it has been.
     *
     * @throws FhirServerException      if the server cannot be reached or refuses the admission
     * @throws InvalidResourceException if the result would not be valid FHIR
     */
    public List<MessageIssue> write(AdmissionChanges changes) {
        for (int attempt = 1;; attempt++) {
            try {
                return readMergeWrite(changes);
            } catch (ResourceVersionConflictException | PreconditionFailedException e) {
                // Somebody else changed the same patient or visit after we read it. Start again from
                // the new version, or their change would be lost.
                if (attempt == MAX_ATTEMPTS) {
                    throw FhirServerException.from(e, client);
                }
                pauseBeforeAttempt(attempt + 1);
            } catch (BaseServerResponseException e) {
                throw FhirServerException.from(e, client);
            }
        }
    }

    private List<MessageIssue> readMergeWrite(AdmissionChanges changes) {
        List<Patient> patients = find(Patient.class, Patient.IDENTIFIER, changes.medicalRecordNumber());
        List<Encounter> encounters = find(Encounter.class, Encounter.IDENTIFIER, changes.visitNumber());
        List<MessageIssue> doubts = doubts(changes, patients, encounters);
        if (!doubts.isEmpty()) {
            return doubts;
        }

        var transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
        Reference patientReference;
        if (patients.isEmpty()) {
            var patient = new Patient();
            changes.applyTo(patient);
            // The server replaces this temporary ID with the real one, also where the visit refers to it.
            String temporaryId = "urn:uuid:" + UUID.randomUUID();
            addCreate(transaction, patient, samePerson(patient, changes.medicalRecordNumber())).setFullUrl(temporaryId);
            patientReference = new Reference(temporaryId);
        } else {
            Patient patient = patients.getFirst();
            Patient before = patient.copy();
            changes.applyTo(patient);
            addUpdateIfChanged(transaction, before, patient);
            patientReference = new Reference("Patient/" + patient.getIdElement().getIdPart());
        }
        if (encounters.isEmpty()) {
            var encounter = new Encounter();
            changes.applyTo(encounter, patientReference);
            addCreate(transaction, encounter, identifiedBy(changes.visitNumber()));
        } else {
            Encounter encounter = encounters.getFirst();
            Encounter before = encounter.copy();
            changes.applyTo(encounter, before.getSubject());
            addUpdateIfChanged(transaction, before, encounter);
        }
        if (transaction.hasEntry()) {
            send(transaction);
        }
        return List.of();
    }

    /** Anything that could put this admission into the wrong person's record. */
    private static List<MessageIssue> doubts(
            AdmissionChanges changes, List<Patient> patients, List<Encounter> encounters) {
        if (patients.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_PATIENT, "PID-3",
                    "More than one patient has this medical record number"));
        }
        if (encounters.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_VISIT, "PV1-19", "More than one visit has this visit number"));
        }
        if (!patients.isEmpty() && changes.contradictsBirthDateOf(patients.getFirst())) {
            return List.of(MessageIssue.error(AMBIGUOUS_PATIENT, "PID-7",
                    "The patient with this medical record number has another birth date"));
        }
        if (!encounters.isEmpty() && (patients.isEmpty() || !isVisitOf(patients.getFirst(), encounters.getFirst()))) {
            return List.of(MessageIssue.error(AMBIGUOUS_VISIT, "PV1-19",
                    "The visit with this visit number belongs to another patient"));
        }
        return List.of();
    }

    private static boolean isVisitOf(Patient patient, Encounter encounter) {
        return patient.getIdElement().getIdPart().equals(encounter.getSubject().getReferenceElement().getIdPart());
    }

    private <T extends Resource> List<T> find(Class<T> type, TokenClientParam parameter, AssignedIdentifier identifier) {
        Bundle results = client.search()
                .forResource(type)
                .where(parameter.exactly().systemAndCode(identifier.system(), identifier.value()))
                // One is normal and two is already too many.
                .count(2)
                // HAPI may otherwise repeat the result of the same search from up to a minute ago.
                .cacheControl(new CacheControlDirective().setNoCache(true))
                .returnBundle(Bundle.class)
                .execute();
        return results.getEntry().stream()
                .map(BundleEntryComponent::getResource)
                .filter(type::isInstance)
                .map(type::cast)
                .toList();
    }

    /** @param match closes the gap between our search and this write, in which somebody else may create it */
    private BundleEntryComponent addCreate(Bundle transaction, Resource resource, String match) {
        validator.requireValid(resource);
        var entry = transaction.addEntry().setResource(resource);
        entry.getRequest()
                .setMethod(HTTPVerb.POST)
                .setUrl(resource.fhirType())
                .setIfNoneExist(resource.fhirType() + "?" + match);
        return entry;
    }

    /**
     * Includes the birth date. With the record number alone, the server would attach this visit to a
     * patient who was created a moment ago, before we could see that it is somebody else. Now it creates
     * a second patient instead, and the next message for this record number is rejected for review.
     */
    private static String samePerson(Patient patient, AssignedIdentifier recordNumber) {
        return identifiedBy(recordNumber)
                + (patient.hasBirthDate() ? "&birthdate=" + patient.getBirthDateElement().getValueAsString() : "");
    }

    private static String identifiedBy(AssignedIdentifier identifier) {
        String token = new TokenParam(identifier.system(), identifier.value()).getValueAsQueryToken();
        return "identifier=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private void addUpdateIfChanged(Bundle transaction, Resource before, Resource after) {
        if (before.equalsDeep(after)) {
            return;
        }
        validator.requireValid(after);
        transaction.addEntry().setResource(after).getRequest()
                .setMethod(HTTPVerb.PUT)
                .setUrl(after.fhirType() + "/" + after.getIdElement().getIdPart())
                // Refuses the update if the resource is no longer the version that we read.
                .setIfMatch("W/\"" + before.getMeta().getVersionId() + "\"");
    }

    private void send(Bundle transaction) {
        Bundle response = client.transaction().withBundle(transaction).execute();
        for (int i = 0; i < transaction.getEntry().size(); i++) {
            boolean create = transaction.getEntry().get(i).getRequest().getMethod() == HTTPVerb.POST;
            if (create && !response.getEntry().get(i).getResponse().getStatus().startsWith("201")) {
                // The server found an existing resource and left it as it was, without our changes.
                throw new ResourceVersionConflictException("Created by somebody else in the meantime");
            }
        }
    }

    /** Waits a random time, so that writers who collided do not collide again. */
    private static void pauseBeforeAttempt(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(50L * attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
