package com.trianova.catalog.rabbitmq.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;

/**
 * Retención del outbox (bitácora, entrada 36): borra los eventos ya publicados que
 * superan el plazo. Sin esto la tabla crece para siempre.
 *
 * Nunca toca un evento pendiente, por viejo que sea: sigue esperando su envío. Se borra
 * por lotes para no mantener bloqueadas muchas filas a la vez. Es seguro con varias
 * instancias: borrar lo mismo dos veces no tiene efecto, así que no necesita lock.
 */
@Component
public class OutboxCleaner implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxCleaner.class);

    private final OutboxRepository outbox;
    private final Duration retention;
    private final int batchSize;
    private final Duration interval;
    private volatile Disposable timer;

    @Autowired
    public OutboxCleaner(OutboxRepository outbox,
                         @Value("${app.events.outbox.retention:7d}") Duration retention,
                         @Value("${app.events.outbox.cleanup-batch-size:1000}") int batchSize,
                         @Value("${app.events.outbox.cleanup-interval:1h}") Duration interval) {
        this.outbox = outbox;
        this.retention = retention;
        // Un lote de 0 o negativo nunca terminaría el bucle de borrado.
        this.batchSize = Math.max(1, batchSize);
        this.interval = interval;
    }

    public OutboxCleaner(OutboxRepository outbox, Duration retention, int batchSize) {
        this(outbox, retention, batchSize, Duration.ofHours(1));
    }

    /** Borra todos los lotes vencidos y devuelve cuántas filas eliminó. */
    public Mono<Long> cleanOnce() {
        Instant cutoff = Instant.now().minus(retention);
        return Mono.defer(() -> outbox.deletePublishedBefore(cutoff, batchSize))
                .repeat(() -> true)
                .takeUntil(deleted -> deleted < batchSize)
                .reduce(0L, Long::sum);
    }

    @Override
    public void start() {
        timer = Flux.interval(Duration.ZERO, interval)
                .onBackpressureDrop()
                .concatMap(tick -> cleanOnce()
                        .doOnNext(deleted -> {
                            if (deleted > 0) {
                                LOG.info("Outbox cleanup removed {} published events older than {}", deleted, retention);
                            }
                        })
                        .onErrorResume(error -> {
                            LOG.warn("Outbox cleanup failed; it will be retried", error);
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
}
