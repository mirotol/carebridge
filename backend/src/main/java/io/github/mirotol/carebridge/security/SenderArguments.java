package io.github.mirotol.carebridge.security;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Gives a controller the {@link Sender} of a request as an argument, so that it need not know Spring Security. Only
 * the HL7 intake has one, because only its address takes a sender token.
 */
@Configuration(proxyBeanMethods = false)
class SenderArguments implements WebMvcConfigurer {

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new Resolver());
    }

    private static final class Resolver implements HandlerMethodArgumentResolver {

        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.getParameterType() == Sender.class;
        }

        @Override
        public Sender resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
                NativeWebRequest request, WebDataBinderFactory binders) {
            Authentication authentication = SecurityContextHolder.getContextHolderStrategy().getContext()
                    .getAuthentication();
            if (authentication instanceof SenderTokenFilter.SenderAuthentication sender) {
                return sender.getPrincipal();
            }
            // The rules in SecurityConfiguration let nobody else reach such a controller.
            throw new IllegalStateException("A request without a sender token reached an address that needs one");
        }
    }
}
