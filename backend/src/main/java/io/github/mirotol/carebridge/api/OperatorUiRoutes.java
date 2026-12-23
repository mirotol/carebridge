package io.github.mirotol.carebridge.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Answers the addresses of the operator UI with its only HTML page, so that they can be opened and reloaded.
 * The page then shows the right screen by itself. The paths are listed one by one, because a catch-all would
 * also answer a mistyped API address with HTML. They must match {@code frontend/src/routes.tsx}, and
 * {@code SecurityConfiguration} must let everybody open them.
 */
@Configuration(proxyBeanMethods = false)
class OperatorUiRoutes implements WebMvcConfigurer {

    private static final String PAGE = "forward:/index.html";

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/login").setViewName(PAGE);
        registry.addViewController("/overview").setViewName(PAGE);
        registry.addViewController("/messages").setViewName(PAGE);
        registry.addViewController("/messages/{id}").setViewName(PAGE);
        registry.addViewController("/patients").setViewName(PAGE);
        registry.addViewController("/patients/{id}").setViewName(PAGE);
        registry.addViewController("/audit").setViewName(PAGE);
    }
}
