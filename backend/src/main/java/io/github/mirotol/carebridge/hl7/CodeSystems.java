package io.github.mirotol.carebridge.hl7;

import java.util.Map;

/** The URIs of code systems. */
public final class CodeSystems {

    public static final String LOINC = "http://loinc.org";
    public static final String UCUM = "http://unitsofmeasure.org";

    /**
     * The names that mean the same in every message, whoever sends it.
     *
     * @see <a href="https://terminology.hl7.org/CodeSystem-v2-0396.html">HL7 table 0396</a>
     */
    private static final Map<String, String> STANDARD = Map.of("LN", LOINC, "UCUM", UCUM);

    private CodeSystems() {
    }

    /**
     * Returns null for a name that is neither a standard one nor configured for the source.
     *
     * @param name may be null
     */
    static String find(String name, Hl7Properties.Source source) {
        if (name == null) {
            return null;
        }
        String standard = STANDARD.get(name);
        return standard != null ? standard : source.codeSystems().get(name);
    }
}
