package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Reads lab results for tests, with the real parser. */
public final class LabMessages {

    /** The laboratory in application.yaml, so that the tests also check the real settings. */
    static final Hl7Properties.Source LABORATORY = configured("hospital-a-lab");

    private LabMessages() {
    }

    private static Hl7Properties.Source configured(String source) {
        return settings().sources().get(source);
    }

    /** The real ones, from application.yaml. */
    static Hl7Properties settings() {
        try {
            var file = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"));
            // Without the environment: a variable such as HOSPITAL_A_SILENCE_LIMIT must not change a test.
            return new Binder(ConfigurationPropertySources.from(file), new PropertySourcesPlaceholdersResolver(file))
                    .bind("carebridge.hl7", Hl7Properties.class).get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads a message that has no errors. */
    public static LabResults read(String message) {
        var issues = new ArrayList<MessageIssue>();
        LabResults results = read(message, LABORATORY, issues);
        assertThat(issues).isEmpty();
        return results;
    }

    static LabResults read(String message, Hl7Properties.Source source, List<MessageIssue> issues) {
        var parser = new MessageParser(new Hl7Properties("P", Map.of("laboratory", source)));
        ParsedMessage parsed = parser.parse(message.getBytes(StandardCharsets.UTF_8));
        issues.addAll(parsed.issues());
        return (LabResults) parsed.content();
    }

    /** Reads a message that has only the given segments of an order, and the patient with record number 12345. */
    public static LabResults readOrder(String... segments) {
        return read("MSH|^~\\&|LAB1|HOSP_A|CAREBRIDGE|CB|20261219104500||ORU^R01^ORU_R01|LAB1|P|2.5.1\r"
                + "PID|1||12345^^^HOSP_A^MR||||19700517\r" + String.join("\r", segments) + "\r");
    }

    /** @param name a file in fixtures/hl7 */
    public static String fixture(String name) {
        try {
            // Gradle runs the tests in the backend folder.
            return Files.readString(Path.of("../fixtures/hl7", name), StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
