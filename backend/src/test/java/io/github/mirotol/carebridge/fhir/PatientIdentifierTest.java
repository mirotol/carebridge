package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PatientIdentifierTest {

    @Test
    void parsesSystemAndValue() {
        assertThat(PatientIdentifier.parse("http://hospital.example/mrn|12345"))
                .isEqualTo(new PatientIdentifier("http://hospital.example/mrn", "12345"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345", "|12345", "http://hospital.example/mrn|", "|", ""})
    void rejectsAnIdentifierWithoutBothParts(String token) {
        assertThatIllegalArgumentException().isThrownBy(() -> PatientIdentifier.parse(token));
    }
}
