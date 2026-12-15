package dev.tollgate;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import java.util.TimeZone;

@SpringBootApplication
@ConfigurationPropertiesScan
public class TollgateApplication {

    public static void main(String[] args) {
        // Run in UTC. Some Windows machines report "Asia/Calcutta", which PostgreSQL may reject.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(TollgateApplication.class, args);
    }
}
