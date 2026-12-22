package io.github.mirotol.carebridge.terminology;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.mirotol.carebridge.terminology.RaceAndEthnicityCodes.Concept;

class RaceAndEthnicityCodesTest {

    @Test
    void knowsTheCategoriesAndTheirDetails() {
        assertThat(RaceAndEthnicityCodes.races()).hasSize(921);
        assertThat(RaceAndEthnicityCodes.races()).filteredOn(Concept::category).extracting(Concept::code)
                .containsExactlyInAnyOrder("1002-5", "2028-9", "2054-5", "2076-8", "2106-3", "2131-1");
        assertThat(RaceAndEthnicityCodes.race("2034-7")).contains(new Concept("2034-7", "Chinese", false));

        assertThat(RaceAndEthnicityCodes.ethnicities()).hasSize(43);
        assertThat(RaceAndEthnicityCodes.ethnicities()).filteredOn(Concept::category).extracting(Concept::code)
                .containsExactlyInAnyOrder("2135-2", "2186-5");
        assertThat(RaceAndEthnicityCodes.ethnicity("2148-5")).contains(new Concept("2148-5", "Mexican", false));

        assertThat(RaceAndEthnicityCodes.race("2135-2")).isEmpty();
        assertThat(RaceAndEthnicityCodes.ethnicity("2106-3")).isEmpty();
    }

    /** So that nobody can change the codes without it being seen. */
    @Test
    void hasTheOfficialFiles() throws Exception {
        // Gradle runs the tests in the backend folder.
        Path folder = Path.of("src/main/resources/terminology");
        List<String> sums = Files.readAllLines(folder.resolve("SHA256SUMS"));

        assertThat(sums).hasSize(2).allSatisfy(line -> {
            String[] expected = line.split(" +");
            byte[] actual = MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(folder.resolve(expected[1])));
            assertThat(HexFormat.of().formatHex(actual)).as(expected[1]).isEqualTo(expected[0]);
        });
    }
}
