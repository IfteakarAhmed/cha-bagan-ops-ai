package com.chabagan.ops.app.api;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** CORS for the operator console (a different origin in development). Origins come from {@code ops.cors.allowed-origins}. */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private final List<String> allowedOrigins;

    public CorsConfig(@Value("${ops.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,http://localhost:5174}")
                      List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("X-Role", "X-Actor", "Content-Type", "Idempotency-Key", "Accept", "Authorization")
                .exposedHeaders("X-Ops-Mode")
                .maxAge(3600);
    }
}
