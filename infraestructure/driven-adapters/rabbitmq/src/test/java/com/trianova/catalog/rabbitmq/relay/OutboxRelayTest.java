package com.trianova.catalog.rabbitmq.relay;

import com.trianova.catalog.rabbitmq.outbox.OutboxMessage;
import com.trianova.catalog.rabbitmq.outbox.OutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.reactive.AbstractReactiveTransactionManager;
import org.springframework.transaction.reactive.GenericReactiveTransaction;
import org.springframework.transaction.reactive.TransactionSynchronizationManager;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Reglas del relay, sin broker ni base: qué se marca como publicado, cuándo y qué se confirma. */
@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    @Mock
    OutboxRepository outbox;
    @Mock
    RabbitEventSender sender;

    RecordingTransactionManager transactions;
    OutboxRelay relay;

    @BeforeEach
    void setUp() {
        transactions = new RecordingTransactionManager();
        relay = new OutboxRelay(outbox, sender, transactions, 10);
    }

    private static OutboxMessage message(String id) {
        return new OutboxMessage(id, "catalog.plan.changed", "{}", Instant.now());
    }

    @Test
    void marksEachMessageAsPublishedOnlyAfterTheBrokerConfirmsIt() {
        OutboxMessage m1 = message("m1");
        OutboxMessage m2 = message("m2");
        when(outbox.tryAcquireRelayLock()).thenReturn(Mono.just(true));
        when(outbox.findPending(10)).thenReturn(Flux.just(m1, m2));
        when(sender.send(m1)).thenReturn(Mono.empty());
        when(sender.send(m2)).thenReturn(Mono.empty());
        when(outbox.markPublished(anyString())).thenReturn(Mono.empty());

        StepVerifier.create(relay.publishPending())
                .expectNext(2L)
                .verifyComplete();

        InOrder order = inOrder(sender, outbox);
        order.verify(outbox).tryAcquireRelayLock();
        order.verify(sender).send(m1);
        order.verify(outbox).markPublished("m1");
        order.verify(sender).send(m2);
        order.verify(outbox).markPublished("m2");
        assertEquals(List.of("COMMIT"), transactions.outcomes);
    }

    @Test
    void stopsAtTheFirstFailureSoLaterEventsDoNotOvertakeIt() {
        OutboxMessage m1 = message("m1");
        OutboxMessage m2 = message("m2");
        when(outbox.tryAcquireRelayLock()).thenReturn(Mono.just(true));
        when(outbox.findPending(10)).thenReturn(Flux.just(m1, m2));
        when(sender.send(m1)).thenReturn(Mono.error(new IllegalStateException("broker down")));

        StepVerifier.create(relay.publishPending())
                .verifyError(IllegalStateException.class);

        verify(outbox, never()).markPublished(anyString());
        verify(sender, never()).send(m2);
    }

    /** Sin esto, el ROLLBACK desmarcaría m1, que RabbitMQ ya recibió, y saldría otra vez. */
    @Test
    void whenALaterSendFailsTheEarlierOnesStayMarkedAndTheErrorStillSurfaces() {
        OutboxMessage m1 = message("m1");
        OutboxMessage m2 = message("m2");
        OutboxMessage m3 = message("m3");
        when(outbox.tryAcquireRelayLock()).thenReturn(Mono.just(true));
        when(outbox.findPending(10)).thenReturn(Flux.just(m1, m2, m3));
        when(sender.send(m1)).thenReturn(Mono.empty());
        when(sender.send(m2)).thenReturn(Mono.error(new IllegalStateException("broker down")));
        when(outbox.markPublished("m1")).thenReturn(Mono.empty());

        StepVerifier.create(relay.publishPending())
                .verifyErrorMessage("broker down");

        verify(outbox).markPublished("m1");
        verify(outbox, never()).markPublished("m2");
        verify(sender, never()).send(m3);
        assertEquals(List.of("COMMIT"), transactions.outcomes);
    }

    @Test
    void withoutTheLockAnotherInstanceIsSendingSoThisOneSendsNothing() {
        when(outbox.tryAcquireRelayLock()).thenReturn(Mono.just(false));

        StepVerifier.create(relay.publishPending())
                .expectNext(0L)
                .verifyComplete();

        verify(outbox, never()).findPending(anyInt());
        verify(sender, never()).send(any());
    }

    @Test
    void nothingPendingPublishesNothing() {
        when(outbox.tryAcquireRelayLock()).thenReturn(Mono.just(true));
        when(outbox.findPending(10)).thenReturn(Flux.empty());

        StepVerifier.create(relay.publishPending())
                .expectNext(0L)
                .verifyComplete();
    }

    /** Transacción falsa que solo registra si terminó en COMMIT o en ROLLBACK. */
    static class RecordingTransactionManager extends AbstractReactiveTransactionManager {

        final List<String> outcomes = new ArrayList<>();

        @Override
        protected Object doGetTransaction(TransactionSynchronizationManager synchronizationManager) {
            return new Object();
        }

        @Override
        protected Mono<Void> doBegin(TransactionSynchronizationManager synchronizationManager,
                                     Object transaction, TransactionDefinition definition) {
            return Mono.empty();
        }

        @Override
        protected Mono<Void> doCommit(TransactionSynchronizationManager synchronizationManager,
                                      GenericReactiveTransaction status) {
            return Mono.fromRunnable(() -> outcomes.add("COMMIT"));
        }

        @Override
        protected Mono<Void> doRollback(TransactionSynchronizationManager synchronizationManager,
                                        GenericReactiveTransaction status) {
            return Mono.fromRunnable(() -> outcomes.add("ROLLBACK"));
        }
    }
}
