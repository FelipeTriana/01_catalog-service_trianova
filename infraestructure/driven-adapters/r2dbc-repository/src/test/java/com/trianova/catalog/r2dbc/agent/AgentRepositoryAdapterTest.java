package com.trianova.catalog.r2dbc.agent;

import com.trianova.catalog.domain.common.ex.BusinessException;
import io.r2dbc.spi.R2dbcNonTransientResourceException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Qué errores del bloqueo se traducen a "recurso ocupado" y cuáles no. */
class AgentRepositoryAdapterTest {

    private final AgentR2dbcRepository repository = mock(AgentR2dbcRepository.class);
    private final AgentRepositoryAdapter adapter =
            new AgentRepositoryAdapter(repository, mock(R2dbcEntityTemplate.class));

    private void lockingFailsWithSqlState(String sqlState) {
        when(repository.findByIdForUpdate("a1")).thenReturn(Mono.error(new DataAccessResourceFailureException(
                "executeMany", new R2dbcNonTransientResourceException("boom", sqlState))));
    }

    @Test
    void aLockTimeoutBecomesResourceBusy() {
        lockingFailsWithSqlState("55P03");

        StepVerifier.create(adapter.findByIdForUpdate("a1"))
                .expectErrorMatches(e -> e instanceof BusinessException be
                        && be.getType() == BusinessException.Type.RESOURCE_BUSY)
                .verify();
    }

    @Test
    void aConnectionFailureIsNotDisguisedAsResourceBusy() {
        lockingFailsWithSqlState("08006");

        StepVerifier.create(adapter.findByIdForUpdate("a1"))
                .expectError(DataAccessResourceFailureException.class)
                .verify();
    }
}
