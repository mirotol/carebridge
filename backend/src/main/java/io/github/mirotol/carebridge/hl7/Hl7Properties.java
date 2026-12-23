package io.github.mirotol.carebridge.hl7;

import java.time.Duration;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param processingId the only processing ID (MSH-11) that this installation accepts, such as P for production
 * @param sources      the systems that may send messages
 */
@ConfigurationProperties("carebridge.hl7")
record Hl7Properties(String processingId, Map<String, Source> sources) {

    Hl7Properties {
        if (processingId == null || processingId.isBlank()) {
            throw new IllegalArgumentException("carebridge.hl7.processing-id is missing");
        }
    }

    /**
     * A system that may send messages.
     *
     * @param timeZone           the zone of the hospital's clocks, for times sent without an offset
     * @param silenceLimit       how long it may normally send nothing, or null if nobody has said so. Only the hospital
     *                           can say it: a laboratory may be quiet for a whole night
     * @param mrnSystems         the identifier system for each authority that assigns record numbers
     * @param visitNumberSystems the same for visit numbers. Kept apart because one authority usually
     *                           assigns both, and visit 12345 is not patient 12345.
     * @param fillerOrderSystems the same for the numbers that a laboratory gives its orders
     * @param resultSystems      the system for the identifiers that CareBridge makes for single results,
     *                           for each authority that assigns order numbers. HL7 v2.5.1 has no field for
     *                           an identifier of its own.
     * @param codeSystems        the code system for each name that this source uses for its own codes
     */
    record Source(
            String sendingApplication,
            String sendingFacility,
            ZoneId timeZone,
            Duration silenceLimit,
            Map<String, String> mrnSystems,
            Map<String, String> visitNumberSystems,
            Map<String, String> fillerOrderSystems,
            Map<String, String> resultSystems,
            Map<String, String> codeSystems) {

        /** A source that never sends lab results needs no settings for them, and the other way round. */
        Source {
            if (silenceLimit != null && !silenceLimit.isPositive()) {
                throw new IllegalArgumentException("A silence-limit must be longer than nothing, such as 4h");
            }
            mrnSystems = orEmpty(mrnSystems);
            visitNumberSystems = orEmpty(visitNumberSystems);
            fillerOrderSystems = orEmpty(fillerOrderSystems);
            resultSystems = orEmpty(resultSystems);
            codeSystems = orEmpty(codeSystems);
        }

        private static Map<String, String> orEmpty(Map<String, String> systems) {
            return systems == null ? Map.of() : systems;
        }
    }

    Optional<Map.Entry<String, Source>> findSource(String application, String facility) {
        return sources.entrySet().stream()
                .filter(entry -> entry.getValue().sendingApplication().equals(application)
                        && entry.getValue().sendingFacility().equals(facility))
                .findFirst();
    }
}
