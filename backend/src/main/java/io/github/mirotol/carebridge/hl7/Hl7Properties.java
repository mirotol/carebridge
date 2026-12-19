package io.github.mirotol.carebridge.hl7;

import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("carebridge.hl7")
record Hl7Properties(Map<String, Source> sources) {

    /**
     * A system that may send messages.
     *
     * @param timeZone           the zone of the hospital's clocks, for times sent without an offset
     * @param mrnSystems         the identifier system for each authority that assigns record numbers
     * @param visitNumberSystems the same for visit numbers. Kept apart because one authority usually
     *                           assigns both, and visit 12345 is not patient 12345.
     */
    record Source(
            String sendingApplication,
            String sendingFacility,
            ZoneId timeZone,
            Map<String, String> mrnSystems,
            Map<String, String> visitNumberSystems) {
    }

    Optional<Map.Entry<String, Source>> findSource(String application, String facility) {
        return sources.entrySet().stream()
                .filter(entry -> entry.getValue().sendingApplication().equals(application)
                        && entry.getValue().sendingFacility().equals(facility))
                .findFirst();
    }
}
