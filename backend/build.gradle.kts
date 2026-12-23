import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    id("org.springframework.boot") version "4.2.1"
}

group = "io.github.mirotol"
version = "0.1.0-SNAPSHOT"

val hapiFhirVersion = "9.0.1"
val hapiHl7v2Version = "2.6.0"
val archUnitVersion = "1.5.1"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(21) }
}

repositories { mavenCentral() }

testing {
    suites {
        named<JvmTestSuite>("test") {
            useJUnitJupiter()
            dependencies {
                implementation("com.tngtech.archunit:archunit:$archUnitVersion")
            }
            targets.all {
                testTask.configure {
                    // Some tests read the example messages or patients, so a change to one has to run them again.
                    inputs.dir(layout.projectDirectory.dir("../fixtures"))
                        .withPathSensitivity(PathSensitivity.RELATIVE)
                }
            }
        }
        // Needs Docker. Kept apart so that `./gradlew test` stays fast and runs anywhere.
        register<JvmTestSuite>("integrationTest") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                // For the helpers that build messages.
                implementation(sourceSets.test.get().output)
                // Its MLLP client is the sender in a test.
                implementation("ca.uhn.hapi:hapi-base:$hapiHl7v2Version")
                implementation("ca.uhn.hapi.fhir:hapi-fhir-client:$hapiFhirVersion")
                implementation("ca.uhn.hapi.fhir:hapi-fhir-structures-r4:$hapiFhirVersion")
                implementation("ca.uhn.hapi.fhir:hapi-fhir-validation:$hapiFhirVersion")
                implementation("org.flywaydb:flyway-core")
                implementation("org.testcontainers:testcontainers-postgresql")
                implementation("org.testcontainers:testcontainers-toxiproxy")
                implementation("org.yaml:snakeyaml")
            }
            targets.all {
                testTask.configure {
                    // Each test class starts its own containers, so classes can run side by side.
                    maxParallelForks = 2
                    // The tests read the real Compose file and fixtures, so both are inputs.
                    val infra = layout.projectDirectory.dir("../infra")
                    val fixtures = layout.projectDirectory.dir("../fixtures")
                    inputs.dir(infra).withPathSensitivity(PathSensitivity.RELATIVE)
                    inputs.dir(fixtures).withPathSensitivity(PathSensitivity.RELATIVE)
                    systemProperty("carebridge.repo-root", layout.projectDirectory.dir("..").asFile.path)
                    // Any free port, so that tests can run side by side and next to a running CareBridge.
                    systemProperty("carebridge.mllp.port", "0")
                }
            }
        }
    }
}

dependencies {
    val springBom = platform(SpringBootPlugin.BOM_COORDINATES)
    implementation(springBom)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // Lets Prometheus read the metrics.
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    implementation("ca.uhn.hapi:hapi-base:$hapiHl7v2Version")
    implementation("ca.uhn.hapi:hapi-structures-v251:$hapiHl7v2Version")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
    implementation("ca.uhn.hapi.fhir:hapi-fhir-client:$hapiFhirVersion")
    implementation("ca.uhn.hapi.fhir:hapi-fhir-structures-r4:$hapiFhirVersion")
    implementation("ca.uhn.hapi.fhir:hapi-fhir-validation:$hapiFhirVersion")
    runtimeOnly("ca.uhn.hapi.fhir:hapi-fhir-validation-resources-r4:$hapiFhirVersion")
    runtimeOnly("ca.uhn.hapi.fhir:hapi-fhir-caching-caffeine:$hapiFhirVersion")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    "integrationTestImplementation"(springBom)
    "integrationTestImplementation"("org.springframework.boot:spring-boot-starter-webmvc-test")
    "integrationTestImplementation"("org.springframework.boot:spring-boot-starter-security-test")
    "integrationTestImplementation"("org.springframework.boot:spring-boot-starter-jdbc")
    "integrationTestImplementation"("org.springframework.boot:spring-boot-testcontainers")
}

// The operator UI needs Node, so only the tasks that run or package the application depend on it.
val frontend = layout.projectDirectory.dir("../frontend")

val installFrontend by tasks.registering(Exec::class) {
    workingDir(frontend)
    commandLine("npm", "ci", "--no-audit", "--no-fund")
    inputs.files(frontend.file("package.json"), frontend.file("package-lock.json"))
    // npm writes this file last.
    outputs.file(frontend.file("node_modules/.package-lock.json"))
}

val buildFrontend by tasks.registering(Exec::class) {
    dependsOn(installFrontend)
    val output = layout.buildDirectory.dir("frontend/static")
    workingDir(frontend)
    commandLine("npm", "run", "build", "--", "--emptyOutDir", "--outDir", output.get().asFile.path)
    inputs.files(fileTree(frontend) { exclude("node_modules", "dist", "e2e", "test-results", "playwright-report") }).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(output)
}

// Spring Boot serves what it finds in "static" on the classpath.
val frontendClasspath = files(layout.buildDirectory.dir("frontend")) { builtBy(buildFrontend) }

tasks.bootRun { classpath(frontendClasspath) }
tasks.bootJar { classpath(frontendClasspath) }

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-classfile", "-Werror"))
}

tasks.withType<Test>().configureEach {
    // Gradle's default of 512 MB is not enough for the FHIR definitions that the tests load.
    maxHeapSize = "1g"
    testLogging { events("passed", "skipped", "failed") }
}

tasks.check { dependsOn(testing.suites.named("integrationTest")) }
