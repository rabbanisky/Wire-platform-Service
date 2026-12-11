package com.wireplatform.verification;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Customer_Transaction_Verification: risk rules, analyst console, forwards approved wires to clearance. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class VerificationApplication {
    public static void main(String[] args) {
        SpringApplication.run(VerificationApplication.class, args);
    }
}
