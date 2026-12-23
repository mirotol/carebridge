package io.github.mirotol.carebridge.fhir;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("carebridge.fhir")
record FhirProperties(URI baseUrl, Duration connectTimeout, Duration readTimeout, Duration checkInterval) {
}
