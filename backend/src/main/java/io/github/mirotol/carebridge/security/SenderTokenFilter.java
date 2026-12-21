package io.github.mirotol.carebridge.security;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.Refusal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Finds the sender of a request by the token in {@code Authorization: Bearer <token>} (RFC 6750, section 2.1).
 *
 * <p>A request without a bearer token goes on without a sender, and the rules refuse it with {@code 401}. A token
 * that is unknown or revoked is refused here, with {@code 401} and {@code error="invalid_token"} (section 3.1).
 *
 * <p>Not a bean: Spring Boot would otherwise add it to every request, outside the chain it belongs to.
 */
final class SenderTokenFilter extends OncePerRequestFilter {

    /** The one authority of a sender. Users have roles; a sender has only this. */
    static final String AUTHORITY = "SENDER";

    /** RFC 9110, section 11.1: the name of the scheme is case-insensitive. */
    private static final String SCHEME = "bearer";

    private static final Logger log = LoggerFactory.getLogger(SenderTokenFilter.class);

    private final SenderTokens tokens;
    private final SecurityConfiguration.ProblemAnswers answers;
    private final AccessEvents events;
    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

    SenderTokenFilter(SenderTokens tokens, SecurityConfiguration.ProblemAnswers answers, AccessEvents events) {
        this.tokens = tokens;
        this.answers = answers;
        this.events = events;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<String> token = bearerToken(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (token.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        Optional<Sender> sender = SenderTokenValues.hash(token.get()).flatMap(tokens::findSender);
        if (sender.isEmpty()) {
            // Never the token, not even a part of it.
            log.warn("Refused a request with a sender token that is unknown or revoked");
            events.refused(Actor.unknown(), Refusal.INVALID_TOKEN);
            answers.send(request, response, HttpStatus.UNAUTHORIZED,
                    "The sender token is unknown or has been revoked", SecurityConfiguration.INVALID_TOKEN);
            return;
        }
        var context = contexts.createEmptyContext();
        context.setAuthentication(new SenderAuthentication(sender.get()));
        contexts.setContext(context);
        chain.doFilter(request, response);
    }

    /** Nothing if the header is missing or uses another scheme, which counts as no credentials at all. */
    static Optional<String> bearerToken(String header) {
        if (header == null) {
            return Optional.empty();
        }
        String[] parts = header.strip().split(" +", 2);
        if (!parts[0].toLowerCase(Locale.ROOT).equals(SCHEME)) {
            return Optional.empty();
        }
        // "Bearer" alone is a bearer token that is wrong, not a missing one.
        return Optional.of(parts.length == 2 ? parts[1] : "");
    }

    /** A sender who has shown a valid token. */
    static final class SenderAuthentication extends AbstractAuthenticationToken {

        private static final long serialVersionUID = 1L;

        private final Sender sender;

        SenderAuthentication(Sender sender) {
            super(List.of(new SimpleGrantedAuthority(AUTHORITY)));
            this.sender = sender;
            setAuthenticated(true);
        }

        @Override
        public Sender getPrincipal() {
            return sender;
        }

        /** The token is not kept. */
        @Override
        public Object getCredentials() {
            return null;
        }

        @Override
        public String getName() {
            return sender.name();
        }
    }
}
