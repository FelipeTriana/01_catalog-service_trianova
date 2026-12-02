package com.trianova.catalog.domain.common.gateway;

import reactor.core.publisher.Mono;

/**
 * Puerto de SALIDA para ejecutar varias escrituras como una sola unidad: o se
 * confirman todas o no se confirma ninguna.
 *
 * El dominio solo declara QUÉ necesita (atomicidad); el adaptador de persistencia
 * decide CÓMO (en este proyecto, una transacción R2DBC). Así el caso de uso no
 * depende de Spring.
 */
public interface TransactionalGateway {

    /**
     * Ejecuta el flujo dentro de una transacción. Si termina bien, se confirma; si
     * emite un error, se revierte todo lo que escribió y el error se propaga.
     */
    <T> Mono<T> inTransaction(Mono<T> work);
}
