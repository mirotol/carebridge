package io.github.mirotol.carebridge.fhir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.yaml.snakeyaml.Yaml;

/**
 * A disposable FHIR server on PostgreSQL. Image versions come from infra/compose.yaml, so the tests
 * cannot drift from the stack that developers run.
 */
final class FhirStack implements AutoCloseable {

    static final Path REPO_ROOT = Path.of(System.getProperty("carebridge.repo-root"));

    private final Network network = Network.newNetwork();
    private final PostgreSQLContainer database;
    private final GenericContainer<?> server;

    @SuppressWarnings("resource") // closed in close()
    FhirStack() {
        database = new PostgreSQLContainer(composeImage("fhir-db"))
                .withNetwork(network)
                .withNetworkAliases("fhir-db")
                .withDatabaseName("hapi");
        server = new GenericContainer<>(composeImage("fhir-server"))
                .withNetwork(network)
                .dependsOn(database)
                .withEnv("SPRING_DATASOURCE_URL", "jdbc:postgresql://fhir-db:5432/hapi")
                .withEnv("SPRING_DATASOURCE_USERNAME", database.getUsername())
                .withEnv("SPRING_DATASOURCE_PASSWORD", database.getPassword())
                .withEnv("SPRING_DATASOURCE_DRIVER_CLASS_NAME", "org.postgresql.Driver")
                .withEnv("HIBERNATE_DIALECT", "ca.uhn.fhir.jpa.model.dialect.HapiFhirPostgresDialect")
                .withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/actuator/health/readiness")
                        .withStartupTimeout(Duration.ofMinutes(3)));
    }

    void start() {
        server.start();
    }

    String baseUrl() {
        return "http://%s:%d/fhir".formatted(server.getHost(), server.getMappedPort(8080));
    }

    @Override
    public void close() {
        server.stop();
        database.stop();
        network.close();
    }

    private static String composeImage(String service) {
        try (var compose = Files.newInputStream(REPO_ROOT.resolve("infra/compose.yaml"))) {
            Map<String, Map<String, Map<String, Object>>> root = new Yaml().load(compose);
            return (String) root.get("services").get(service).get("image");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
