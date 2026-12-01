package com.trianova.catalog.usecase;

import com.trianova.catalog.domain.common.gateway.TransactionalGateway;
import reactor.core.publisher.Mono;

/**
 * Doble de prueba del puerto TransactionalGateway: ejecuta el flujo tal cual. Las
 * pruebas unitarias verifican la lógica de los casos de uso; la atomicidad real se
 * prueba contra PostgreSQL en TransactionalConsistencyIT.
 */
public class PassThroughTransactions implements TransactionalGateway {

    @Override
    public <T> Mono<T> inTransaction(Mono<T> work) {
        return work;
    }
}
