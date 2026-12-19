package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;

import io.github.mirotol.carebridge.hl7.CodedText;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Translates codes to FHIR. A code means nothing without its code system, so one from a system that we do
 * not know is left out with a warning, and only its text stays.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-datatype-cwe-to-codeableconcept.html">official map</a>
 */
final class Concepts {

    private Concepts() {
    }

    /** Returns null and adds an error if nothing is left that says what is meant. */
    static CodeableConcept toConcept(CodedText coded, String location, List<MessageIssue> issues) {
        var concept = new CodeableConcept();
        boolean unknown = false;
        for (CodedText.Code code : coded.codes()) {
            if (code.code() != null && code.system() != null) {
                concept.addCoding(new Coding(code.system(), code.code(), code.text()));
            } else {
                unknown |= code.code() != null;
            }
        }
        concept.setText(Optional.ofNullable(coded.originalText()).orElseGet(() -> coded.codes().stream()
                .map(CodedText.Code::text).filter(Objects::nonNull).findFirst().orElse(null)));
        if (concept.isEmpty()) {
            issues.add(MessageIssue.error(UNKNOWN_CODE, location,
                    "The code has no code system that is configured for this source, and no text either"));
            return null;
        }
        if (unknown) {
            issues.add(MessageIssue.warning(UNKNOWN_CODE, location,
                    "A code without a code system that is configured for this source was left out"));
        }
        return concept;
    }
}
