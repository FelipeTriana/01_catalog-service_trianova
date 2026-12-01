package com.trianova.catalog.usecase.plan;

import com.trianova.catalog.domain.agent.Agent;
import com.trianova.catalog.domain.agent.gateway.AgentGateway;
import com.trianova.catalog.domain.common.PublicationStatus;
import com.trianova.catalog.domain.common.event.EventPublisher;
import com.trianova.catalog.domain.common.ex.BusinessException;
import com.trianova.catalog.domain.common.gateway.TransactionalGateway;
import com.trianova.catalog.domain.plan.Plan;
import com.trianova.catalog.domain.plan.Price;
import com.trianova.catalog.domain.plan.event.PlanChanged;
import com.trianova.catalog.domain.plan.event.PlanChanged.ChangeType;
import com.trianova.catalog.domain.plan.event.PriceUpdated;
import com.trianova.catalog.domain.plan.gateway.PlanGateway;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.UUID;

/**
 * Casos de uso de planes. Cada operación que cambia un plan lo persiste y luego
 * emite su evento (catalog.plan.changed o catalog.price.updated) por el EventPublisher.
 *
 * Consistencia: guardar el plan y escribir su evento en el outbox son dos escrituras.
 * Por eso cada operación de escritura corre completa dentro de inTransaction: si
 * falla el evento, también se revierte el cambio del plan.
 */
@RequiredArgsConstructor
public class PlanUseCase {

    private final PlanGateway planGateway;
    private final AgentGateway agentGateway;
    private final EventPublisher eventPublisher;
    private final TransactionalGateway transactions;

    /**
     * Catálogo público: acepta id o slug y solo responde si el agente está publicado
     * (si no, AGENT_NOT_FOUND, igual que el detalle del agente).
     */
    public Mono<PublishedPlans> findPublishedPlans(String agentIdOrSlug) {
        return agentGateway.findByIdOrSlug(agentIdOrSlug)
                .filter(Agent::isPublished)
                .switchIfEmpty(Mono.error(BusinessException.Type.AGENT_NOT_FOUND.defer()))
                .flatMap(agent -> planGateway.findPublishedByAgentId(agent.getId())
                        .collectList()
                        .map(plans -> new PublishedPlans(agent.getId(), plans)));
    }

    public Mono<Plan> createPlan(Plan plan) {
        return transactions.inTransaction(agentGateway.findById(plan.getAgentId())
                .switchIfEmpty(Mono.error(BusinessException.Type.AGENT_NOT_FOUND.defer()))
                .flatMap(agent -> saveAndEmit(plan.toBuilder()
                        .id(UUID.randomUUID().toString())
                        .status(PublicationStatus.DRAFT)
                        .createdAt(Instant.now())
                        .build(), ChangeType.CREATED)));
    }

    /** Detalle para administración: cualquier estado, con su versión vigente. */
    public Mono<Plan> findPlan(String id) {
        return findExisting(id);
    }

    /**
     * Reemplaza nombre, descripción y features. expectedVersion es la versión que el
     * cliente leyó: si alguien guardó después, responde CONCURRENT_MODIFICATION en vez
     * de pisar ese cambio (actualización perdida).
     */
    public Mono<Plan> updatePlan(String id, long expectedVersion, Plan data) {
        return transactions.inTransaction(findExisting(id)
                .map(existing -> existing.requireVersion(expectedVersion))
                .flatMap(existing -> saveAndEmit(existing.toBuilder()
                        .name(data.getName())
                        .description(data.getDescription())
                        // Semántica PUT: la lista enviada reemplaza a la anterior. Los precios no se tocan (van por /price).
                        .clearFeatures()
                        .features(data.getFeatures())
                        .updatedAt(Instant.now())
                        .build(), ChangeType.UPDATED)));
    }

    /** Cambia el precio del ciclo indicado y emite catalog.price.updated con el monto anterior y el nuevo. */
    public Mono<Plan> changePrice(String planId, Price newPrice) {
        return transactions.inTransaction(findExisting(planId)
                .flatMap(before -> planGateway.save(before.changePrice(newPrice))
                        .flatMap(saved -> eventPublisher.publish(PriceUpdated.of(before, newPrice))
                                .thenReturn(saved))));
    }

    public Mono<Plan> publishPlan(String id) {
        return transactions.inTransaction(findExisting(id)
                .map(Plan::publish)
                .flatMap(plan -> saveAndEmit(plan, ChangeType.PUBLISHED)));
    }

    /**
     * PUBLISHED -> ARCHIVED. Si el agente está publicado, el plan no puede ser su
     * último plan publicado: el agente quedaría en el catálogo sin nada que vender.
     * Primero se valida la transición del plan y después la invariante.
     *
     * Bloquea el agente (bitácora, entrada 27) y vuelve a leer el plan después del
     * bloqueo: mientras esperaba, otra transacción pudo cambiarlo o borrarlo (por
     * ejemplo deleteAgent). Guardar la copia leída antes de esperar lo resucitaría.
     */
    public Mono<Plan> archivePlan(String id) {
        return transactions.inTransaction(findExisting(id)
                .map(Plan::archive)
                .flatMap(seen -> agentGateway.findByIdForUpdate(seen.getAgentId())
                        .map(Agent::isPublished)
                        .defaultIfEmpty(false))
                .flatMap(agentPublished -> findExisting(id)
                        .flatMap(plan -> {
                            Plan archived = plan.archive();
                            return keepsAPublishedPlanWithout(plan, agentPublished)
                                    .flatMap(keeps -> Boolean.TRUE.equals(keeps)
                                            ? saveAndEmit(archived, ChangeType.ARCHIVED)
                                            : Mono.<Plan>error(BusinessException.Type.AGENT_HAS_NO_PUBLISHED_PLAN.defer()));
                        })));
    }

    /** ARCHIVED -> PUBLISHED. Suma un plan publicado, así que no puede romper la invariante. */
    public Mono<Plan> restorePlan(String id) {
        return transactions.inTransaction(findExisting(id)
                .map(Plan::restore)
                .flatMap(plan -> saveAndEmit(plan, ChangeType.RESTORED)));
    }

    /**
     * Solo un DRAFT se elimina. Un plan en DRAFT no cuenta para la invariante del
     * agente, así que borrarlo nunca la rompe. Precios y features caen en cascada.
     */
    public Mono<Void> deletePlan(String id) {
        return transactions.inTransaction(findExisting(id)
                .filter(Plan::isDeletable)
                .switchIfEmpty(Mono.error(BusinessException.Type.CANNOT_DELETE_NON_DRAFT.defer()))
                .flatMap(plan -> planGateway.deleteById(id)
                        .then(Mono.defer(() -> eventPublisher.publish(PlanChanged.of(plan, ChangeType.DELETED))))));
    }

    /** Persiste el plan y, solo si se guardó, emite catalog.plan.changed. Lo invoca siempre un método transaccional. */
    private Mono<Plan> saveAndEmit(Plan plan, ChangeType changeType) {
        return planGateway.save(plan)
                .flatMap(saved -> eventPublisher.publish(PlanChanged.of(saved, changeType))
                        .thenReturn(saved));
    }

    /**
     * true si archivar el plan deja la invariante intacta: el agente no está
     * publicado (o no existe), o tiene otro plan publicado además de este.
     *
     * Se llama con el agente ya bloqueado (bitácora, entrada 27): sin el bloqueo, dos
     * archivados simultáneos de planes distintos ven cada uno al otro todavía publicado
     * y los dos pasan. Con él, el segundo espera y cuenta los planes después de que el
     * primero confirmó.
     */
    private Mono<Boolean> keepsAPublishedPlanWithout(Plan plan, boolean agentPublished) {
        if (!agentPublished) {
            return Mono.just(true);
        }
        return planGateway.findPublishedByAgentId(plan.getAgentId())
                .any(other -> !other.getId().equals(plan.getId()));
    }

    private Mono<Plan> findExisting(String id) {
        return planGateway.findById(id)
                .switchIfEmpty(Mono.error(BusinessException.Type.PLAN_NOT_FOUND.defer()));
    }
}
