package com.bidrush;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class BidRushApplication {

    public static void main(String[] args) {
        SpringApplication.run(BidRushApplication.class, args);
    }
}
