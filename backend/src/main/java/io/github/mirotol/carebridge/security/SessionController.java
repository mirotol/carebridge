package io.github.mirotol.carebridge.security;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells the operator UI who is logged in. Logging in and out are handled by Spring Security, at the addresses in
 * {@link SecurityConfiguration}.
 */
@RestController
class SessionController {

    private final Duration timeout;

    SessionController(@Value("${server.servlet.session.timeout}") Duration timeout) {
        this.timeout = timeout;
    }

    /** Only for somebody who is logged in. Everybody else gets 401, which tells the UI to show the login. */
    @GetMapping("/api/session")
    CurrentUser current(Authentication authentication) {
        Role role = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith(SecurityConfiguration.ROLE_PREFIX))
                .map(authority -> Role.valueOf(authority.substring(SecurityConfiguration.ROLE_PREFIX.length())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A user without a role has logged in"));
        return new CurrentUser(authentication.getName(), role, timeout.toSeconds());
    }
}
