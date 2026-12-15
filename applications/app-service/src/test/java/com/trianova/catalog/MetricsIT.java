package com.trianova.catalog;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Métricas para Prometheus (bitácora, entrada 35). Viven en el puerto de administración,
 * que no se expone a internet, así Prometheus las lee sin token; el puerto de la API no
 * las ofrece.
 *
 * Spring Boot desactiva la exportación de métricas en las pruebas; esta clase la activa.
 */
@AutoConfigureObservability(tracing = false)
class MetricsIT extends AbstractServiceIT {

    @LocalServerPort
    int apiPort;

    @Test
    void prometheusReadsTheMetricsFromTheManagementPortWithoutAToken() {
        client.get().uri("/api/v1/agents").exchange().expectStatus().isOk();

        String metrics = management()
                .get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(metrics)
                .contains("outbox_pending ")
                .contains("outbox_oldest_pending_age_seconds ")
                .contains("outbox_relay_failures_total ")
                .contains("http_server_requests_seconds_count");
    }

    @Test
    void theApiPortDoesNotExposeTheActuator() {
        assertThat(managementPort).isNotEqualTo(apiPort);
        WebTestClient.bindToServer().baseUrl("http://localhost:" + apiPort).build()
                .get().uri("/actuator/prometheus").exchange()
                .expectStatus().value(status -> assertThat(status).isNotEqualTo(200));
    }
}
