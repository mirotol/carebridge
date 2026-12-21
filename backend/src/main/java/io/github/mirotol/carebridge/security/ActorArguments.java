package io.github.mirotol.carebridge.security;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import io.github.mirotol.carebridge.audit.Actor;

/**
 * Gives a controller the {@link Actor} of a request as an argument, for the audit trail, so that it need not know
 * Spring Security. Like {@link SenderArguments}.
 */
@Configuration(proxyBeanMethods = false)
class ActorArguments implements WebMvcConfigurer {

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new Resolver());
    }

    /** The actor of whoever is authenticated now: a logged-in user, or a sender with a token. */
    static Actor current() {
        return actorOf(SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication());
    }

    static Actor actorOf(Authentication authentication) {
        if (authentication instanceof SenderTokenFilter.SenderAuthentication sender) {
            return Actor.sender(sender.getName());
        }
        if (authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)) {
            return Actor.user(authentication.getName());
        }
        // The rules in SecurityConfiguration let nobody else reach an address whose controller takes an actor.
        throw new IllegalStateException("A request without a user or sender reached an address that needs one");
    }

    private static final class Resolver implements HandlerMethodArgumentResolver {

        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.getParameterType() == Actor.class;
        }

        @Override
        public Actor resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
                NativeWebRequest request, WebDataBinderFactory binders) {
            return current();
        }
    }
}
