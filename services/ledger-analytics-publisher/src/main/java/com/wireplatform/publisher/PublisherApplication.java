package com.wireplatform.publisher;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Streams every new clearance-ledger entry from MongoDB to Pub/Sub (-> BigQuery). Requirement 3. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class PublisherApplication {
    public static void main(String[] args) {
        SpringApplication.run(PublisherApplication.class, args);
    }
}
