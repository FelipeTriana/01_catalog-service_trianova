package com.trianova.catalog.web.plan;

import com.trianova.catalog.domain.plan.Plan;
import com.trianova.catalog.usecase.plan.PlanUseCase;
import com.trianova.catalog.web.common.ETags;
import com.trianova.catalog.web.plan.dto.AgentPlansResponse;
import com.trianova.catalog.web.plan.dto.CreatePlanRequest;
import com.trianova.catalog.web.plan.dto.PlanResponse;
import com.trianova.catalog.web.plan.dto.PriceRequest;
import com.trianova.catalog.web.plan.dto.UpdatePlanRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Endpoints de planes. Igual que AgentController: solo traduce HTTP <-> caso de uso.
 * Los DTOs se convierten a dominio dentro de Mono.fromCallable para que un error de
 * mapeo (p. ej. INVALID_PRICE) viaje por el flujo reactivo como cualquier otro error.
 *
 * Cada respuesta con un único plan lleva su versión en el header ETag; el PUT del
 * plan exige devolverla en If-Match (bloqueo optimista, bitácora entrada 26).
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class PlanController {

    private final PlanUseCase planUseCase;

    // ---- Públicos ----

    /** Acepta id o slug; la respuesta siempre lleva el agentId resuelto. */
    @GetMapping("/agents/{idOrSlug}/plans")
    public Mono<AgentPlansResponse> findPlansByAgent(@PathVariable String idOrSlug) {
        return planUseCase.findPublishedPlans(idOrSlug)
                .map(result -> new AgentPlansResponse(
                        result.agentId(),
                        result.plans().stream().map(PlanDtoMapper::toResponse).toList()));
    }

    // ---- Administración ----

    /** Cualquier estado. Es lo que el cliente recarga después de un 409. */
    @GetMapping("/admin/plans/{id}")
    public Mono<ResponseEntity<PlanResponse>> findPlan(@PathVariable String id) {
        return planUseCase.findPlan(id).map(PlanController::ok);
    }

    @PostMapping("/admin/agents/{agentId}/plans")
    public Mono<ResponseEntity<PlanResponse>> createPlan(@PathVariable String agentId,
                                                         @Valid @RequestBody CreatePlanRequest request) {
        return Mono.fromCallable(() -> PlanDtoMapper.toDomain(agentId, request))
                .flatMap(planUseCase::createPlan)
                .map(plan -> ETags.created(PlanDtoMapper.toResponse(plan), plan.getVersion()));
    }

    /** Sin If-Match: 428. Con una versión vieja: 409 CONCURRENT_MODIFICATION. */
    @PutMapping("/admin/plans/{id}")
    public Mono<ResponseEntity<PlanResponse>> updatePlan(@PathVariable String id,
                                                         @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                         @Valid @RequestBody UpdatePlanRequest request) {
        return Mono.fromCallable(() -> ETags.requiredVersion(ifMatch))
                .flatMap(version -> planUseCase.updatePlan(id, version, PlanDtoMapper.toDomain(request)))
                .map(PlanController::ok);
    }

    @PutMapping("/admin/plans/{id}/price")
    public Mono<ResponseEntity<PlanResponse>> changePrice(@PathVariable String id, @Valid @RequestBody PriceRequest request) {
        return Mono.fromCallable(() -> PlanDtoMapper.toPrice(request))
                .flatMap(price -> planUseCase.changePrice(id, price))
                .map(PlanController::ok);
    }

    @PostMapping("/admin/plans/{id}/publish")
    public Mono<ResponseEntity<PlanResponse>> publishPlan(@PathVariable String id) {
        return planUseCase.publishPlan(id).map(PlanController::ok);
    }

    @PostMapping("/admin/plans/{id}/archive")
    public Mono<ResponseEntity<PlanResponse>> archivePlan(@PathVariable String id) {
        return planUseCase.archivePlan(id).map(PlanController::ok);
    }

    @PostMapping("/admin/plans/{id}/restore")
    public Mono<ResponseEntity<PlanResponse>> restorePlan(@PathVariable String id) {
        return planUseCase.restorePlan(id).map(PlanController::ok);
    }

    /** Solo DRAFT; precios y features se borran con el plan. 204 sin cuerpo. */
    @DeleteMapping("/admin/plans/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> deletePlan(@PathVariable String id) {
        return planUseCase.deletePlan(id);
    }

    private static ResponseEntity<PlanResponse> ok(Plan plan) {
        return ETags.ok(PlanDtoMapper.toResponse(plan), plan.getVersion());
    }
}
