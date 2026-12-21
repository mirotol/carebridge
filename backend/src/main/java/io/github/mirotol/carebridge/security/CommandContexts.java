package io.github.mirotol.carebridge.security;

import java.util.Map;

import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts what a command of the jar needs, with the same database and settings as the application. */
final class CommandContexts {

    private CommandContexts() {
    }

    /** @param context the class that says what to load. Not a component, so that the application never finds it. */
    static ConfigurableApplicationContext start(Class<?> context, String[] springArguments) {
        var application = new SpringApplication(context);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        // Only problems, so that the answer of the command is not lost among the messages of Spring Boot.
        application.setDefaultProperties(Map.of("logging.level.root", "warn"));
        return application.run(springArguments);
    }
}
