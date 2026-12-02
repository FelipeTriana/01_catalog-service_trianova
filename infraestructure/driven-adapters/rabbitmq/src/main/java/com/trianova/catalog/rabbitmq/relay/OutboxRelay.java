package com.trianova.catalog.rabbitmq.relay;

import com.trianova.catalog.rabbitmq.outbox.OutboxRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Vacía el outbox hacia RabbitMQ: toma un lote de eventos pendientes y, uno por
 * uno y en orden, los envía y los marca como publicados.
 *
 * Garantía: AL MENOS UNA VEZ. Si el proceso cae después de que el broker confirmó
 * pero antes de marcar la fila, el evento se reenvía en la siguiente vuelta. Por
 * eso cada mensaje lleva su eventId: el consumidor descarta el que ya procesó.
 *
 * Varias instancias (bitácora, entrada 28): cada vuelta corre en una transacción que
 * primero pide un advisory lock. Solo una instancia lo obtiene y envía; las demás
 * se saltean la vuelta sin esperar. Así ningún evento sale dos veces por culpa de
 * dos relays y se conserva el orden.
 */
@Component
public class OutboxRelay {

    private final OutboxRepository outbox;
    private final RabbitEventSender sender;
    private final TransactionalOperator transactions;
    private final int batchSize;

    public OutboxRelay(OutboxRepository outbox,
                       RabbitEventSender sender,
                       ReactiveTransactionManager transactionManager,
                       @Value("${app.events.relay.batch-size:100}") int batchSize) {
        this.outbox = outbox;
        this.sender = sender;
        this.transactions = TransactionalOperator.create(transactionManager);
        this.batchSize = batchSize;
    }

    /**
     * Publica un lote y devuelve cuántos eventos envió (0 si otra instancia tiene el
     * lock). Si un envío falla, los anteriores quedan marcados igual: el error se
     * guarda en failure para que la transacción haga COMMIT, y se relanza después.
     * Sin eso, el ROLLBACK desmarcaría eventos que RabbitMQ ya recibió y se reenviarían.
     */
    public Mono<Long> publishPending() {
        return Mono.defer(() -> {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            return outbox.tryAcquireRelayLock()
                    .flatMap(acquired -> Boolean.TRUE.equals(acquired) ? sendBatch(failure) : Mono.just(0L))
                    .as(transactions::transactional)
                    .flatMap(sent -> failure.get() == null ? Mono.just(sent) : Mono.error(failure.get()));
        });
    }

    /**
     * concatMap (no flatMap) mantiene el orden y se detiene en el primer fallo: así un
     * evento posterior nunca llega antes que uno anterior que todavía no salió.
     *
     * collectList lee el lote completo ANTES de enviar. Dentro de la transacción todas
     * las sentencias usan la misma conexión: si el SELECT siguiera abierto, el UPDATE de
     * markPublished esperaría a que termine y el SELECT esperaría a que concatMap pida
     * más filas, que solo pide cuando termina el UPDATE. Con 32 o más pendientes (lo que
     * concatMap pide por adelantado) el relay se colgaba con el lock tomado.
     */
    private Mono<Long> sendBatch(AtomicReference<Throwable> failure) {
        return outbox.findPending(batchSize)
                .collectList()
                .flatMapMany(Flux::fromIterable)
                .concatMap(message -> sender.send(message)
                        .then(Mono.defer(() -> outbox.markPublished(message.id())))
                        .thenReturn(message))
                .onErrorResume(error -> {
                    failure.set(error);
                    return Mono.empty();
                })
                .count();
    }
}
