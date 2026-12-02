package com.trianova.catalog.r2dbc.agent;

import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Repositorio reactivo de Spring Data para la tabla agents. Las consultas
 * derivadas (findBySlug, findByStatus) las genera Spring a partir del nombre.
 */
public interface AgentR2dbcRepository extends ReactiveCrudRepository<AgentData, String> {

    /** Bloqueo de fila hasta el fin de la transacción: un segundo llamador espera aquí hasta que el primero confirme. */
    @Query("SELECT * FROM agents WHERE id = :id FOR UPDATE")
    Mono<AgentData> findByIdForUpdate(String id);

    Mono<AgentData> findBySlug(String slug);

    Flux<AgentData> findByStatus(String status);
}
