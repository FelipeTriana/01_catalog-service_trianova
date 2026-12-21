package com.trianova.catalog.rabbitmq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.trianova.catalog.domain.common.Money;
import com.trianova.catalog.domain.plan.BillingCycle;
import com.trianova.catalog.domain.plan.event.PlanChanged;
import com.trianova.catalog.domain.plan.event.PriceUpdated;
import com.trianova.catalog.rabbitmq.outbox.OutboxCleaner;
import com.trianova.catalog.rabbitmq.outbox.OutboxEventPublisher;
import com.trianova.catalog.rabbitmq.outbox.OutboxMetrics;
import com.trianova.catalog.rabbitmq.outbox.OutboxRepository;
import com.trianova.catalog.rabbitmq.relay.OutboxRelay;
import com.trianova.catalog.rabbitmq.relay.RabbitEventSender;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.r2dbc.spi.ConnectionFactories;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Recorrido completo del outbox contra PostgreSQL y RabbitMQ reales:
 * publicar (fila pendiente) -> relay -> mensaje en el exchange -> fila marcada.
 * Una cola de prueba enlazada a "catalog.#" hace de consumidor. Se SALTA sin Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
class OutboxIT {

    private static final String EXCHANGE = "trianova.events";
    private static final String QUEUE = "test.catalog.events";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-alpine");

    static R2dbcEntityTemplate template;
    static CachingConnectionFactory rabbitConnections;
    static RabbitTemplate rabbitTemplate;
    static RabbitAdmin admin;
    static R2dbcTransactionManager transactionManager;

    final ObjectMapper mapper = new ObjectMapper();
    OutboxRepository outbox;
    OutboxEventPublisher publisher;
    OutboxRelay relay;

    @BeforeAll
    static void setUpInfrastructure() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        template = new R2dbcEntityTemplate(ConnectionFactories.get("r2dbc:postgresql://"
                + POSTGRES.getUsername() + ":" + POSTGRES.getPassword() + "@"
                + POSTGRES.getHost() + ":" + POSTGRES.getFirstMappedPort() + "/" + POSTGRES.getDatabaseName()));
        transactionManager = new R2dbcTransactionManager(template.getDatabaseClient().getConnectionFactory());

        rabbitConnections = new CachingConnectionFactory(RABBIT.getHost(), RABBIT.getAmqpPort());
        rabbitConnections.setUsername(RABBIT.getAdminUsername());
        rabbitConnections.setPassword(RABBIT.getAdminPassword());
        rabbitConnections.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        rabbitTemplate = new RabbitTemplate(rabbitConnections);
        admin = new RabbitAdmin(rabbitConnections);
        TopicExchange exchange = new TopicExchange(EXCHANGE, true, false);
        Queue queue = new Queue(QUEUE, false);
        admin.declareExchange(exchange);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with("catalog.#"));
    }

    @AfterAll
    static void tearDown() {
        rabbitConnections.destroy();
    }

    @BeforeEach
    void cleanState() {
        template.getDatabaseClient().sql("DELETE FROM outbox").then().block();
        admin.purgeQueue(QUEUE, false);
        outbox = new OutboxRepository(template);
        publisher = new OutboxEventPublisher(outbox, mapper);
        relay = new OutboxRelay(outbox, new RabbitEventSender(rabbitTemplate, EXCHANGE), transactionManager, 100);
    }

    private static PlanChanged planChanged(String eventId, Instant at, PlanChanged.ChangeType type) {
        return new PlanChanged(eventId, at, "a1", "p1", type, "Pro");
    }

    @Test
    void publishOnlyStoresThePendingEventWithoutTouchingTheBroker() {
        StepVerifier.create(publisher.publish(planChanged("e-store", Instant.now(), PlanChanged.ChangeType.CREATED)))
                .verifyComplete();

        StepVerifier.create(outbox.findPending(10))
                .expectNextMatches(m -> m.id().equals("e-store") && m.eventType().equals("catalog.plan.changed"))
                .verifyComplete();
        assertEquals(null, rabbitTemplate.receive(QUEUE, 500));
    }

    @Test
    void relayDeliversTheContractJsonAndMarksTheRowAsPublished() throws Exception {
        PriceUpdated event = new PriceUpdated("e-price", Instant.parse("2026-10-30T15:00:00Z"), "a1", "p1",
                BillingCycle.MONTHLY, Money.of(new BigDecimal("49900"), "COP"), Money.of(new BigDecimal("59900"), "COP"));
        publisher.publish(event).block();

        StepVerifier.create(relay.publishPending()).expectNext(1L).verifyComplete();

        Message received = rabbitTemplate.receive(QUEUE, 5000);
        assertNotNull(received, "the event never reached the queue");
        assertEquals("e-price", received.getMessageProperties().getMessageId());
        assertEquals("catalog.price.updated", received.getMessageProperties().getReceivedRoutingKey());
        assertEquals(mapper.readTree("""
                {
                  "eventId": "e-price",
                  "version": 1,
                  "occurredAt": "2026-10-30T15:00:00Z",
                  "agentId": "a1",
                  "planId": "p1",
                  "billingCycle": "MONTHLY",
                  "oldAmount": { "amount": "49900.00", "currency": "COP" },
                  "newAmount": { "amount": "59900.00", "currency": "COP" }
                }
                """), mapper.readTree(new String(received.getBody(), StandardCharsets.UTF_8)));

        StepVerifier.create(outbox.findPending(10)).verifyComplete();
        StepVerifier.create(relay.publishPending()).expectNext(0L).verifyComplete();
    }

    @Test
    void eventsArriveInTheOrderTheyOccurred() {
        Instant t0 = Instant.parse("2026-10-30T15:00:00Z");
        // Se guardan desordenados a propósito: manda occurredAt, no el orden de inserción.
        publisher.publish(planChanged("e-3", t0.plusSeconds(2), PlanChanged.ChangeType.ARCHIVED)).block();
        publisher.publish(planChanged("e-1", t0, PlanChanged.ChangeType.CREATED)).block();
        publisher.publish(planChanged("e-2", t0.plusSeconds(1), PlanChanged.ChangeType.PUBLISHED)).block();

        StepVerifier.create(relay.publishPending()).expectNext(3L).verifyComplete();

        List<String> received = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Message message = rabbitTemplate.receive(QUEUE, 5000);
            assertNotNull(message);
            received.add(message.getMessageProperties().getMessageId());
        }
        assertEquals(List.of("e-1", "e-2", "e-3"), received);
    }

    /**
     * Dos instancias del servicio, cada una con su relay sobre la misma tabla (bitácora,
     * entrada 28). Un trigger demora 1,5 s el "marcar como publicado", así el segundo
     * relay siempre consulta mientras el primero todavía no terminó con la fila.
     */
    @Test
    void twoRelaysRunningAtOnceSendEachEventOnlyOnce() {
        publisher.publish(planChanged("e-once", Instant.now(), PlanChanged.ChangeType.CREATED)).block();
        OutboxRelay otherInstance = new OutboxRelay(outbox, new RabbitEventSender(rabbitTemplate, EXCHANGE), transactionManager, 100);
        var db = template.getDatabaseClient();
        try {
            db.sql("CREATE FUNCTION slow_publish() RETURNS trigger AS $$ BEGIN "
                    + "PERFORM pg_sleep(1.5); RETURN NEW; END $$ LANGUAGE plpgsql").then().block();
            db.sql("CREATE TRIGGER slow_publish BEFORE UPDATE ON outbox FOR EACH ROW EXECUTE FUNCTION slow_publish()")
                    .then().block();

            CompletableFuture<Long> first = relay.publishPending().toFuture();
            sleep(300);
            CompletableFuture<Long> second = otherInstance.publishPending().toFuture();
            first.join();
            second.join();
        } finally {
            db.sql("DROP TRIGGER IF EXISTS slow_publish ON outbox").then().block();
            db.sql("DROP FUNCTION IF EXISTS slow_publish()").then().block();
        }

        assertNotNull(rabbitTemplate.receive(QUEUE, 5000), "the event never reached the queue");
        assertNull(rabbitTemplate.receive(QUEUE, 1000), "the same event was sent twice");
        StepVerifier.create(outbox.findPending(10)).verifyComplete();
    }

    /**
     * Más pendientes que lo que concatMap pide por adelantado (32). El lock, la lectura y
     * las marcas comparten la conexión de la transacción: si el SELECT siguiera abierto
     * mientras se envía, el primer UPDATE nunca saldría y el relay se colgaría con el lock.
     */
    @Test
    void aBatchLargerThanTheReactorPrefetchIsSentCompletely() {
        Instant t0 = Instant.parse("2026-10-30T15:00:00Z");
        for (int i = 0; i < 40; i++) {
            publisher.publish(planChanged("e-bulk-" + i, t0.plusSeconds(i), PlanChanged.ChangeType.UPDATED)).block();
        }

        StepVerifier.create(relay.publishPending())
                .expectNext(40L)
                .expectComplete()
                .verify(Duration.ofSeconds(30));

        StepVerifier.create(outbox.findPending(100)).verifyComplete();
    }

    /**
     * Métricas del outbox (bitácora, entrada 35): cuántos eventos esperan y cuánto lleva
     * esperando el más viejo. La edad es la que delata un relay detenido.
     */
    @Test
    void metricsReportHowManyEventsWaitAndTheAgeOfTheOldest() {
        Instant now = Instant.now();
        publisher.publish(planChanged("e-old", now.minusSeconds(120), PlanChanged.ChangeType.CREATED)).block();
        publisher.publish(planChanged("e-new", now.minusSeconds(5), PlanChanged.ChangeType.UPDATED)).block();
        MeterRegistry registry = new SimpleMeterRegistry();
        OutboxMetrics metrics = new OutboxMetrics(outbox, registry, Clock.systemUTC());

        metrics.refresh().block();

        assertEquals(2.0, registry.get("outbox.pending").gauge().value());
        double age = registry.get("outbox.oldest.pending.age").gauge().value();
        assertTrue(age >= 120 && age < 180, "oldest pending age was " + age);

        relay.publishPending().block();
        metrics.refresh().block();

        assertEquals(0.0, registry.get("outbox.pending").gauge().value());
        assertEquals(0.0, registry.get("outbox.oldest.pending.age").gauge().value());
    }

    /**
     * Un relay colgado no vuelve a refrescar las métricas. La edad del más viejo tiene que
     * seguir subiendo igual: es justamente la señal de que el relay se detuvo.
     */
    @Test
    void theOldestAgeKeepsRisingWhenNobodyRefreshes() {
        Instant now = Instant.now();
        publisher.publish(planChanged("e-stuck", now.minusSeconds(10), PlanChanged.ChangeType.CREATED)).block();
        MutableClock clock = new MutableClock(now);
        MeterRegistry registry = new SimpleMeterRegistry();
        OutboxMetrics metrics = new OutboxMetrics(outbox, registry, clock);

        metrics.refresh().block();
        double before = registry.get("outbox.oldest.pending.age").gauge().value();
        clock.advance(Duration.ofMinutes(10));

        assertEquals(before + 600, registry.get("outbox.oldest.pending.age").gauge().value(), 1.0);
    }

    /**
     * Un relay colgado o apagado no refresca nada. Las métricas tienen su propio
     * temporizador: con la cola vacía al arrancar, un evento que nadie envía tiene que
     * aparecer igual en outbox_pending.
     */
    @Test
    void metricsRefreshOnTheirOwnEvenIfTheRelayNeverRuns() {
        MeterRegistry registry = new SimpleMeterRegistry();
        OutboxMetrics metrics = new OutboxMetrics(outbox, registry, Clock.systemUTC(), Duration.ofMillis(200));
        metrics.start();
        try {
            publisher.publish(planChanged("e-unsent", Instant.now(), PlanChanged.ChangeType.CREATED)).block();
            long deadline = System.currentTimeMillis() + 5_000;
            while (registry.get("outbox.pending").gauge().value() < 1 && System.currentTimeMillis() < deadline) {
                sleep(100);
            }

            assertEquals(1.0, registry.get("outbox.pending").gauge().value());
        } finally {
            metrics.stop();
        }
    }

    /**
     * Retención (bitácora, entrada 36): solo se borran los eventos YA publicados y con más
     * antigüedad que el plazo. Un pendiente, por viejo que sea, es un evento que aún hay
     * que enviar y no se toca nunca.
     */
    @Test
    void cleanerDeletesOnlyOldPublishedEvents() {
        Instant now = Instant.now();
        publisher.publish(planChanged("e-old-published", now.minus(Duration.ofDays(30)), PlanChanged.ChangeType.CREATED)).block();
        publisher.publish(planChanged("e-recent-published", now.minus(Duration.ofDays(1)), PlanChanged.ChangeType.UPDATED)).block();
        publisher.publish(planChanged("e-old-pending", now.minus(Duration.ofDays(30)), PlanChanged.ChangeType.ARCHIVED)).block();
        markPublishedAt("e-old-published", now.minus(Duration.ofDays(30)));
        markPublishedAt("e-recent-published", now.minus(Duration.ofDays(1)));

        StepVerifier.create(new OutboxCleaner(outbox, Duration.ofDays(7), 1000).cleanOnce())
                .expectNext(1L)
                .verifyComplete();

        assertEquals(List.of("e-old-pending"), pendingIds());
        assertEquals(List.of("e-old-pending", "e-recent-published"), allIds());
    }

    @Test
    void cleanerWorksThroughSeveralBatches() {
        Instant old = Instant.now().minus(Duration.ofDays(30));
        for (int i = 0; i < 5; i++) {
            publisher.publish(planChanged("e-batch-" + i, old.plusSeconds(i), PlanChanged.ChangeType.UPDATED)).block();
            markPublishedAt("e-batch-" + i, old);
        }

        StepVerifier.create(new OutboxCleaner(outbox, Duration.ofDays(7), 2).cleanOnce())
                .expectNext(5L)
                .verifyComplete();

        assertEquals(List.of(), allIds());
    }

    @Test
    void cleanerWithAZeroBatchSizeStillTerminates() {
        Instant old = Instant.now().minus(Duration.ofDays(30));
        publisher.publish(planChanged("e-zero", old, PlanChanged.ChangeType.UPDATED)).block();
        markPublishedAt("e-zero", old);

        StepVerifier.create(new OutboxCleaner(outbox, Duration.ofDays(7), 0).cleanOnce())
                .expectNext(1L)
                .expectComplete()
                .verify(Duration.ofSeconds(10));
    }

    private void markPublishedAt(String id, Instant at) {
        template.getDatabaseClient().sql("UPDATE outbox SET published_at = :at WHERE id = :id")
                .bind("at", at).bind("id", id).then().block();
    }

    private List<String> pendingIds() {
        return template.getDatabaseClient().sql("SELECT id FROM outbox WHERE published_at IS NULL ORDER BY id")
                .map(row -> row.get("id", String.class)).all().collectList().block();
    }

    private List<String> allIds() {
        return template.getDatabaseClient().sql("SELECT id FROM outbox ORDER BY id")
                .map(row -> row.get("id", String.class)).all().collectList().block();
    }

    /** Reloj de prueba que solo avanza cuando se le pide. */
    private static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public Instant instant() {
            return instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
