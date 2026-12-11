package com.wireplatform.clearance;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Transaction_Clearance_Service: API only; every /api/* call must carry a valid HMAC signature. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ClearanceApplication {
    public static void main(String[] args) {
        SpringApplication.run(ClearanceApplication.class, args);
    }
}
