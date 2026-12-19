package io.github.mirotol.carebridge.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.PatientDetails;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.fhir.Visit;

@WebMvcTest(PatientController.class)
class PatientControllerTest {

    private static final PatientIdentifier MRN = new PatientIdentifier("http://hospital.example/mrn", "12345");
    private static final PatientSummary ADA = new PatientSummary("abc", "Ada Example", "1970", null, List.of(MRN));

    @Autowired
    private MockMvc http;

    @MockitoBean
    private PatientDirectory patients;

    @Test
    void findsPatientsByIdentifier() throws Exception {
        when(patients.findByIdentifier(MRN))
                .thenReturn(new PatientMatches(List.of(ADA), true));

        http.perform(get("/api/patients").param("identifier", MRN.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.patients[0].resourceId").value("abc"))
                .andExpect(jsonPath("$.patients[0].medicalRecordNumbers[0].system").value(MRN.system()))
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
        when(patients.find("abc")).thenReturn(Optional.of(new PatientDetails(ADA, List.of(full, empty), false)));

        http.perform(get("/api/patients/abc"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {
                          "patient": {
                            "resourceId": "abc", "name": "Ada Example", "birthDate": "1970", "gender": null,
                            "medicalRecordNumbers": [{"system": "http://hospital.example/mrn", "value": "12345"}]
                          },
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

    @Test
    void doesNotKnowAnUnknownPatient() throws Exception {
        when(patients.find("abc")).thenReturn(Optional.empty());

        http.perform(get("/api/patients/abc"))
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

        for (String url : List.of("/api/patients?family=example", "/api/patients/abc")) {
            http.perform(get(url))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.detail").value("The FHIR server did not complete the request"));
        }
    }
}
