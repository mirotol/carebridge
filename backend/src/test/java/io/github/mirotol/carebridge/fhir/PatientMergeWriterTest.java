package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Patient.LinkType;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.gclient.IOperationUntypedWithInputAndPartialOutput;
import ca.uhn.fhir.rest.gclient.IQuery;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.exceptions.UnprocessableEntityException;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.mapping.PatientMergeChanges;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Who may be merged. What the server then does is up to {@code PatientMergeIntegrationTest}. */
class PatientMergeWriterTest {

    private static final AssignedIdentifier SURVIVING = new AssignedIdentifier("https://a.example/mrn", "1");
    private static final AssignedIdentifier RETIRED = new AssignedIdentifier("https://a.example/mrn", "2");
    private static final String BORN = "1970-05-17";

    private final Patient survivor = patient("A", BORN);
    private final Patient source = patient("B", BORN);

    private final ResourceWriter resources = mock();
    private final IGenericClient client = mock(RETURNS_DEEP_STUBS);
    private final IOperationUntypedWithInputAndPartialOutput<Parameters> request = mock();
    private final IQuery<IBaseBundle> search = mock(RETURNS_SELF);
    private final ArgumentCaptor<Parameters> sent = ArgumentCaptor.captor();
    private final PatientMergeWriter writer = new PatientMergeWriter(resources, client);

    @BeforeEach
    void answers() {
        when(resources.repeatAfterConflict(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        when(client.operation().onType(Patient.class).named(any()).withParameters(sent.capture())).thenReturn(request);
        when(request.cacheControl(any(CacheControlDirective.class))).thenReturn(request);
        when(client.getFhirContext()).thenReturn(FhirContext.forR4Cached());
        when(client.search().forResource(Patient.class)).thenReturn(search);
    }

    @Test
    void mergesTwoPatientsWithTheSameBirthDate() {
        serverHas(List.of(survivor), List.of(source));

        assertThat(writer.write(merge(BORN))).isEmpty();

        Parameters parameters = sent.getValue();
        assertThat(parameters.getParameter()).extracting(Parameters.ParametersParameterComponent::getName)
                .containsExactly("source-resource", "target-resource-identifier", "resource-limit");
        assertThat(((Reference) parameters.getParameterValue("source-resource")).getReference()).isEqualTo("Patient/B");
    }

    @Test
    void mergesIfADateIsMissingOrLessExact() {
        for (String[] dates : new String[][] {{null, BORN, BORN}, {BORN, null, "1970"}, {"1970-05", BORN, null}}) {
            serverHas(List.of(patient("A", dates[1])), List.of(patient("B", dates[2])));
            assertThat(writer.write(merge(dates[0]))).isEmpty();
        }
        assertThat(sent.getAllValues()).hasSize(3);
    }

    @Test
    void rejectsAnyTwoDifferentBirthDates() {
        String other = "1970-07-15";
        for (String[] dates : new String[][] {
                {other, BORN, BORN}, {BORN, other, BORN}, {BORN, BORN, other}, {null, BORN, other},
                {"1970", BORN, other}, {other, BORN, null}}) {
            serverHas(List.of(patient("A", dates[1])), List.of(patient("B", dates[2])));
            assertRefused(dates[0], PatientMergeWriter.OTHER_BIRTH_DATES);
        }
        serverHas(List.of(survivor), List.of());
        assertRefused(other, PatientMergeWriter.OTHER_BIRTH_DATES);
        serverHas(List.of(), List.of(source));
        assertRefused(other, PatientMergeWriter.OTHER_BIRTH_DATES);
    }

    @Test
    void rejectsIfSeveralPatientsHaveOneOfTheNumbers() {
        serverHas(List.of(survivor, patient("C", BORN)), List.of(source));
        assertRefused(BORN, PatientChecks.SEVERAL_PATIENTS);
        serverHas(List.of(survivor), List.of(source, patient("C", BORN)));
        assertRefused(BORN, PatientMergeWriter.SEVERAL_RETIRED);
        serverHas(List.of(survivor), List.of(source, survivor));
        assertRefused(BORN, PatientMergeWriter.SEVERAL_RETIRED);
        serverHas(List.of(survivor), List.of(replacedBy("A", source), survivor, patient("C", BORN)));
        assertRefused(BORN, PatientMergeWriter.SEVERAL_RETIRED);
        // There may be more that the search did not return.
        serverHas(List.of(survivor), Collections.nCopies(10, replacedBy("A", source)));
        assertRefused(BORN, PatientMergeWriter.SEVERAL_RETIRED);
    }

    @Test
    void rejectsASurvivorWhoIsRetired() {
        serverHas(List.of(replacedBy("C", survivor)), List.of(source));
        assertRefused(BORN, PatientMergeWriter.SURVIVOR_RETIRED);
        serverHas(List.of(patient("A", BORN).setActive(false)), List.of(source));
        assertRefused(BORN, PatientMergeWriter.SURVIVOR_RETIRED);
    }

    @Test
    void rejectsAPatientWhoWasMergedIntoSomebodyElse() {
        serverHas(List.of(survivor), List.of(replacedBy("C", source)));
        assertRefused(BORN, PatientMergeWriter.MERGED_INTO_ANOTHER);
        serverHas(List.of(), List.of(replacedBy("C", source)));
        assertRefused(BORN, PatientMergeWriter.MERGED_INTO_ANOTHER);
    }

    /** After a crash or a timeout. The dates were checked before it, and one may have been corrected since. */
    @Test
    void recognizesAMergeThatIsDone() {
        survivor.setBirthDateElement(patient("A", "1970-07-15").getBirthDateElement());
        serverHas(List.of(survivor), List.of(replacedBy("A", source), survivor));
        assertThat(writer.write(merge(BORN))).isEmpty();
        serverHas(List.of(survivor),
                List.of(replacedBy("A", source), replacedBy("A", patient("C", BORN)), survivor));
        assertThat(writer.write(merge(BORN))).isEmpty();
        verifyNoInteractions(request);
    }

    /** Also if an earlier attempt has merged them, because it may have ended before it came to this. */
    @Test
    void takesBackAClaimThatTheMergeHasMadeFalse() {
        MessageIssue claimTakenBack = MessageIssue.warning(MessageIssue.Code.PROFILE_NOT_MET, "PID", "...");
        Patient merged = patient("A", BORN).addIdentifier(new Identifier().setValue("no system"));
        when(resources.takeBackFalseClaim(merged, "PID")).thenReturn(List.of(claimTakenBack));

        when(resources.find(eq(Patient.class), any(), eq(SURVIVING)))
                .thenReturn(List.of(survivor)).thenReturn(List.of(merged));
        when(resources.find(eq(Patient.class), any(), eq(RETIRED), anyInt())).thenReturn(List.of(source));
        assertThat(writer.write(merge(BORN))).containsExactly(claimTakenBack);
        verify(request).execute();

        serverHas(List.of(merged), List.of(replacedBy("A", source), merged));
        assertThat(writer.write(merge(BORN))).containsExactly(claimTakenBack);
        verify(request).execute();
    }

    @Test
    void hasNothingToDoForSomebodyWithBothNumbers() {
        serverHas(List.of(survivor), List.of(survivor));
        assertThat(writer.write(merge(BORN))).isEmpty();
        verifyNoInteractions(request);
    }

    @Test
    void warnsIfNobodyHasTheRetiredNumber() {
        for (List<Patient> surviving : List.of(List.of(survivor), List.<Patient>of())) {
            serverHas(surviving, List.of());
            assertThat(writer.write(merge(BORN))).containsExactly(PatientMergeWriter.NOTHING_TO_MERGE);
        }
        verifyNoInteractions(request);
    }

    @Test
    void waitsForTheAdmissionOfTheSurvivor() {
        serverHas(List.of(), List.of(source));

        assertThatExceptionOfType(UnknownPatientException.class).isThrownBy(() -> writer.write(merge(BORN)));
    }

    @Test
    void looksAgainIfThePatientsHaveChangedSinceTheyWereRead() {
        when(resources.find(eq(Patient.class), any(), eq(SURVIVING))).thenReturn(List.of(survivor));
        when(resources.find(eq(Patient.class), any(), eq(RETIRED), anyInt()))
                .thenReturn(List.of(source))
                .thenReturn(List.of(replacedBy("A", patient("B", BORN)), survivor));
        when(request.execute()).thenThrow(new UnprocessableEntityException("replaced already"));

        assertThat(writer.write(merge(BORN))).isEmpty();
    }

    /** The first is temporary everywhere else, so both patients would wait for a day. */
    @Test
    void givesUpAtOnceOnWhatWillNotPass() {
        serverHas(List.of(survivor), List.of(source));
        when(request.execute()).thenThrow(new PreconditionFailedException("Number of resources with references to B"));
        assertThatExceptionOfType(FhirServerException.class).isThrownBy(() -> writer.write(merge(BORN)))
                .withMessageStartingWith("More than 512 resources")
                .satisfies(e -> assertThat(e.isTemporary()).isFalse());

        survivor.addLink().setType(LinkType.SEEALSO).setOther(new Reference("Patient/B"));
        assertThatExceptionOfType(FhirServerException.class).isThrownBy(() -> writer.write(merge(BORN)))
                .withMessageContaining("link").satisfies(e -> assertThat(e.isTemporary()).isFalse());
    }

    /** Seven of them, because no more than five are named. */
    @Test
    void givesUpOnA500IfAContainedResourceIsTheCause() {
        serverHas(List.of(survivor), List.of(source));
        when(request.execute()).thenThrow(new InternalErrorException("cannot be cast"));
        refersToTheSource(result("1", "Patient/C"), result("2", "Patient/B"), result("jane-doe", "Patient/B"),
                result("4", "Patient/B"), result("5", "Patient/B"), result("6", "Patient/B"),
                result("7", "Patient/B"), result("8", "Patient/B"));

        assertThatExceptionOfType(FhirServerException.class).isThrownBy(() -> writer.write(merge(BORN)))
                .withMessageEndingWith("first: Observation/2, Observation (with an ID that is not shown), "
                        + "Observation/4, Observation/5, Observation/6 and 2 more")
                .satisfies(e -> assertThat(e.isTemporary()).isFalse());
    }

    @Test
    void takesA500ForAnOutageIfNoContainedResourceIsTheCause() {
        serverHas(List.of(survivor), List.of(source));
        var outage = new InternalErrorException("no database");
        when(request.execute()).thenThrow(outage);

        refersToTheSource(result("1", "Patient/C"), result("2", null));
        assertStays(outage);
        // Not what the server has to change, because it does not refer to the patient from outside.
        source.addContained(result("3", "Patient/B"));
        refersToTheSource();
        assertStays(outage);
        when(search.execute()).thenThrow(new FhirClientConnectionException("no answer"));
        assertStays(outage);
    }

    /** The record that the server keeps of the merge would look like the cause. */
    @Test
    void takesA500ForAnOutageIfTheMergeIsDoneAllTheSame() {
        serverHas(List.of(survivor), List.of(source));
        var outage = new InternalErrorException("lost the database while committing");
        when(request.execute()).thenThrow(outage);
        var bundle = new Bundle();
        bundle.addEntry().setResource(replacedBy("A", patient("B", BORN)));
        bundle.addEntry().setResource(result("1", "Patient/B"));
        when(search.execute()).thenReturn(bundle);

        assertStays(outage);
    }

    /** The merge is done by then, whatever goes wrong afterwards. */
    @Test
    void looksForNoCauseIfOnlyTheCheckAfterTheMergeGetsA500() {
        serverHas(List.of(survivor), List.of(source));
        var outage = new InternalErrorException("no database");
        when(resources.takeBackFalseClaim(any(), any())).thenThrow(outage);
        refersToTheSource(result("1", "Patient/B"));

        assertStays(outage);

        verify(request).execute();
        verifyNoInteractions(search);
    }

    /** {@link ResourceWriter#repeatAfterConflict} makes a temporary failure of it. */
    private void assertStays(InternalErrorException outage) {
        assertThatExceptionOfType(InternalErrorException.class).isThrownBy(() -> writer.write(merge(BORN)))
                .isSameAs(outage);
    }

    /** What the server finds if it is asked for the retired patient and everything that refers to them. */
    private void refersToTheSource(Resource... others) {
        var bundle = new Bundle();
        bundle.addEntry().setResource(source);
        for (Resource other : others) {
            bundle.addEntry().setResource(other);
        }
        when(search.execute()).thenReturn(bundle);
    }

    /** @param contained whom the contained result refers to, or null for a result without a contained one */
    private static Observation result(String id, String contained) {
        var result = new Observation().setSubject(new Reference("Patient/B"));
        result.setId("Observation/" + id + "/_history/1");
        if (contained != null) {
            result.addContained(new Observation().setSubject(new Reference(contained)));
        }
        return result;
    }

    private void assertRefused(String birthDate, MessageIssue issue) {
        assertThat(writer.write(merge(birthDate))).containsExactly(issue);
        verifyNoInteractions(request);
    }

    private void serverHas(List<Patient> surviving, List<Patient> retired) {
        when(resources.find(eq(Patient.class), any(), eq(SURVIVING))).thenReturn(surviving);
        when(resources.find(eq(Patient.class), any(), eq(RETIRED), anyInt())).thenReturn(retired);
    }

    private static PatientMergeChanges merge(String birthDate) {
        return new PatientMergeChanges(SURVIVING, RETIRED, FieldValue.of(birthDate));
    }

    private static Patient patient(String id, String birthDate) {
        var patient = new Patient();
        patient.setId("Patient/" + id + "/_history/1");
        patient.getBirthDateElement().setValueAsString(birthDate);
        return patient;
    }

    private static Patient replacedBy(String id, Patient patient) {
        patient.setActive(false).addLink().setType(LinkType.REPLACEDBY).setOther(new Reference("Patient/" + id));
        return patient;
    }
}
