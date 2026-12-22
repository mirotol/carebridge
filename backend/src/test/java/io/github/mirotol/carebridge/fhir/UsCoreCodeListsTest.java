package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class UsCoreCodeListsTest {

    /**
     * The checksums are those of the official lists, in the package us.nlm.vsac: 0.11.0, which US Core 6.1.0 names, for
     * the first eight, and 0.24.0 for the rest. src/main/resources/terminology/README.md says how they were made.
     */
    @ParameterizedTest
    @CsvSource({
            "2.16.840.1.114222.4.11.836, 6, ca809ec75d81ee85070e5cdabcd971dcc035e9f1a96b8922e47ae5257263a65a",
            "2.16.840.1.113883.1.11.14914, 921, 74902059610a9ceef57d32f90cb006e12b4da2b857eeb23d1006d52736d8a535",
            "2.16.840.1.113883.3.2074.1.1.3, 5, ae586ee9766fff6655f8ca3958bbf16c809b90295aaa4df0990b2b30efcff42e",
            "2.16.840.1.114222.4.11.837, 2, 784e47968168c450580dac9e746875b43ef9c91e0ddba4aedb13406b6d5c225c",
            "2.16.840.1.114222.4.11.877, 41, 346a80f9365790b5d37fc7a8f3811600e5dd75adde11690761c014ff6c473d65",
            "2.16.840.1.113762.1.4.1, 2, e305f6e97a5cb180edb2fa461fe5e01ecf4d18c35204a4402346afad664f1423",
            "2.16.840.1.113762.1.4.1021.102, 2, 75a78364221810e28724842c25e4a5ec6231e12b934775a96ca6e95ca7950c78",
            "2.16.840.1.113762.1.4.1021.103, 3, 38feed31eea3ec358150cbdc38e3b4c0bbf33d89fce56d0b6c538abc1fa75502",
            "2.16.840.1.113883.4.642.2.575, 9, 7772bf27a63dd02293819a060923ea054f451dab1b2dc6c12ef21ce01ec08e29",
            "2.16.840.1.113762.1.4.1267.25, 924, b534df73f79b2df94fe7e1fc2d60482f0d8f43865f8f843d82ebd7e2eecfec57",
            "2.16.840.1.113883.4.642.40.2.48.3, 5, c049bed7cddeec55b1754943914241f5334e7fdf37932c4b561724468ab2f027",
            "2.16.840.1.113883.4.642.40.2.48.1, 45, 91f01662fb985dc71f76bc5105c27a6137e4fc7a962f85e61fc617978273ad51",
            "2.16.840.1.113762.1.4.1021.24, 6, 233d490933cd5d771a64347c114e8ac5c488e7ceecb0e5458134798d91cfbac4"})
    void hasTheSameCodesAsTheOfficialList(String id, int size, String checksum) throws Exception {
        ValueSet list = UsCoreCodeLists.lists().stream()
                .filter(candidate -> candidate.getUrl().equals("http://cts.nlm.nih.gov/fhir/ValueSet/" + id))
                .findFirst().orElseThrow();
        List<String> codes = list.getCompose().getInclude().stream()
                .flatMap(part -> part.getConcept().stream().map(code -> part.getSystem() + "|" + code.getCode()))
                .sorted().toList();

        assertThat(codes).hasSize(size);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(String.join("\n", codes).getBytes(StandardCharsets.UTF_8)))).isEqualTo(checksum);
    }

    @Test
    void hasNoOtherList() {
        assertThat(UsCoreCodeLists.lists()).hasSize(13);
    }
}
