package com.trianova.catalog.r2dbc.transaction;

import com.trianova.catalog.domain.common.gateway.TransactionalGateway;
import org.springframework.stereotype.Component;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

/**
 * Implementa TransactionalGateway con una transacción R2DBC.
 *
 * TransactionalOperator abre la transacción al suscribirse y la guarda en el
 * contexto de Reactor (no en un ThreadLocal, porque en WebFlux una petición cambia
 * de hilo). Todo repositorio o DatabaseClient que corra dentro de ese flujo toma la
 * misma conexión, incluido el insert del outbox. Si el flujo termina con error,
 * hace rollback.
 */
@Component
public class R2dbcTransactionalAdapter implements TransactionalGateway {

    private final TransactionalOperator operator;

    public R2dbcTransactionalAdapter(ReactiveTransactionManager transactionManager) {
        this.operator = TransactionalOperator.create(transactionManager);
    }

    @Override
    public <T> Mono<T> inTransaction(Mono<T> work) {
        return work.as(operator::transactional);
    }
}
