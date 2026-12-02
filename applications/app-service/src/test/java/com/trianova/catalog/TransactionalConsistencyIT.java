package com.trianova.catalog;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.http.MediaType;
import org.springframework.r2dbc.core.DatabaseClient;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Consistencia transaccional: un cambio de negocio y su fila en el outbox se
 * confirman juntos o se descartan juntos. Nunca uno sin el otro.
 */
class TransactionalConsistencyIT extends AbstractServiceIT {

    @Autowired
    R2dbcEntityTemplate template;

    @Test
    void whenTheEventCannotBeWrittenThePriceChangeIsRolledBack() {
        String planId = createPlanWithMonthlyPrice(createAgent("atomic-agent"), 59900);
        DatabaseClient db = template.getDatabaseClient();

        // Simula una falla al escribir el evento: el outbox rechaza toda fila nueva.
        db.sql("ALTER TABLE outbox ADD CONSTRAINT test_block CHECK (false) NOT VALID").then().block();
        try {
            client.put().uri("/api/v1/admin/plans/{id}/price", planId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("billingCycle", "MONTHLY", "amount", 69900, "currency", "COP"))
                    .exchange()
                    .expectStatus().is5xxServerError();
        } finally {
            db.sql("ALTER TABLE outbox DROP CONSTRAINT test_block").then().block();
        }

        BigDecimal monthly = db.sql("SELECT amount FROM prices WHERE plan_id = :planId AND billing_cycle = 'MONTHLY'")
                .bind("planId", planId)
                .map(row -> row.get("amount", BigDecimal.class))
                .one()
                .block();
        assertEquals(0, new BigDecimal("59900").compareTo(monthly),
                "the price changed although its event was never written: got " + monthly);
    }
}
