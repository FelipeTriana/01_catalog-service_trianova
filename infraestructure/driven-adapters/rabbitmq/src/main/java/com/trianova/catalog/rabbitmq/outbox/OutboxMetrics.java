package com.trianova.catalog.rabbitmq.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Métricas del outbox (bitácora, entrada 35). La más importante es la edad del evento
 * pendiente más viejo: si el relay se detiene, sube sin parar aunque no haya errores.
 *
 * Prometheus lee los gauges de forma síncrona, y consultar la base en ese momento
 * bloquearía un hilo reactivo. Por eso el relay refresca en memoria, en cada vuelta, la
 * cantidad y el instante de creación del más viejo. La edad se calcula al leerla: si el
 * relay se cuelga y deja de refrescar, sigue subiendo en lugar de quedar congelada.
 */
@Component
public class OutboxMetrics {

    private final OutboxRepository outbox;
    private final Clock clock;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicReference<Instant> oldest = new AtomicReference<>();
    private final Counter relayFailures;

    @Autowired
    public OutboxMetrics(OutboxRepository outbox, MeterRegistry registry) {
        this(outbox, registry, Clock.systemUTC());
    }

    public OutboxMetrics(OutboxRepository outbox, MeterRegistry registry, Clock clock) {
        this.outbox = outbox;
        this.clock = clock;
        Gauge.builder("outbox.pending", pending, AtomicLong::get)
                .description("Events stored in the outbox and not yet sent to the broker")
                .register(registry);
        Gauge.builder("outbox.oldest.pending.age", this, OutboxMetrics::oldestAgeSeconds)
                .description("How long the oldest unsent event has been waiting")
                .baseUnit("seconds")
                .register(registry);
        this.relayFailures = Counter.builder("outbox.relay.failures")
                .description("Relay rounds that ended with an error")
                .register(registry);
    }

    public Mono<Void> refresh() {
        return outbox.pendingStats()
                .doOnNext(stats -> {
                    pending.set(stats.count());
                    oldest.set(stats.oldest());
                })
                .then();
    }

    public void relayFailed() {
        relayFailures.increment();
    }

    private double oldestAgeSeconds() {
        Instant since = oldest.get();
        return since == null ? 0 : Math.max(0, Duration.between(since, clock.instant()).toSeconds());
    }
}
