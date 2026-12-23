package io.github.mirotol.carebridge.security;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.audit.Refusal;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Who may call which address. Everything that is not listed here is refused, also for a supervisor, so that a new
 * endpoint is closed until somebody decides who may use it.
 *
 * <p>The API answers {@code 401} when nobody is logged in and {@code 403} when the role is not enough, as JSON like
 * its other errors. It never redirects to a login page, because the operator UI shows that page by itself.
 *
 * <p>There are two chains of filters. The first is only for HL7 over HTTP, which takes a sender token and nothing
 * else (ADR 21). The second is for people, who log in with a session (ADR 20).
 */
@Configuration(proxyBeanMethods = false)
// Tests that start CareBridge without a web server have nobody to log in.
@ConditionalOnWebApplication(type = Type.SERVLET)
public class SecurityConfiguration {

    /** Spring Security's prefix for a role among the authorities of a user. */
    static final String ROLE_PREFIX = "ROLE_";

    static final String LOGIN = "/api/login";
    static final String LOGOUT = "/api/logout";

    private static final String HL7_INTAKE = "/api/messages/hl7";

    /** The challenge of RFC 6750, section 3. Without an error code when the request had no token at all. */
    static final String NO_TOKEN = "Bearer realm=\"CareBridge\"";
    static final String INVALID_TOKEN = "Bearer realm=\"CareBridge\", error=\"invalid_token\"";

    private static final String OPERATOR = Role.OPERATOR.name();
    private static final String SUPERVISOR = Role.SUPERVISOR.name();

    @Bean
    PasswordEncoder passwordEncoder() {
        return Passwords.encoder();
    }

    /**
     * HL7 over HTTP, from programs rather than people: a sender token, and nothing else. A session cookie is not
     * even read, so a logged-in user cannot post messages, and there is no CSRF token, because senders are not
     * browsers. Whether the message comes from a source that the token may send for is decided where messages are
     * read, because this package knows nothing about HL7.
     */
    @Bean
    @Order(1)
    SecurityFilterChain senderFilterChain(
            HttpSecurity http,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors,
            SenderTokens tokens,
            AuditTrail audit,
            ObjectProvider<UserAccounts> accounts) throws Exception {
        var answers = new ProblemAnswers(errors);
        var events = new AccessEvents(audit, accounts);
        http
                .securityMatcher(pathPattern(POST, HL7_INTAKE))
                .authorizeHttpRequests(requests -> requests.anyRequest().hasAuthority(SenderTokenFilter.AUTHORITY))
                // Spring Security's word for "never read a session, never make one". The context of each request is
                // thrown away after it.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .addFilterBefore(new SenderTokenFilter(tokens, answers, events), AnonymousAuthenticationFilter.class)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> {
                            events.refused(Actor.unknown(), Refusal.NO_TOKEN);
                            answers.send(request, response, HttpStatus.UNAUTHORIZED,
                                    "Sending messages needs a sender token, in the header Authorization: Bearer <token>",
                                    NO_TOKEN);
                        })
                        // Cannot happen today: a sender has the one authority that this chain asks for.
                        .accessDeniedHandler((request, response, exception) -> answers.send(request, response,
                                HttpStatus.FORBIDDEN, "This sender may not do this")));
        return http.build();
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors,
            AuditTrail audit,
            ObjectProvider<UserAccounts> accounts) throws Exception {
        var answers = new ProblemAnswers(errors);
        var events = new AccessEvents(audit, accounts);
        http
                .authorizeHttpRequests(requests -> requests
                        // Lets Spring Boot show an error that happened elsewhere, instead of a 401 in its place.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(GET, "/api/session").authenticated()
                        .requestMatchers(GET, "/api/messages", "/api/messages/{id}", "/api/messages/{id}/attempts")
                                .hasAnyRole(OPERATOR, SUPERVISOR)
                        .requestMatchers(GET, "/api/overview").hasAnyRole(OPERATOR, SUPERVISOR)
                        .requestMatchers(POST, "/api/messages/{id}/retry").hasAnyRole(OPERATOR, SUPERVISOR)
                        // Lets an update replace a birth date that could belong to somebody else (ADR 23).
                        .requestMatchers(POST, "/api/messages/{id}/birth-date-approval").hasRole(SUPERVISOR)
                        // Patient data (ADR 13).
                        .requestMatchers(GET, "/api/messages/{id}/payload", "/api/messages/{id}/patients")
                                .hasRole(SUPERVISOR)
                        .requestMatchers(GET, "/api/patients", "/api/patients/**").hasRole(SUPERVISOR)
                        // Who looked at which patient is itself about patients (ADR 22).
                        .requestMatchers(GET, "/api/audit").hasRole(SUPERVISOR)
                        // The page of the operator UI and what it loads. They hold no data, and the login is one of
                        // their screens. Must match OperatorUiRoutes and the files that Vite builds.
                        .requestMatchers(GET, "/", "/index.html", "/favicon.svg", "/assets/**").permitAll()
                        .requestMatchers(GET, "/login", "/overview", "/messages", "/messages/*", "/patients",
                                "/patients/*", "/audit").permitAll()
                        .anyRequest().denyAll())
                .formLogin(login -> login
                        // The operator UI's own screen. Saying so also stops Spring Security from making one.
                        .loginPage("/login")
                        .loginProcessingUrl(LOGIN)
                        // The UI asks for /api/session next, which also gives it a new CSRF token.
                        .successHandler((request, response, authentication) -> {
                            events.loggedIn(authentication);
                            response.setStatus(HttpStatus.NO_CONTENT.value());
                        })
                        // The same for an unknown name, a wrong password and a disabled user.
                        .failureHandler((request, response, exception) -> {
                            events.loginFailed(request.getParameter("username"));
                            answers.send(request, response, HttpStatus.UNAUTHORIZED,
                                    "The user name or password is wrong");
                        }))
                .logout(logout -> logout
                        .logoutUrl(LOGOUT)
                        .deleteCookies("JSESSIONID")
                        .logoutSuccessHandler((request, response, authentication) -> {
                            events.loggedOut(authentication);
                            response.setStatus(HttpStatus.NO_CONTENT.value());
                        }))
                // The default, written out: the session gets a new ID at login, so that an ID that somebody
                // planted before the login is worthless afterwards.
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                // The token is in a cookie that the UI reads and sends back in a header (Spring Security's
                // guidance for single-page applications).
                .csrf(csrf -> csrf.spa())
                // Spring Security would otherwise keep the refused request in a new session, to repeat it after a
                // login. The UI does that by itself.
                .requestCache(cache -> cache.disable())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> answers.send(request, response,
                                HttpStatus.UNAUTHORIZED, "You are not logged in, or your session has ended"))
                        .accessDeniedHandler((request, response, exception) -> answers.send(request, response,
                                HttpStatus.FORBIDDEN, exception instanceof CsrfException
                                        ? "The request has no valid CSRF token. Load the page again"
                                        : "Your role does not allow this")));
        return http.build();
    }

    /** Lets Spring MVC write the answer, so that it looks like every other error of the API. */
    record ProblemAnswers(HandlerExceptionResolver errors) {

        void send(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String detail) {
            errors.resolveException(request, response, null, new ResponseStatusException(status, detail));
        }

        /** With a challenge in WWW-Authenticate, which RFC 6750 requires with a 401 to a bearer token. */
        void send(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String detail,
                String challenge) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
            send(request, response, status, detail);
        }
    }
}
