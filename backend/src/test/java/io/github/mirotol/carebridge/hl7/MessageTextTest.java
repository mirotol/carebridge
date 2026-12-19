package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class MessageTextTest {

    private static final String NAME = "M\u00fcller";

    static Stream<Arguments> supportedCharacterSets() {
        return Stream.of(
                Arguments.of("", StandardCharsets.UTF_8),
                Arguments.of("UNICODE UTF-8", StandardCharsets.UTF_8),
                Arguments.of("8859/1", StandardCharsets.ISO_8859_1));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @MethodSource("supportedCharacterSets")
    void usesTheCharacterSetNamedInTheHeader(String named, Charset actual) {
        String message = message(named);

        assertThat(MessageText.decode(message.getBytes(actual))).isEqualTo(message);
    }

    @Test
    void marksBytesThatDoNotMatchTheCharacterSet() {
        assertThat(MessageText.decode(message("UNICODE UTF-8").getBytes(StandardCharsets.ISO_8859_1)))
                .isEqualTo(message("UNICODE UTF-8").replace('\u00fc', '\ufffd'));
        assertThat(MessageText.decode(message("ASCII").getBytes(StandardCharsets.ISO_8859_1)))
                .isEqualTo(message("ASCII").replace('\u00fc', '\ufffd'));
    }

    @Test
    void readsAMessageWithAnUnknownCharacterSetAsUtf8() {
        String message = message("8859/15");

        assertThat(MessageText.decode(message.getBytes(StandardCharsets.UTF_8))).isEqualTo(message);
        assertThat(MessageText.decode(message.getBytes(Charset.forName("ISO-8859-15"))))
                .isEqualTo(message.replace('\u00fc', '\ufffd'));
    }

    @Test
    void readsAMessageWithoutAHeader() {
        assertThat(MessageText.decode(("PID|1||" + NAME).getBytes(StandardCharsets.UTF_8))).isEqualTo("PID|1||" + NAME);
        assertThat(MessageText.decode(new byte[] {(byte) 0xff, 'h', 'i'})).isEqualTo("\ufffdhi");
    }

    /** Wrong line ends are a reason to reject a message, so they must not be tidied up here. */
    @Test
    void keepsTheLineEnds() {
        String message = "MSH|^~\\&|ADT1\r\nPID|1\rPV1|1\n";

        assertThat(MessageText.decode(message.getBytes(StandardCharsets.UTF_8))).isEqualTo(message);
    }

    private static String message(String characterSet) {
        return "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A01|MSG00001|P|2.5.1||||||" + characterSet + "\rPID|1||||" + NAME + "\r";
    }
}
