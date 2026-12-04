package com.chabagan.ops.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** One jar, two roles: Spring profile {@code api} (default) or {@code worker}. */
@SpringBootApplication
public class OpsApplication {
    public static void main(String[] args) {
        SpringApplication.run(OpsApplication.class, args);
    }
}
