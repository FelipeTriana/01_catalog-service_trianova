package com.trianova.catalog.rabbitmq.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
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
 * bloquearía un hilo reactivo. Por eso un temporizador propio refresca en memoria la
 * cantidad y el instante de creación del más viejo, y la edad se calcula al leerla.
 *
 * El temporizador es independiente del relay a propósito: un relay colgado, apagado o
 * que nunca terminó su primera vuelta no puede congelar las métricas que deben delatarlo.
 */
@Component
public class OutboxMetrics implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxMetrics.class);

    private final OutboxRepository outbox;
    private final Clock clock;
    private final Duration refreshInterval;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicReference<Instant> oldest = new AtomicReference<>();
    private final Counter relayFailures;
    private volatile Disposable timer;

    @Autowired
    public OutboxMetrics(OutboxRepository outbox, MeterRegistry registry,
                         @Value("${app.events.metrics.refresh-interval:15s}") Duration refreshInterval) {
        this(outbox, registry, Clock.systemUTC(), refreshInterval);
    }

    public OutboxMetrics(OutboxRepository outbox, MeterRegistry registry, Clock clock) {
        this(outbox, registry, clock, Duration.ofSeconds(15));
    }

    public OutboxMetrics(OutboxRepository outbox, MeterRegistry registry, Clock clock, Duration refreshInterval) {
        this.outbox = outbox;
        this.clock = clock;
        this.refreshInterval = refreshInterval;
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

    /**
     * Refresca enseguida y después cada refreshInterval. Una consulta que tarda más que el
     * intervalo se corta (timeout) y una que falla se registra; la siguiente vuelta reintenta.
     */
    @Override
    public void start() {
        timer = Flux.interval(Duration.ZERO, refreshInterval)
                .onBackpressureDrop()
                .concatMap(tick -> refresh()
                        .timeout(refreshInterval)
                        .onErrorResume(error -> {
                            LOG.warn("Could not refresh outbox metrics; they may be stale", error);
                            return Mono.empty();
                        }))
                .subscribe();
    }

    @Override
    public void stop() {
        Disposable current = timer;
        if (current != null) {
            current.dispose();
        }
        timer = null;
    }

    @Override
    public boolean isRunning() {
        return timer != null && !timer.isDisposed();
    }

    public void relayFailed() {
        relayFailures.increment();
    }

    private double oldestAgeSeconds() {
        Instant since = oldest.get();
        return since == null ? 0 : Math.max(0, Duration.between(since, clock.instant()).toSeconds());
    }
}
