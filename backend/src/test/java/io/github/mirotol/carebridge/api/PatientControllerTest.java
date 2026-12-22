package io.github.mirotol.carebridge.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.audit.SearchField;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.LabReport;
import io.github.mirotol.carebridge.fhir.LabReportDirectory;
import io.github.mirotol.carebridge.fhir.LabReports;
import io.github.mirotol.carebridge.fhir.PatientAddress;
import io.github.mirotol.carebridge.fhir.PatientContact;
import io.github.mirotol.carebridge.fhir.PatientDetails;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.fhir.Visit;
import io.github.mirotol.carebridge.security.SecurityConfiguration;
import io.github.mirotol.carebridge.security.TestSenderTokens;

@WebMvcTest(PatientController.class)
@Import({SecurityConfiguration.class, TestSenderTokens.class, TestAuditTrail.class})
// Who may call what is in AccessRulesTest. Patient data is for supervisors.
@WithMockUser(roles = "SUPERVISOR")
class PatientControllerTest {

    private static final PatientIdentifier MRN = new PatientIdentifier("http://hospital.example/mrn", "12345");
    private static final PatientSummary ADA = new PatientSummary(
            "abc", "Ada Example", "1970", null, List.of(MRN), List.of(), false, List.of());
    private static final PatientDetails ADA_WITHOUT_VISITS =
            new PatientDetails(ADA, List.of(), List.of(), List.of(), false);

    @Autowired
    private MockMvc http;

    @MockitoBean
    private PatientDirectory patients;

    @MockitoBean
    private LabReportDirectory labReports;

    @Autowired
    private TestAuditTrail.InMemory audit;

    @BeforeEach
    void startAfresh() {
        audit.clear();
    }

    @Test
    void findsPatientsByIdentifier() throws Exception {
        when(patients.findByIdentifier(MRN))
                .thenReturn(new PatientMatches(List.of(ADA), true));

        http.perform(get("/api/patients").param("identifier", MRN.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.patients[0].resourceId").value("abc"))
                .andExpect(jsonPath("$.patients[0].medicalRecordNumbers[0].system").value(MRN.system()))
                // Only what is needed to tell patients apart, so no address and no phone number.
                .andExpect(jsonPath("$.patients[0].keys()").value(containsInAnyOrder("resourceId", "name", "birthDate",
                        "gender", "medicalRecordNumbers", "retiredRecordNumbers", "replaced", "replacedBy")))
                .andExpect(jsonPath("$.hasMore").value(true));
    }

    @Test
    void findsPatientsByFamilyName() throws Exception {
        when(patients.findByFamilyName("example")).thenReturn(new PatientMatches(List.of(ADA), false));

        http.perform(get("/api/patients").param("family", "example"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.patients[0].resourceId").value("abc"))
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    /** The operator UI depends on these names, and on times that nobody has converted. */
    @Test
    void showsAPatientWithTheirVisits() throws Exception {
        var full = new Visit("v1", List.of(new Visit.Number("http://hospital.example/visit", "V9001")), "in-progress",
                new Visit.Code("http://terminology.hl7.org/CodeSystem/v3-ActCode", "IMP", null),
                List.of(new Visit.Type("Check-up",
                        List.of(new Visit.Code("http://snomed.info/sct", "185349003", null)))),
                "2026-12-19T08:15:00-05:00", "2026-12-20");
        var empty = new Visit("v2", List.of(), null, null, List.of(), null, null);
        when(patients.find("abc")).thenReturn(Optional.of(new PatientDetails(ADA,
                List.of(new PatientAddress("home", null, List.of("12 Example Street", "Exampletown NY 99999", "USA"),
                        null, "2026-12-31")),
                List.of(new PatientContact("phone", "mobile", "+1 212 5550102", null, null),
                        new PatientContact("email", null, "ada@example.com", null, null)),
                List.of(full, empty), false)));

        http.perform(get("/api/patients/abc"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {
                          "patient": {
                            "resourceId": "abc", "name": "Ada Example", "birthDate": "1970", "gender": null,
                            "medicalRecordNumbers": [{"system": "http://hospital.example/mrn", "value": "12345"}],
                            "retiredRecordNumbers": [], "replaced": false, "replacedBy": []
                          },
                          "addresses": [{
                            "use": "home", "type": null,
                            "lines": ["12 Example Street", "Exampletown NY 99999", "USA"],
                            "from": null, "until": "2026-12-31"
                          }],
                          "contacts": [
                            {"system": "phone", "use": "mobile", "value": "+1 212 5550102", "from": null, "until": null},
                            {"system": "email", "use": null, "value": "ada@example.com", "from": null, "until": null}
                          ],
                          "visits": [
                            {
                              "resourceId": "v1",
                              "visitNumbers": [{"system": "http://hospital.example/visit", "value": "V9001"}],
                              "status": "in-progress",
                              "visitClass": {
                                "system": "http://terminology.hl7.org/CodeSystem/v3-ActCode",
                                "code": "IMP",
                                "display": null
                              },
                              "types": [{
                                "text": "Check-up",
                                "codes": [{"system": "http://snomed.info/sct", "code": "185349003", "display": null}]
                              }],
                              "start": "2026-12-19T08:15:00-05:00",
                              "end": "2026-12-20"
                            },
                            {
                              "resourceId": "v2", "visitNumbers": [], "status": null, "visitClass": null,
                              "types": [], "start": null, "end": null
                            }
                          ],
                          "hasMoreVisits": false
                        }
                        """, JsonCompareMode.STRICT));
    }

    /** Numbers are text, because JavaScript would drop the last digit of 4.30. */
    @Test
    void showsTheLabReportsOfAPatient() throws Exception {
        var potassium = new LabReport.Result(true, "Potassium", "corrected",
                new LabReport.Value("Quantity", "4.30 mmol/L", null), null, List.of("Normal"),
                List.of("3.5 to 5.1 mmol/L"), new LabReport.Time("2026-12-19T09:00:00-05:00", null, null), false);
        var missing = new LabReport.Result(false, null, null, null, null, List.of(), List.of(), null, false);
        when(labReports.findByPatient("abc")).thenReturn(Optional.of(new LabReports(List.of(new LabReport("r1",
                List.of(new LabReport.OrderNumber("https://lab.example/order", "L-1")), "Electrolytes", "corrected",
                new LabReport.Time(null, "2026-12-19", null), "2026-12-19T11:15:00-05:00",
                List.of(potassium, missing), true)), true)));

        http.perform(get("/api/patients/abc/lab-reports"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {
                          "reports": [{
                            "resourceId": "r1",
                            "orderNumbers": [{"system": "https://lab.example/order", "value": "L-1"}],
                            "name": "Electrolytes",
                            "status": "corrected",
                            "observed": {"at": null, "start": "2026-12-19", "end": null},
                            "issued": "2026-12-19T11:15:00-05:00",
                            "results": [
                              {
                                "found": true, "test": "Potassium", "status": "corrected",
                                "value": {"type": "Quantity", "text": "4.30 mmol/L", "time": null},
                                "absentReason": null, "flags": ["Normal"], "referenceRanges": ["3.5 to 5.1 mmol/L"],
                                "observed": {"at": "2026-12-19T09:00:00-05:00", "start": null, "end": null},
                                "hasMoreDetails": false
                              },
                              {
                                "found": false, "test": null, "status": null, "value": null, "absentReason": null,
                                "flags": [], "referenceRanges": [], "observed": null, "hasMoreDetails": false
                              }
                            ],
                            "hasMoreDetails": true
                          }],
                          "hasMore": true
                        }
                        """, JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/patients/abc", "/api/patients/abc/lab-reports"})
    void doesNotKnowAnUnknownPatient(String url) throws Exception {
        when(patients.find("abc")).thenReturn(Optional.empty());
        when(labReports.findByPatient("abc")).thenReturn(Optional.empty());

        http.perform(get(url))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No patient has this ID"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/patients",
            "/api/patients?family=",
            "/api/patients?identifier=12345",
            "/api/patients?family=a&identifier=b|c"})
    void refusesAnUnclearSearch(String url) throws Exception {
        http.perform(get(url)).andExpect(status().isBadRequest());
    }

    @Test
    void reportsAnUnavailableFhirServerWithoutInternalDetails() throws Exception {
        FhirServerException failure = mock();
        when(failure.getMessage()).thenReturn("Could not reach the FHIR server at http://internal:8080");
        when(patients.findByFamilyName("example")).thenThrow(failure);
        when(patients.find("abc")).thenThrow(failure);
        when(labReports.findByPatient("abc")).thenThrow(failure);

        for (String url : List.of(
                "/api/patients?family=example", "/api/patients/abc", "/api/patients/abc/lab-reports")) {
            http.perform(get(url))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.detail").value("The FHIR server did not complete the request"));
        }
    }

    /** Which field and how many were found, but never the name or number that was searched for. */
    @Test
    void recordsASearchWithoutWhatWasSearchedFor() throws Exception {
        when(patients.findByFamilyName("example")).thenReturn(new PatientMatches(List.of(ADA), true));
        when(patients.findByIdentifier(MRN)).thenReturn(new PatientMatches(List.of(), false));

        http.perform(get("/api/patients").param("family", "example")).andExpect(status().isOk());
        http.perform(get("/api/patients").param("identifier", MRN.toString())).andExpect(status().isOk());

        assertThat(audit.recorded()).containsExactly(
                AuditRecord.patientSearch(Actor.user("user"), SearchField.FAMILY_NAME, 1, true),
                AuditRecord.patientSearch(Actor.user("user"), SearchField.RECORD_NUMBER, 0, false));
        assertThat(audit.recorded().toString()).doesNotContain("example", "12345", "Ada", "abc");
    }

    @Test
    void recordsWhoLookedAtWhichPatient() throws Exception {
        when(patients.find("abc")).thenReturn(Optional.of(ADA_WITHOUT_VISITS));
        when(labReports.findByPatient("abc")).thenReturn(Optional.of(new LabReports(List.of(), false)));

        http.perform(get("/api/patients/abc")).andExpect(status().isOk());
        http.perform(get("/api/patients/abc/lab-reports")).andExpect(status().isOk());

        assertThat(audit.recorded()).containsExactly(
                AuditRecord.aboutPatient(AuditEvent.PATIENT_VIEWED, Actor.user("user"), "abc"),
                AuditRecord.aboutPatient(AuditEvent.LAB_REPORTS_VIEWED, Actor.user("user"), "abc"));
    }

    @Test
    void recordsNothingForAPatientWhoDoesNotExist() throws Exception {
        when(patients.find("nobody")).thenReturn(Optional.empty());

        http.perform(get("/api/patients/nobody")).andExpect(status().isNotFound());
        assertThat(audit.recorded()).isEmpty();
    }

    /** Nobody sees patient data without a record of it. */
    @Test
    void showsNothingIfItCannotBeRecorded() throws Exception {
        when(patients.findByFamilyName("example")).thenReturn(new PatientMatches(List.of(ADA), false));
        when(patients.find("abc")).thenReturn(Optional.of(ADA_WITHOUT_VISITS));
        when(labReports.findByPatient("abc")).thenReturn(Optional.of(new LabReports(List.of(), false)));
        audit.breakIt();

        for (var request : List.of(get("/api/patients").param("family", "example"), get("/api/patients/abc"),
                get("/api/patients/abc/lab-reports"))) {
            String answer = http.perform(request)
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.detail").value(
                            "CareBridge could not record this in its audit trail, so it did nothing and shows "
                                    + "nothing. Try again later"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(answer).doesNotContain("Ada", "12345", "abc");
        }
    }
}
