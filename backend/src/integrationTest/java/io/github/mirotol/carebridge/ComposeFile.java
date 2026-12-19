package io.github.mirotol.carebridge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.yaml.snakeyaml.Yaml;

/**
 * Reads image versions from infra/compose.yaml, so the tests cannot drift from the stack that
 * developers run.
 */
public final class ComposeFile {

    public static final Path REPO_ROOT = Path.of(System.getProperty("carebridge.repo-root"));

    private ComposeFile() {
    }

    public static String image(String service) {
        try (var compose = Files.newInputStream(REPO_ROOT.resolve("infra/compose.yaml"))) {
            Map<String, Map<String, Map<String, Object>>> root = new Yaml().load(compose);
            return (String) root.get("services").get(service).get("image");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
