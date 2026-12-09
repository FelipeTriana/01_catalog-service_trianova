package com.trianova.catalog;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Reemplaza la validación contra Keycloak en las pruebas: dos tokens fijos con la misma
 * forma que los reales (los roles en realm_access.roles; sin roles, sin ese claim).
 */
@TestConfiguration
public class TestTokens {

    static final String ADMIN = "admin-token";
    static final String CUSTOMER = "customer-token";

    @Bean
    ReactiveJwtDecoder testJwtDecoder() {
        return token -> switch (token) {
            case ADMIN -> Mono.just(jwt(token).claim("realm_access", Map.of("roles", List.of("ADMIN"))).build());
            case CUSTOMER -> Mono.just(jwt(token).build());
            default -> Mono.error(new BadJwtException("unknown test token"));
        };
    }

    private static Jwt.Builder jwt(String token) {
        return Jwt.withTokenValue(token)
                .header("alg", "none")
                .subject(token)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60));
    }
}
