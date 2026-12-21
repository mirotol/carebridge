package io.github.mirotol.carebridge.security;

import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

/**
 * Finds the user who tries to log in. Because it exists, Spring Boot does not create its default user with a
 * generated password.
 *
 * <p>A disabled user is treated like an unknown one. Spring Security then checks a dummy password, so that the
 * answer takes about as long as for a real user, and the answer does not tell whether the name exists.
 */
@Component
class AccountUserDetailsService implements UserDetailsService {

    private final UserAccounts accounts;

    AccountUserDetailsService(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public UserDetails loadUserByUsername(String userName) {
        return accounts.findLogin(UserNames.normalize(userName))
                .map(login -> User.withUsername(login.userName())
                        .password(login.passwordHash())
                        .roles(login.role().name())
                        .build())
                // Without the name, which would end up in a log if anybody logged this.
                .orElseThrow(() -> new UsernameNotFoundException("No enabled user has this name"));
    }
}
