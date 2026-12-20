package io.github.mirotol.carebridge.ingestion;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({RetryProperties.class, MllpProperties.class})
@EnableScheduling
class IngestionConfiguration {
}
