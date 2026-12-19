package io.github.mirotol.carebridge.ingestion;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param pollInterval how often to look for messages that are due
 * @param lease        how long an attempt may take before we assume that it has died
 * @param firstWait    the wait after the first failure. It doubles after each further one.
 * @param longestWait  where the doubling stops
 * @param maxAttempts  how many attempts to make before giving up, the first one included
 */
@ConfigurationProperties("carebridge.retry")
record RetryProperties(
        Duration pollInterval, Duration lease, Duration firstWait, Duration longestWait, int maxAttempts) {

    /** The wait after a failed attempt, without the random part. */
    Duration waitAfter(int attempt) {
        Duration wait = firstWait;
        for (int i = 1; i < attempt && wait.compareTo(longestWait) < 0; i++) {
            wait = wait.multipliedBy(2);
        }
        return wait.compareTo(longestWait) < 0 ? wait : longestWait;
    }
}
