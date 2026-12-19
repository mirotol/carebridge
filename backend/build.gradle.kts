import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    id("org.springframework.boot") version "4.2.1"
}

group = "io.github.mirotol"
version = "0.1.0-SNAPSHOT"

val hapiFhirVersion = "9.0.1"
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
        }
        // Needs Docker. Kept apart so that `./gradlew test` stays fast and runs anywhere.
        register<JvmTestSuite>("integrationTest") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                implementation("ca.uhn.hapi.fhir:hapi-fhir-client:$hapiFhirVersion")
                implementation("ca.uhn.hapi.fhir:hapi-fhir-structures-r4:$hapiFhirVersion")
                implementation("org.testcontainers:testcontainers-postgresql")
                implementation("org.yaml:snakeyaml")
            }
            targets.all {
                testTask.configure {
                    // The tests read the real Compose file and fixtures, so both are inputs.
                    val infra = layout.projectDirectory.dir("../infra")
                    val fixtures = layout.projectDirectory.dir("../fixtures")
                    inputs.dir(infra).withPathSensitivity(PathSensitivity.RELATIVE)
                    inputs.dir(fixtures).withPathSensitivity(PathSensitivity.RELATIVE)
                    systemProperty("carebridge.repo-root", layout.projectDirectory.dir("..").asFile.path)
                }
            }
        }
    }
}

dependencies {
    val springBom = platform(SpringBootPlugin.BOM_COORDINATES)
    implementation(springBom)
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("ca.uhn.hapi.fhir:hapi-fhir-client:$hapiFhirVersion")
    implementation("ca.uhn.hapi.fhir:hapi-fhir-structures-r4:$hapiFhirVersion")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    "integrationTestImplementation"(springBom)
    "integrationTestImplementation"("org.springframework.boot:spring-boot-starter-test")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-classfile", "-Werror"))
}

tasks.withType<Test>().configureEach {
    testLogging { events("passed", "skipped", "failed") }
}

tasks.check { dependsOn(testing.suites.named("integrationTest")) }
