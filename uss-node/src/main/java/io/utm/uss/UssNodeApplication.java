package io.utm.uss;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class UssNodeApplication {
    public static void main(String[] args) {
        SpringApplication.run(UssNodeApplication.class, args);
    }
}
