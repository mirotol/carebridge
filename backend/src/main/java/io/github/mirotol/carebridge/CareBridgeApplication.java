package io.github.mirotol.carebridge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class CareBridgeApplication {

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(CareBridgeApplication.class, args)));
    }
}
