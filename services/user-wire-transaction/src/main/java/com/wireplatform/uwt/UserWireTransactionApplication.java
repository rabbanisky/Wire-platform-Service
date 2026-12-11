package com.wireplatform.uwt;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** User-wire-transaction (App 1): users create wires in the UI; every wire is saved before it is submitted. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class UserWireTransactionApplication {
    public static void main(String[] args) {
        SpringApplication.run(UserWireTransactionApplication.class, args);
    }
}
