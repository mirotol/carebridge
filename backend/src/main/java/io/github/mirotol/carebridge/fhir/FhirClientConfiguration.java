package io.github.mirotol.carebridge.fhir;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.LenientErrorHandler;
import ca.uhn.fhir.rest.client.api.IGenericClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FhirProperties.class)
class FhirClientConfiguration {

    static final String TOLERANT_CLIENT = "tolerantFhirClient";

    /** Expensive to create and thread-safe, so the application shares a single instance. */
    @Bean
    FhirContext fhirContext() {
        return FhirContext.forR4();
    }

    @Bean
    IGenericClient fhirClient(FhirContext context, FhirProperties properties) {
        return client(context, properties);
    }

    /**
     * Only for showing data to people, see {@link #tolerantContext()}. Anything that writes uses the other client,
     * which refuses such data. Otherwise, a rule could take a status that it does not know for a missing one.
     */
    @Bean(defaultCandidate = false)
    @Qualifier(TOLERANT_CLIENT)
    IGenericClient tolerantFhirClient(FhirProperties properties) {
        return client(tolerantContext(), properties);
    }

    /**
     * Reads codes that FHIR R4 does not define as they are. By default, the FHIR library refuses the whole answer, and
     * one odd status would hide every other result of the patient.
     */
    static FhirContext tolerantContext() {
        FhirContext context = FhirContext.forR4();
        // Without its log, because that would contain the values.
        context.setParserErrorHandler(new LenientErrorHandler(false).setErrorOnInvalidValue(false));
        return context;
    }

    private static IGenericClient client(FhirContext context, FhirProperties properties) {
        var factory = context.getRestfulClientFactory();
        factory.setConnectTimeout(Math.toIntExact(properties.connectTimeout().toMillis()));
        factory.setSocketTimeout(Math.toIntExact(properties.readTimeout().toMillis()));
        return factory.newGenericClient(properties.baseUrl().toString());
    }
}
