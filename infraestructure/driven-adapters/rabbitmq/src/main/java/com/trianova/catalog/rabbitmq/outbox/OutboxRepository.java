package com.trianova.catalog.rabbitmq.outbox;

import com.trianova.catalog.domain.common.event.DomainEvent;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;

/**
 * Acceso a la tabla outbox con SQL explícito. Se usa DatabaseClient (y no un
 * repositorio de Spring Data) porque la columna payload es JSONB y hay que
 * convertirla con CAST al escribir y a texto al leer.
 */
@Repository
public class OutboxRepository {

    private final DatabaseClient db;

    public OutboxRepository(R2dbcEntityTemplate template) {
        this.db = template.getDatabaseClient();
    }

    public Mono<Void> insert(DomainEvent event, String payload) {
        return db.sql("""
                        INSERT INTO outbox (id, aggregate_type, aggregate_id, event_type, payload, created_at)
                        VALUES (:id, :aggregateType, :aggregateId, :eventType, CAST(:payload AS JSONB), :createdAt)
                        """)
                .bind("id", event.eventId())
                .bind("aggregateType", event.aggregateType())
                .bind("aggregateId", event.aggregateId())
                .bind("eventType", event.type())
                .bind("payload", payload)
                .bind("createdAt", event.occurredAt())
                .then();
    }

    /**
     * Intenta tomar el lock del relay para la transacción actual, sin esperar. PostgreSQL
     * se lo da a una sola transacción a la vez en toda la base: con varias instancias del
     * servicio, solo un relay envía en cada vuelta (bitácora, entrada 28). Se libera solo
     * al terminar la transacción, también si la conexión se corta.
     */
    public Mono<Boolean> tryAcquireRelayLock() {
        return db.sql("SELECT pg_try_advisory_xact_lock(hashtext('catalog-service.outbox-relay')) AS acquired")
                .map((row, meta) -> row.get("acquired", Boolean.class))
                .one();
    }

    /** Cuántos eventos esperan y cuándo se creó el más viejo (null si no hay ninguno). */
    public Mono<PendingStats> pendingStats() {
        return db.sql("SELECT COUNT(*) AS pending, MIN(created_at) AS oldest FROM outbox WHERE published_at IS NULL")
                .map((row, meta) -> new PendingStats(
                        row.get("pending", Long.class),
                        row.get("oldest", Instant.class)))
                .one();
    }

    public record PendingStats(long count, Instant oldest) {
    }

    /** Las más antiguas primero: el orden de envío respeta el orden en que ocurrieron. */
    public Flux<OutboxMessage> findPending(int limit) {
        return db.sql("""
                        SELECT id, event_type, payload::text AS payload, created_at
                        FROM outbox
                        WHERE published_at IS NULL
                        ORDER BY created_at
                        LIMIT :limit
                        """)
                .bind("limit", limit)
                .map((row, meta) -> new OutboxMessage(
                        row.get("id", String.class),
                        row.get("event_type", String.class),
                        row.get("payload", String.class),
                        row.get("created_at", Instant.class)))
                .all();
    }

    /** Borra hasta limit eventos ya publicados antes de cutoff; devuelve cuántos borró. */
    public Mono<Long> deletePublishedBefore(Instant cutoff, int limit) {
        return db.sql("""
                        DELETE FROM outbox
                        WHERE id IN (
                            SELECT id FROM outbox
                            WHERE published_at IS NOT NULL AND published_at < :cutoff
                            ORDER BY published_at
                            LIMIT :limit)
                        """)
                .bind("cutoff", cutoff)
                .bind("limit", limit)
                .fetch().rowsUpdated();
    }

    public Mono<Void> markPublished(String id) {
        return db.sql("UPDATE outbox SET published_at = :now WHERE id = :id")
                .bind("now", Instant.now())
                .bind("id", id)
                .then();
    }
}
