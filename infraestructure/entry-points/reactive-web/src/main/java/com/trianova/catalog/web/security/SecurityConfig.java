package com.trianova.catalog.web.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * El servicio es un resource server (especificación, sección 9; bitácora, entrada 34):
 * valida el JWT que emitió Keycloak y autoriza por rol. No hace login ni ve contraseñas.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    SecurityWebFilterChain securityFilterChain(ServerHttpSecurity http, ObjectMapper mapper) {
        ServerAuthenticationEntryPoint unauthenticated = (exchange, error) -> {
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            return problem(exchange, mapper, HttpStatus.UNAUTHORIZED,
                    "A valid access token is required", "UNAUTHENTICATED");
        };
        ServerAccessDeniedHandler forbidden = (exchange, error) -> problem(exchange, mapper, HttpStatus.FORBIDDEN,
                "You are not allowed to perform this operation", "FORBIDDEN");

        return http
                // API sin sesión ni cookies: cada petición trae su token, así que CSRF no aplica.
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(rules -> rules
                        .pathMatchers(HttpMethod.GET,
                                "/api/v1/agents", "/api/v1/agents/*", "/api/v1/agents/*/plans").permitAll()
                        // El actuator solo existe en el puerto de administración, que no se expone a
                        // internet (ManagementPortGuard impide que coincida con el de la API).
                        .pathMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .pathMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .anyExchange().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(unauthenticated)
                        .accessDeniedHandler(forbidden))
                .oauth2ResourceServer(oauth -> oauth
                        .authenticationEntryPoint(unauthenticated)
                        .accessDeniedHandler(forbidden)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(keycloakRoles())))
                .build();
    }

    /**
     * Keycloak entrega los roles en realm_access.roles; Spring no los busca ahí. Un
     * usuario sin roles recibe un token sin ese claim.
     */
    private static Converter<Jwt, Mono<AbstractAuthenticationToken>> keycloakRoles() {
        return jwt -> {
            Map<String, Object> access = jwt.getClaimAsMap("realm_access");
            Collection<?> roles = access != null && access.get("roles") instanceof Collection<?> found
                    ? found : List.of();
            List<SimpleGrantedAuthority> authorities = roles.stream()
                    .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                    .toList();
            return Mono.just(new JwtAuthenticationToken(jwt, authorities));
        };
    }

    /** Mismo formato RFC 7807 con "code" que el resto de los errores de la API. */
    private static Mono<Void> problem(ServerWebExchange exchange, ObjectMapper mapper,
                                      HttpStatus status, String detail, String code) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        return Mono.fromCallable(() -> serialize(mapper, body))
                .flatMap(bytes -> response.writeWith(Mono.just(response.bufferFactory().wrap(bytes))));
    }

    private static byte[] serialize(ObjectMapper mapper, ProblemDetail body) throws JsonProcessingException {
        return mapper.writeValueAsBytes(body);
    }
}
