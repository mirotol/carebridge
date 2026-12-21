package io.github.mirotol.carebridge.security;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Sender tokens in memory, for tests that load {@link SecurityConfiguration} without a database. Tests in other
 * packages can create and revoke tokens through it.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestSenderTokens {

    @Bean
    InMemory senderTokens() {
        return new InMemory();
    }

    /** The same answers as the database would give, from a map. */
    public static final class InMemory extends SenderTokens {

        private record Stored(byte[] hash, Set<String> sources, Instant createdAt, Instant revokedAt) {
        }

        private final Map<String, Stored> byName = new ConcurrentHashMap<>();

        InMemory() {
            super(null);
        }

        /** @return a new token for these sources, as the command makes it */
        public String create(String name, String... sources) {
            String token = SenderTokenValues.newToken();
            if (!create(name, SenderTokenValues.hash(token).orElseThrow(), Set.of(sources))) {
                throw new IllegalStateException("There is already a token named " + name);
            }
            return token;
        }

        public void revokeToken(String name) {
            revoke(name);
        }

        @Override
        boolean create(String name, byte[] tokenHash, Set<String> sources) {
            return byName.putIfAbsent(name, new Stored(tokenHash, Set.copyOf(sources), Instant.now(), null)) == null;
        }

        @Override
        Optional<Sender> findSender(byte[] tokenHash) {
            return byName.entrySet().stream()
                    .filter(entry -> entry.getValue().revokedAt() == null
                            && Arrays.equals(entry.getValue().hash(), tokenHash))
                    .map(entry -> new Sender(entry.getKey(), entry.getValue().sources()))
                    .findFirst();
        }

        @Override
        Revocation revoke(String name) {
            Stored stored = byName.get(name);
            if (stored == null) {
                return Revocation.UNKNOWN;
            }
            if (stored.revokedAt() != null) {
                return Revocation.ALREADY_REVOKED;
            }
            byName.put(name, new Stored(stored.hash(), stored.sources(), stored.createdAt(), Instant.now()));
            return Revocation.REVOKED;
        }

        @Override
        List<Listed> findAll() {
            return byName.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> new Listed(entry.getKey(), entry.getValue().sources(),
                            entry.getValue().createdAt(), entry.getValue().revokedAt()))
                    .toList();
        }
    }
}
