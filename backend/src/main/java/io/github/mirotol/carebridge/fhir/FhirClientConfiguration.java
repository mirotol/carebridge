package io.github.mirotol.carebridge.fhir;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FhirProperties.class)
class FhirClientConfiguration {

    /** Expensive to create and thread-safe, so the application shares a single instance. */
    @Bean
    FhirContext fhirContext() {
        return FhirContext.forR4();
    }

    @Bean
    IGenericClient fhirClient(FhirContext context, FhirProperties properties) {
        var factory = context.getRestfulClientFactory();
        factory.setConnectTimeout(Math.toIntExact(properties.connectTimeout().toMillis()));
        factory.setSocketTimeout(Math.toIntExact(properties.readTimeout().toMillis()));
        return factory.newGenericClient(properties.baseUrl().toString());
    }
}
