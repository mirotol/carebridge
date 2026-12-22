package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_PATIENT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.RETIRED_NUMBER;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_PATIENT;
import static java.util.stream.Collectors.joining;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Patient.LinkType;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.UnsignedIntType;
import org.springframework.stereotype.Service;

import ca.uhn.fhir.model.api.Include;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.mapping.PatientMergeChanges;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Merges two patients on the FHIR server: checks that they can be the same person, and lets the server move everything
 * from the one to the other in one transaction. FHIR R4 has no such operation. This one belongs to the server that we
 * use (ADR 26), and {@code PatientMergeIntegrationTest} checks what we expect of it.
 *
 * <p>Writing the same merge again changes nothing. The link that the server leaves on the retired patient shows that
 * it has been done, so it is safe to repeat after a timeout.
 */
@Service
public class PatientMergeWriter {

    public static final MessageIssue SURVIVOR_RETIRED = MessageIssue.error(RETIRED_NUMBER, "PID-3",
            "The medical record number that should stay has been retired itself, or its patient is not active any "
                    + "more");

    public static final MessageIssue MERGED_INTO_ANOTHER = MessageIssue.error(RETIRED_NUMBER, "MRG-1",
            "This medical record number has already been merged into another one than the one in PID-3");

    static final MessageIssue SEVERAL_RETIRED = MessageIssue.error(AMBIGUOUS_PATIENT, "MRG-1",
            "More than one patient has this medical record number");

    static final MessageIssue OTHER_BIRTH_DATES = MessageIssue.error(AMBIGUOUS_PATIENT, "PID-7",
            "The two patients and this message do not all have the same birth date, so they may be different people. "
                    + "If a date is wrong, it has to be corrected first with an update (ADT^A08). The merge can then "
                    + "be sent again with a new control ID");

    static final MessageIssue NOTHING_TO_MERGE = MessageIssue.warning(UNKNOWN_PATIENT, "MRG-1",
            "No patient on the FHIR server has this medical record number, so there was nothing to move. From now on, "
                    + "messages with it count for the patient in PID-3");

    private static final String OPERATION = "$hapi.fhir.merge";

    /**
     * How many resources may refer to the retired patient. The same as the server's own default. The time grows with
     * the square of the number: 500 took 3 seconds and 1,000 took 11, which is longer than we wait for an answer.
     */
    static final int MAX_REFERENCES = 512;

    /** Every merge leaves the retired number with one more patient. So many in a row cannot be right. */
    private static final int TOO_MANY = 10;

    /** How many of the resources that stand in the way are named. An operator may find the others in the same way. */
    private static final int MAX_NAMED = 5;

    /**
     * An ID that only the FHIR server can have given out. It refuses such an ID from anybody else, because its
     * {@code client_id_strategy} is {@code ALPHANUMERIC}, which is the default that we keep.
     */
    private static final Pattern GIVEN_BY_SERVER = Pattern.compile("[0-9]+");

    private final ResourceWriter resources;
    private final IGenericClient client;

    PatientMergeWriter(ResourceWriter resources, IGenericClient client) {
        this.resources = resources;
        this.client = client;
    }

    /**
     * Returns what somebody should know. If one of the issues is an error, nothing has been written.
     *
     * @throws UnknownPatientException if the patient who should stay is not on the server, but the other one is
     * @throws FhirServerException     if the server gives no usable answer or refuses the merge
     */
    public List<MessageIssue> write(PatientMergeChanges merge) {
        return resources.repeatAfterConflict(() -> {
            try {
                return readCheckMerge(merge);
            } catch (UnprocessableEntityException e) {
                // One of the patients is no longer as we read them. An earlier attempt that we had given up on may just
                // have finished on the server. If looking again does not explain it, it is final.
                return readCheckMerge(merge);
            }
        });
    }

    private List<MessageIssue> readCheckMerge(PatientMergeChanges merge) {
        List<Patient> surviving = resources.find(Patient.class, Patient.IDENTIFIER, merge.survivingNumber());
        List<Patient> retired = resources.find(Patient.class, Patient.IDENTIFIER, merge.retiredNumber(), TOO_MANY);
        if (surviving.size() > 1) {
            return List.of(PatientChecks.SEVERAL_PATIENTS);
        }
        Patient survivor = surviving.isEmpty() ? null : surviving.getFirst();
        if (survivor != null && isRetired(survivor)) {
            return List.of(SURVIVOR_RETIRED);
        }
        if (survivor != null && isDone(survivor, retired)) {
            // An earlier attempt may have been cut short before it came to this.
            return resources.takeBackFalseClaim(survivor, "PID");
        }
        if (retired.size() > 1) {
            return List.of(SEVERAL_RETIRED);
        }
        Patient source = retired.isEmpty() ? null : retired.getFirst();
        if (source != null && isReplaced(source)) {
            return List.of(MERGED_INTO_ANOTHER);
        }
        if (haveOtherBirthDates(merge, survivor, source)) {
            return List.of(OTHER_BIRTH_DATES);
        }
        if (source == null) {
            return List.of(NOTHING_TO_MERGE);
        }
        if (survivor == null) {
            throw new UnknownPatientException();
        }
        // Somebody with both numbers is one patient already.
        if (isSame(source, survivor)) {
            return List.of();
        }
        merge(source, survivor, merge.survivingNumber());
        // The server has added the identifiers of the retired patient. Another system may have written one that breaks
        // US Core, and the survivor would still claim to follow it.
        return resources.find(Patient.class, Patient.IDENTIFIER, merge.survivingNumber()).stream()
                .filter(merged -> isSame(merged, survivor))
                .flatMap(merged -> resources.takeBackFalseClaim(merged, "PID").stream())
                .toList();
    }

    /** Whether the server has merged the retired patient into this one. It then finds both by the retired number. */
    private static boolean isDone(Patient survivor, List<Patient> retired) {
        List<Patient> others = retired.stream().filter(patient -> !isSame(patient, survivor)).toList();
        return !others.isEmpty() && retired.size() < TOO_MANY && others.stream().allMatch(patient ->
                links(patient, LinkType.REPLACEDBY).anyMatch(other -> PatientChecks.isAbout(survivor, other)));
    }

    private static boolean isRetired(Patient patient) {
        return patient.hasActive() && !patient.getActive() || isReplaced(patient);
    }

    private static boolean isReplaced(Patient patient) {
        return links(patient, LinkType.REPLACEDBY).findAny().isPresent();
    }

    private static Stream<Reference> links(Patient patient, LinkType type) {
        return patient.getLink().stream()
                .filter(link -> link.getType() == type)
                .map(Patient.PatientLinkComponent::getOther);
    }

    private static boolean isSame(Patient one, Patient other) {
        return one.getIdElement().getIdPart().equals(other.getIdElement().getIdPart());
    }

    /** @param survivor null if unknown, like the source */
    private static boolean haveOtherBirthDates(PatientMergeChanges merge, Patient survivor, Patient source) {
        return survivor != null && merge.contradictsBirthDateOf(survivor)
                || source != null && merge.contradictsBirthDateOf(source)
                || survivor != null && source != null && PatientMergeChanges.haveOtherBirthDates(source, survivor);
    }

    private void merge(Patient source, Patient survivor, AssignedIdentifier survivingNumber) {
        if (survivor.getLink().stream().anyMatch(link -> PatientChecks.isAbout(source, link.getOther()))) {
            // The server would change the survivor twice, and answer every attempt with a conflict.
            throw FhirServerException.refused("The FHIR server cannot merge two patients while the surviving one has a "
                    + "link to the other. Somebody has to remove that link first", null);
        }
        var parameters = new Parameters();
        parameters.addParameter().setName("source-resource")
                .setValue(new Reference("Patient/" + source.getIdElement().getIdPart()));
        // By number and not by ID. The server keeps a copy of this request, and a reference in there would keep it
        // from ever merging the survivor into somebody else.
        parameters.addParameter().setName("target-resource-identifier")
                .setValue(new Identifier().setSystem(survivingNumber.system()).setValue(survivingNumber.value()));
        parameters.addParameter().setName("resource-limit").setValue(new UnsignedIntType(MAX_REFERENCES));
        try {
            client.operation().onType(Patient.class).named(OPERATION).withParameters(parameters)
                    .cacheControl(new CacheControlDirective().setNoCache(true))
                    .execute();
        } catch (PreconditionFailedException e) {
            // Elsewhere, this is a conflict that passes. Here, trying again would only hold up both patients.
            throw FhirServerException.refused("More than " + MAX_REFERENCES + " resources refer to the retired "
                    + "patient, which is too many for the FHIR server to move at once", e);
        } catch (InternalErrorException e) {
            List<Resource> obstacles = findObstacles(source);
            if (obstacles.isEmpty()) {
                // As far as we can tell, it may pass.
                throw e;
            }
            throw FhirServerException.refused("The FHIR server cannot move a reference to the retired patient that is "
                    + "inside a contained resource. Somebody has to change this first: " + describe(obstacles), e);
        }
    }

    /**
     * The resources that make the server answer every attempt with 500. It does so if a resource refers to the retired
     * patient, and another one that is contained in it does too. A failure that passes gives the same answer, so only
     * the resources can tell.
     *
     * @return nothing if there are none, or if we cannot find out
     */
    private List<Resource> findObstacles(Patient source) {
        String retired = "Patient/" + source.getIdElement().getIdPart();
        Bundle found;
        try {
            found = client.search().forResource(Patient.class)
                    .where(Patient.RES_ID.exactly().code(source.getIdElement().getIdPart()))
                    .revInclude(new Include("*"))
                    .cacheControl(new CacheControlDirective().setNoCache(true))
                    .returnBundle(Bundle.class)
                    .execute();
        } catch (BaseServerResponseException e) {
            // Probably the same outage. What counts is the answer to the merge.
            return List.of();
        }
        List<Resource> resources = found.getEntry().stream().map(BundleEntryComponent::getResource).toList();
        // The server may have finished the merge and only failed to say so. The record that it keeps of a merge contains
        // a reference to the retired patient too, and must not be taken for the cause. The next attempt sees the link.
        boolean isStillThere = resources.stream().anyMatch(resource -> resource instanceof Patient patient
                && isSame(patient, source) && !isReplaced(patient));
        // Everything that the search has added refers to the patient, and only that is what the server has to change.
        return isStillThere
                ? resources.stream()
                        .filter(resource -> !(resource instanceof Patient patient && isSame(patient, source)))
                        .filter(resource -> containsReferenceTo(retired, resource))
                        .toList()
                : List.of();
    }

    /** Looks at the references in the same way as the server when it moves them. */
    private boolean containsReferenceTo(String patient, Resource resource) {
        return client.getFhirContext().newTerser().getAllResourceReferences(resource).stream()
                .filter(reference -> reference.getName().startsWith("contained."))
                .map(reference -> reference.getResourceReference().getReferenceElement().toUnqualified().getValue())
                .anyMatch(patient::equals);
    }

    /** Another system can choose the ID of what it writes, and may use something that identifies a person. */
    private static String describe(List<Resource> resources) {
        String named = resources.stream().limit(MAX_NAMED)
                .map(resource -> {
                    IdType id = resource.getIdElement();
                    return GIVEN_BY_SERVER.matcher(id.getIdPart()).matches()
                            ? resource.fhirType() + "/" + id.getIdPart()
                            : resource.fhirType() + " (with an ID that is not shown)";
                })
                .collect(joining(", "));
        int others = resources.size() - MAX_NAMED;
        return others > 0 ? named + " and " + others + " more" : named;
    }
}
