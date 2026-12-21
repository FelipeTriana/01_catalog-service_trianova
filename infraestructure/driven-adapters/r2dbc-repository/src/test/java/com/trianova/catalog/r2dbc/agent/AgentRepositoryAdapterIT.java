package com.trianova.catalog.r2dbc.agent;

import com.trianova.catalog.domain.agent.Agent;
import com.trianova.catalog.domain.common.PublicationStatus;
import com.trianova.catalog.domain.common.ex.BusinessException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.r2dbc.DataR2dbcTest;
import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.test.StepVerifier;

import java.time.Instant;

/**
 * Prueba de integración del adaptador contra un PostgreSQL real (Testcontainers).
 * Se SALTA automáticamente si Docker no está disponible (disabledWithoutDocker).
 */
@Testcontainers(disabledWithoutDocker = true)
@DataR2dbcTest
class AgentRepositoryAdapterIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    AgentR2dbcRepository repository;
    @Autowired
    R2dbcEntityTemplate template;

    @DynamicPropertySource
    static void r2dbcProps(DynamicPropertyRegistry registry) {
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://"
                + POSTGRES.getHost() + ":" + POSTGRES.getFirstMappedPort()
                + "/" + POSTGRES.getDatabaseName());
        registry.add("spring.r2dbc.username", POSTGRES::getUsername);
        registry.add("spring.r2dbc.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    private AgentRepositoryAdapter adapter() {
        return new AgentRepositoryAdapter(repository, template);
    }

    private Agent draft(String id, String slug) {
        return Agent.builder()
                .id(id).slug(slug).name("Asistente")
                .status(PublicationStatus.DRAFT).createdAt(Instant.now())
                .build();
    }

    @Test
    void insertsThenFindsById() {
        AgentRepositoryAdapter adapter = adapter();

        StepVerifier.create(adapter.save(draft("a1", "slug-1")).then(adapter.findById("a1")))
                .expectNextMatches(a -> a.getId().equals("a1") && a.getStatus() == PublicationStatus.DRAFT)
                .verifyComplete();
    }

    @Test
    void savesUpdateOverExistingRow() {
        AgentRepositoryAdapter adapter = adapter();

        Agent saved = adapter.save(draft("a2", "slug-2")).block();
        StepVerifier.create(adapter.save(saved.publish()).then(adapter.findById("a2")))
                .expectNextMatches(a -> a.getStatus() == PublicationStatus.PUBLISHED && a.getVersion() == 1L)
                .verifyComplete();
    }

    @Test
    void savingAStaleCopyFailsWithConcurrentModificationAndKeepsTheNewerChange() {
        AgentRepositoryAdapter adapter = adapter();
        Agent original = adapter.save(draft("lock-a1", "lock-slug-1")).block();

        adapter.save(original.toBuilder().name("First").build()).block();

        StepVerifier.create(adapter.save(original.toBuilder().name("Stale").build()))
                .expectErrorMatches(e -> e instanceof BusinessException be
                        && be.getType() == BusinessException.Type.CONCURRENT_MODIFICATION)
                .verify();
        StepVerifier.create(adapter.findById("lock-a1"))
                .expectNextMatches(a -> a.getName().equals("First") && a.getVersion() == 1L)
                .verifyComplete();
    }

    @Test
    void savingACopyOfADeletedAgentFailsInsteadOfBringingItBack() {
        AgentRepositoryAdapter adapter = adapter();
        Agent saved = adapter.save(draft("ghost-a1", "ghost-slug-1")).block();
        adapter.deleteById("ghost-a1").block();

        StepVerifier.create(adapter.save(saved.toBuilder().name("Late edit").build()))
                .expectErrorMatches(e -> e instanceof BusinessException be
                        && be.getType() == BusinessException.Type.CONCURRENT_MODIFICATION)
                .verify();
        StepVerifier.create(adapter.findById("ghost-a1")).verifyComplete();
    }

    @Test
    void findBySlugReturnsIt() {
        AgentRepositoryAdapter adapter = adapter();

        StepVerifier.create(adapter.save(draft("a3", "slug-3")).then(adapter.findBySlug("slug-3")))
                .expectNextMatches(a -> a.getId().equals("a3"))
                .verifyComplete();
    }

    @Test
    void findByStatusReturnsPublished() {
        AgentRepositoryAdapter adapter = adapter();

        StepVerifier.create(adapter.save(draft("a4", "slug-4").publish())
                        .thenMany(adapter.findByStatus(PublicationStatus.PUBLISHED))
                        .filter(a -> a.getId().equals("a4"))
                        .next())
                .expectNextMatches(a -> a.getStatus() == PublicationStatus.PUBLISHED)
                .verifyComplete();
    }

    @Test
    void deleteByIdRemovesTheRowAndFreesTheSlug() {
        AgentRepositoryAdapter adapter = adapter();
        adapter.save(draft("a9", "slug-9")).block();

        StepVerifier.create(adapter.deleteById("a9").then(adapter.findById("a9"))).verifyComplete();
        StepVerifier.create(adapter.save(draft("a10", "slug-9")).map(Agent::getSlug))
                .expectNext("slug-9")
                .verifyComplete();
    }
}
