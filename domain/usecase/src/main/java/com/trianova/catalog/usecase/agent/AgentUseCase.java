package com.trianova.catalog.usecase.agent;

import com.trianova.catalog.domain.agent.Agent;
import com.trianova.catalog.domain.agent.gateway.AgentGateway;
import com.trianova.catalog.domain.common.PublicationStatus;
import com.trianova.catalog.domain.common.event.EventPublisher;
import com.trianova.catalog.domain.common.ex.BusinessException;
import com.trianova.catalog.domain.common.gateway.TransactionalGateway;
import com.trianova.catalog.domain.plan.Plan;
import com.trianova.catalog.domain.plan.event.PlanChanged;
import com.trianova.catalog.domain.plan.gateway.PlanGateway;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Casos de uso de agentes. Orquesta el dominio y los puertos; no conoce HTTP ni
 * persistencia. Las reglas que cruzan agregados (publicar requiere un plan
 * publicado) viven aquí porque necesitan consultar el PlanGateway.
 */
@RequiredArgsConstructor
public class AgentUseCase {

    private final AgentGateway agentGateway;
    private final PlanGateway planGateway;
    private final EventPublisher eventPublisher;
    private final TransactionalGateway transactions;

    public Flux<Agent> findPublishedAgents() {
        return agentGateway.findByStatus(PublicationStatus.PUBLISHED);
    }

    public Flux<Agent> findAllAgents() {
        return agentGateway.findAll();
    }

    /**
     * Solo agentes publicados, para el catálogo público. Un borrador o archivado
     * responde AGENT_NOT_FOUND para no revelar que existe.
     */
    public Mono<Agent> findPublishedAgent(String idOrSlug) {
        return agentGateway.findByIdOrSlug(idOrSlug)
                .filter(Agent::isPublished)
                .switchIfEmpty(Mono.error(BusinessException.Type.AGENT_NOT_FOUND.defer()));
    }

    public Mono<Agent> createAgent(Agent agent) {
        return agentGateway.findBySlug(agent.getSlug())
                .flatMap(existing -> Mono.<Agent>error(BusinessException.Type.SLUG_ALREADY_EXISTS.defer()))
                .switchIfEmpty(Mono.defer(() -> agentGateway.save(agent.toBuilder()
                        .id(UUID.randomUUID().toString())
                        .status(PublicationStatus.DRAFT)
                        .createdAt(Instant.now())
                        .build())));
    }

    /** Detalle para administración: cualquier estado, con su versión vigente. */
    public Mono<Agent> findAgent(String id) {
        return findExisting(id);
    }

    /** Mismo contrato que PlanUseCase.updatePlan: expectedVersion evita la actualización perdida. */
    public Mono<Agent> updateAgent(String id, long expectedVersion, Agent data) {
        return findExisting(id)
                .map(existing -> existing.requireVersion(expectedVersion))
                .flatMap(existing -> agentGateway.save(existing.toBuilder()
                        .name(data.getName())
                        .description(data.getDescription())
                        .category(data.getCategory())
                        .updatedAt(Instant.now())
                        .build()));
    }

    /** DRAFT -> PUBLISHED. Exige al menos un plan publicado. */
    public Mono<Agent> publishAgent(String id) {
        return transitionRequiringPublishedPlan(id, Agent::publish);
    }

    /** ARCHIVED -> PUBLISHED. Misma invariante que publicar. */
    public Mono<Agent> restoreAgent(String id) {
        return transitionRequiringPublishedPlan(id, Agent::restore);
    }

    /** PUBLISHED -> ARCHIVED. Sus planes no cambian: quedan ocultos y vuelven con restore. */
    public Mono<Agent> archiveAgent(String id) {
        return findExisting(id)
                .map(Agent::archive)
                .flatMap(agentGateway::save);
    }

    /**
     * Solo un DRAFT se elimina, junto con todos sus planes: el agente nunca fue
     * público, así que ningún cliente pudo suscribirse a ellos. Borrar los planes,
     * borrar el agente y emitir un DELETED por cada plan (los consumidores recibieron
     * su CREATED) corre en una sola transacción: si algo falla, no se borra nada.
     *
     * Bloquea el agente antes de borrar sus planes para respetar el mismo orden que
     * archivePlan (agente, después planes). Con órdenes cruzados, los dos podrían
     * esperarse mutuamente (deadlock).
     */
    public Mono<Void> deleteAgent(String id) {
        return transactions.inTransaction(agentGateway.findByIdForUpdate(id)
                .switchIfEmpty(Mono.error(BusinessException.Type.AGENT_NOT_FOUND.defer()))
                .filter(Agent::isDeletable)
                .switchIfEmpty(Mono.error(BusinessException.Type.CANNOT_DELETE_NON_DRAFT.defer()))
                .flatMap(agent -> planGateway.findByAgentId(id).collectList())
                .flatMap(plans -> planGateway.deleteByAgentId(id)
                        .then(Mono.defer(() -> agentGateway.deleteById(id)))
                        .then(Mono.defer(() -> emitDeleted(plans)))));
    }

    private Mono<Void> emitDeleted(List<Plan> plans) {
        return Flux.fromIterable(plans)
                .concatMap(plan -> eventPublisher.publish(PlanChanged.of(plan, PlanChanged.ChangeType.DELETED)))
                .then();
    }

    /**
     * Valida primero el estado (la transición lanza INVALID_STATE_TRANSITION) y
     * después la invariante "un agente publicado tiene al menos un plan publicado".
     *
     * Corre en una transacción y bloquea el agente antes de contar sus planes, igual
     * que archivePlan (bitácora, entrada 27): así no se puede publicar el agente
     * mientras otro administrador archiva su último plan publicado.
     */
    private Mono<Agent> transitionRequiringPublishedPlan(String id, UnaryOperator<Agent> transition) {
        return transactions.inTransaction(agentGateway.findByIdForUpdate(id)
                .switchIfEmpty(Mono.error(BusinessException.Type.AGENT_NOT_FOUND.defer()))
                .map(transition)
                .flatMap(next -> planGateway.findPublishedByAgentId(id)
                        .hasElements()
                        .flatMap(hasPublishedPlan -> Boolean.TRUE.equals(hasPublishedPlan)
                                ? agentGateway.save(next)
                                : Mono.<Agent>error(BusinessException.Type.AGENT_HAS_NO_PUBLISHED_PLAN.defer()))));
    }

    private Mono<Agent> findExisting(String id) {
        return agentGateway.findById(id)
                .switchIfEmpty(Mono.error(BusinessException.Type.AGENT_NOT_FOUND.defer()));
    }
}
