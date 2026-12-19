package io.github.mirotol.carebridge.fhir;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import org.fhir.ucum.UcumEssenceService;
import org.fhir.ucum.UcumException;
import org.springframework.stereotype.Component;

/**
 * Recognizes units of measure in <a href="https://ucum.org/ucum">UCUM</a> notation. Uses the library and
 * the definitions with which the validator checks units, so that {@link ResourceValidator} never refuses
 * a unit that was valid here.
 */
@Component
public class UcumUnits {

    private final UcumEssenceService definitions;

    UcumUnits() {
        try (InputStream file = UcumEssenceService.class.getResourceAsStream("/ucum-essence.xml")) {
            definitions = new UcumEssenceService(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (UcumException e) {
            throw new IllegalStateException("The UCUM definitions cannot be read", e);
        }
    }

    /** Upper and lower case matter: "mg" is a milligram and "Mg" a megagram. */
    public boolean isValid(String code) {
        // Returns the reason why a unit is not valid.
        return definitions.validate(code) == null;
    }
}
