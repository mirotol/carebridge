package io.github.mirotol.carebridge.fhir;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.mirotol.carebridge.ComposeFile;

/** A disposable FHIR server on PostgreSQL. */
public final class FhirStack implements AutoCloseable {

    private final Network network = Network.newNetwork();
    private final PostgreSQLContainer database;
    private final GenericContainer<?> server;

    @SuppressWarnings("resource") // closed in close()
    public FhirStack() {
        database = new PostgreSQLContainer(ComposeFile.image("fhir-db"))
                .withNetwork(network)
                .withNetworkAliases("fhir-db")
                .withDatabaseName("hapi");
        server = new GenericContainer<>(ComposeFile.image("fhir-server"))
                .withNetwork(network)
                .withNetworkAliases("fhir-server")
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

    public void start() {
        server.start();
    }

    /** For containers that have to reach the server, which they find at fhir-server:8080. */
    public Network network() {
        return network;
    }

    /** Everything that the FHIR server has written to its log so far. */
    public String serverLog() {
        return server.getLogs();
    }

    /**
     * Lets the server answer reads but no writes, like a database whose disk is full. Unlike a stopped database, this
     * always shows as an answer with 500, and never as a timeout.
     */
    public void refuseWrites() {
        runOnDatabase("""
                create function refuse_write() returns trigger language plpgsql as
                $$ begin raise exception 'No space left' using errcode = 'disk_full'; end $$;
                create trigger refuse_write before insert on hfj_res_ver
                for each statement execute function refuse_write();
                """);
    }

    /** Ends what {@link #refuseWrites} has started. */
    public void allowWrites() {
        runOnDatabase("drop function refuse_write() cascade");
    }

    private void runOnDatabase(String sql) {
        try (var connection = DriverManager.getConnection(
                database.getJdbcUrl(), database.getUsername(), database.getPassword());
                var statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public String baseUrl() {
        return "http://%s:%d/fhir".formatted(server.getHost(), server.getMappedPort(8080));
    }

    @Override
    public void close() {
        server.stop();
        database.stop();
        network.close();
    }
}
