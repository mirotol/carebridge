package io.github.mirotol.carebridge.terminology;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The codes for race and ethnicity of the US Centers for Disease Control and Prevention (CDC). A few of them are
 * categories, which the US Office of Management and Budget has defined. All others are details of a category.
 *
 * <p>They are read from two files of HL7 (ADR 30).
 *
 * @see <a href="https://terminology.hl7.org/5.0.0/CodeSystem-CDCREC.html">Race and ethnicity codes, CDC</a>
 */
public final class RaceAndEthnicityCodes {

    /** The address of the code system in FHIR. */
    public static final String SYSTEM = "urn:oid:2.16.840.1.113883.6.238";

    private static final Map<String, Concept> RACES = read("CodeSystem-v3-Race.json");
    private static final Map<String, Concept> ETHNICITIES = read("CodeSystem-v3-Ethnicity.json");

    /** @param category whether it is a category, and not a detail of one */
    public record Concept(String code, String display, boolean category) {
    }

    private RaceAndEthnicityCodes() {
    }

    public static Collection<Concept> races() {
        return RACES.values();
    }

    public static Collection<Concept> ethnicities() {
        return ETHNICITIES.values();
    }

    /** Returns nothing for a code that is not a race. */
    public static Optional<Concept> race(String code) {
        return Optional.ofNullable(RACES.get(code));
    }

    /** Returns nothing for a code that is not an ethnicity. */
    public static Optional<Concept> ethnicity(String code) {
        return Optional.ofNullable(ETHNICITIES.get(code));
    }

    private static Map<String, Concept> read(String file) {
        try (InputStream content = RaceAndEthnicityCodes.class.getResourceAsStream("/terminology/" + file)) {
            var concepts = new LinkedHashMap<String, Concept>();
            addAll(JsonMapper.shared().readTree(content).path("concept"), true, concepts);
            return Collections.unmodifiableMap(concepts);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** In the files, the details of a concept are inside it. The categories are at the top. */
    private static void addAll(JsonNode nodes, boolean category, Map<String, Concept> concepts) {
        for (JsonNode node : nodes) {
            String code = node.path("code").asString();
            concepts.put(code, new Concept(code, node.path("display").asString(), category));
            addAll(node.path("concept"), false, concepts);
        }
    }
}
