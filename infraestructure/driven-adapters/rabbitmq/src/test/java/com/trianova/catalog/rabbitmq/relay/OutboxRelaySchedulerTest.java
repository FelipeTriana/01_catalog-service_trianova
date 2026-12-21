package com.trianova.catalog.rabbitmq.relay;

import com.trianova.catalog.rabbitmq.outbox.OutboxMetrics;
import com.trianova.catalog.rabbitmq.outbox.OutboxRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** El bucle del relay sobrevive a los errores y los cuenta (métrica outbox.relay.failures). */
class OutboxRelaySchedulerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OutboxMetrics metrics = new OutboxMetrics(mock(OutboxRepository.class), registry,
            java.time.Clock.systemUTC());
    private final OutboxRelay relay = mock(OutboxRelay.class);

    private static void awaitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
    }

    @Test
    void aFailingRoundIsCountedAndTheLoopKeepsRunning() throws InterruptedException {
        AtomicInteger rounds = new AtomicInteger();
        when(relay.publishPending()).thenAnswer(inv -> {
            rounds.incrementAndGet();
            return Mono.error(new IllegalStateException("broker down"));
        });
        OutboxRelayScheduler scheduler = new OutboxRelayScheduler(relay, metrics, Duration.ofMillis(30), true);

        scheduler.start();
        try {
            awaitUntil(() -> rounds.get() >= 3);

            assertTrue(rounds.get() >= 3, "the loop stopped after the first failure");
            assertTrue(registry.get("outbox.relay.failures").counter().count() >= 3);
            assertTrue(scheduler.isRunning());
        } finally {
            scheduler.stop();
        }
        assertFalse(scheduler.isRunning());
    }

    @Test
    void successfulRoundsDoNotCountAsFailures() throws InterruptedException {
        AtomicInteger rounds = new AtomicInteger();
        when(relay.publishPending()).thenAnswer(inv -> {
            rounds.incrementAndGet();
            return Mono.just(0L);
        });
        OutboxRelayScheduler scheduler = new OutboxRelayScheduler(relay, metrics, Duration.ofMillis(30), true);

        scheduler.start();
        try {
            awaitUntil(() -> rounds.get() >= 3);
        } finally {
            scheduler.stop();
        }

        assertEquals(0.0, registry.get("outbox.relay.failures").counter().count());
    }
}
