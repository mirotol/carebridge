package io.github.mirotol.carebridge.security;

import org.springframework.test.web.servlet.request.RequestPostProcessor;

import jakarta.servlet.http.Cookie;

/**
 * Sends a CSRF token as the operator UI does: the same value as the cookie {@code XSRF-TOKEN} and as the header
 * {@code X-XSRF-TOKEN}. CareBridge only checks that both are there and the same. Another site can neither read the
 * cookie nor set the header, so it cannot send both.
 *
 * <p>Spring Security's own {@code csrf()} is not used here: it changes how the application under test stores its
 * tokens, for every later test that shares the application.
 */
final class UiCsrfToken {

    private UiCsrfToken() {
    }

    static RequestPostProcessor uiCsrfToken() {
        return with("a-token-that-the-server-gave-out", "a-token-that-the-server-gave-out");
    }

    static RequestPostProcessor with(String cookie, String header) {
        return request -> {
            request.setCookies(new Cookie("XSRF-TOKEN", cookie));
            request.addHeader("X-XSRF-TOKEN", header);
            return request;
        };
    }
}
