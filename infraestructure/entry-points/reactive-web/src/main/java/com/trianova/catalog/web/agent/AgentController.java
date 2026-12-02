package com.trianova.catalog.web.agent;

import com.trianova.catalog.domain.agent.Agent;
import com.trianova.catalog.usecase.agent.AgentUseCase;
import com.trianova.catalog.web.agent.dto.AgentResponse;
import com.trianova.catalog.web.agent.dto.CreateAgentRequest;
import com.trianova.catalog.web.agent.dto.UpdateAgentRequest;
import com.trianova.catalog.web.common.ETags;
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
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Endpoints de agentes. El controller solo traduce HTTP <-> caso de uso: las
 * reglas de negocio viven en el dominio y en AgentUseCase, nunca aquí.
 * La autorización por rol (/admin/**) la aplica el adaptador de seguridad.
 *
 * Cada respuesta con un único agente lleva su versión en el header ETag; el PUT del
 * agente exige devolverla en If-Match (bloqueo optimista, bitácora entrada 26).
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class AgentController {

    private final AgentUseCase agentUseCase;

    // ---- Públicos ----

    @GetMapping("/agents")
    public Flux<AgentResponse> findPublishedAgents() {
        return agentUseCase.findPublishedAgents().map(AgentDtoMapper::toResponse);
    }

    @GetMapping("/agents/{idOrSlug}")
    public Mono<ResponseEntity<AgentResponse>> findAgent(@PathVariable String idOrSlug) {
        return agentUseCase.findPublishedAgent(idOrSlug).map(AgentController::ok);
    }

    // ---- Administración ----

    @GetMapping("/admin/agents")
    public Flux<AgentResponse> findAllAgents() {
        return agentUseCase.findAllAgents().map(AgentDtoMapper::toResponse);
    }

    /** Cualquier estado. Es lo que el cliente recarga después de un 409. */
    @GetMapping("/admin/agents/{id}")
    public Mono<ResponseEntity<AgentResponse>> findAgentForAdmin(@PathVariable String id) {
        return agentUseCase.findAgent(id).map(AgentController::ok);
    }

    @PostMapping("/admin/agents")
    public Mono<ResponseEntity<AgentResponse>> createAgent(@Valid @RequestBody CreateAgentRequest request) {
        return agentUseCase.createAgent(AgentDtoMapper.toDomain(request))
                .map(agent -> ETags.created(AgentDtoMapper.toResponse(agent), agent.getVersion()));
    }

    /** Sin If-Match: 428. Con una versión vieja: 409 CONCURRENT_MODIFICATION. */
    @PutMapping("/admin/agents/{id}")
    public Mono<ResponseEntity<AgentResponse>> updateAgent(@PathVariable String id,
                                                           @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                           @Valid @RequestBody UpdateAgentRequest request) {
        return Mono.fromCallable(() -> ETags.requiredVersion(ifMatch))
                .flatMap(version -> agentUseCase.updateAgent(id, version, AgentDtoMapper.toDomain(request)))
                .map(AgentController::ok);
    }

    @PostMapping("/admin/agents/{id}/publish")
    public Mono<ResponseEntity<AgentResponse>> publishAgent(@PathVariable String id) {
        return agentUseCase.publishAgent(id).map(AgentController::ok);
    }

    @PostMapping("/admin/agents/{id}/archive")
    public Mono<ResponseEntity<AgentResponse>> archiveAgent(@PathVariable String id) {
        return agentUseCase.archiveAgent(id).map(AgentController::ok);
    }

    @PostMapping("/admin/agents/{id}/restore")
    public Mono<ResponseEntity<AgentResponse>> restoreAgent(@PathVariable String id) {
        return agentUseCase.restoreAgent(id).map(AgentController::ok);
    }

    /** Solo DRAFT; borra también sus planes. 204 sin cuerpo. */
    @DeleteMapping("/admin/agents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> deleteAgent(@PathVariable String id) {
        return agentUseCase.deleteAgent(id);
    }

    private static ResponseEntity<AgentResponse> ok(Agent agent) {
        return ETags.ok(AgentDtoMapper.toResponse(agent), agent.getVersion());
    }
}
