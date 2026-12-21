package io.github.mirotol.carebridge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import io.github.mirotol.carebridge.security.SenderCommand;
import io.github.mirotol.carebridge.security.UserCommand;

@SpringBootApplication
public class CareBridgeApplication {

    public static void main(String[] args) {
        if (UserCommand.isRequested(args)) {
            System.exit(UserCommand.run(args));
        }
        if (SenderCommand.isRequested(args)) {
            System.exit(SenderCommand.run(args));
        }
        SpringApplication.run(CareBridgeApplication.class, args);
    }
}
