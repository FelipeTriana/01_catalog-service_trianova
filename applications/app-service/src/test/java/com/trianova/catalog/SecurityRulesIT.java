package com.trianova.catalog;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.reactive.server.WebTestClient;

/** Reglas de acceso (especificación, sección 9) contra el servicio completo. */
class SecurityRulesIT extends AbstractServiceIT {

    @LocalServerPort
    int port;

    /** Cliente sin el token de administrador que las demás pruebas envían por defecto. */
    private WebTestClient anonymous() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void thePublicCatalogAndHealthNeedNoToken() {
        anonymous().get().uri("/api/v1/agents").exchange().expectStatus().isOk();
        anonymous().get().uri("/api/v1/agents/does-not-exist").exchange().expectStatus().isNotFound();
        anonymous().get().uri("/api/v1/agents/does-not-exist/plans").exchange().expectStatus().isNotFound();
        management().get().uri("/actuator/health").exchange().expectStatus().isOk();
        management().get().uri("/actuator/health/readiness").exchange().expectStatus().isOk();
        management().get().uri("/actuator/info").exchange().expectStatus().isOk();
    }

    @Test
    void administrationWithoutATokenIs401() {
        anonymous().get().uri("/api/v1/admin/agents").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
        anonymous().post().uri("/api/v1/admin/agents/x/publish").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void anInvalidTokenIs401() {
        anonymous().get().uri("/api/v1/admin/agents")
                .header(HttpHeaders.AUTHORIZATION, "Bearer forged")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void aUserWithoutTheAdminRoleIs403() {
        anonymous().get().uri("/api/v1/admin/agents")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.CUSTOMER)
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.FORBIDDEN)
                .expectBody().jsonPath("$.code").isEqualTo("FORBIDDEN");
    }

    @Test
    void anAdminCanAdminister() {
        client.get().uri("/api/v1/admin/agents").exchange().expectStatus().isOk();
    }

    @Test
    void anyOtherRouteNeedsAToken() {
        anonymous().post().uri("/api/v1/agents").exchange().expectStatus().isUnauthorized();
        anonymous().get().uri("/anything-else").exchange().expectStatus().isUnauthorized();
    }
}
