package io.github.mirotol.carebridge.ingestion;

import java.net.InetAddress;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param address        where to listen. Loopback unless somebody changes it
 * @param port           0 for any free port
 * @param maxConnections how many senders may be connected at the same time
 * @param idleTimeout    how long a connection may be silent between two messages
 * @param messageTimeout how long a message may take to arrive, from its first byte to its last
 */
@ConfigurationProperties("carebridge.mllp")
record MllpProperties(
        InetAddress address, int port, int maxConnections, Duration idleTimeout, Duration messageTimeout) {
}
