package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Repetitions.isCut;
import static io.github.mirotol.carebridge.hl7.Repetitions.text;

import java.util.List;
import java.util.stream.Stream;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.v251.datatype.CE;
import ca.uhn.hl7v2.model.v251.datatype.ID;
import ca.uhn.hl7v2.model.v251.datatype.ST;
import ca.uhn.hl7v2.model.v251.segment.PID;

/** Reads the race and the ethnicity of a patient. */
final class RaceAndEthnicityReader {

    private RaceAndEthnicityReader() {
    }

    static RaceAndEthnicity read(PID patient) throws HL7Exception {
        return new RaceAndEthnicity(
                Repetitions.read(patient.getRace(), RaceAndEthnicityReader::toValue),
                Repetitions.read(patient.getEthnicGroup(), RaceAndEthnicityReader::toValue));
    }

    private static RaceOrEthnicity toValue(CE value) throws HL7Exception {
        List<RaceOrEthnicity.Code> codes = Stream.of(
                        toCode(value.getIdentifier(), value.getText(), value.getNameOfCodingSystem()),
                        toCode(value.getAlternateIdentifier(), value.getAlternateText(),
                                value.getNameOfAlternateCodingSystem()))
                .filter(code -> code.code() != null || code.text() != null)
                .toList();
        return new RaceOrEthnicity(codes, isCut(value.getComponents()));
    }

    /** What is left of a cut part would say something else, such as "Black" instead of "Black & White". */
    private static RaceOrEthnicity.Code toCode(ST code, ST text, ID codeSystem) throws HL7Exception {
        return new RaceOrEthnicity.Code(
                // Without the name of its list, a code could seem to be from another one.
                isCut(code, codeSystem) ? null : text(code),
                isCut(text) ? null : text(text),
                text(codeSystem));
    }
}
