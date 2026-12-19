package io.github.mirotol.carebridge.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientSummary;

@WebMvcTest(PatientController.class)
class PatientControllerTest {

    private static final PatientIdentifier MRN = new PatientIdentifier("http://hospital.example/mrn", "12345");

    @Autowired
    private MockMvc http;

    @MockitoBean
    private PatientDirectory patients;

    @Test
    void findsPatientsByIdentifier() throws Exception {
        when(patients.findByIdentifier(MRN))
                .thenReturn(List.of(new PatientSummary("abc", "Ada Example", "1970", null, List.of(MRN))));

        http.perform(get("/api/patients").param("identifier", MRN.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].resourceId").value("abc"))
                .andExpect(jsonPath("$[0].medicalRecordNumbers[0].system").value(MRN.system()));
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

        http.perform(get("/api/patients").param("family", "example"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("The FHIR server did not complete the request"));
    }
}
