# Bitácora de Aprendizaje — Catalog Service

> Registro técnico de los conceptos que vamos trabajando mientras construimos el
> microservicio. Cada entrada nace de una pregunta real y queda anclada al código
> del proyecto. Es material de estudio, no documentación de usuario.

Índice:

1. [Arquitectura hexagonal (puertos y adaptadores)](#1-arquitectura-hexagonal-puertos-y-adaptadores)
2. [Agregado (DDD)](#2-agregado-ddd)
3. [Inmutabilidad del dominio](#3-inmutabilidad-del-dominio)
4. [`@Singular` (Lombok)](#4-singular-lombok)
5. [Eventos de dominio: `PriceUpdated`](#5-eventos-de-dominio-priceupdated)
6. [Referencias a métodos (`agentGateway::save`)](#6-referencias-a-métodos-agentgatewaysave)
7. [Pruebas: dónde viven y cómo se ejecutan](#7-pruebas-dónde-viven-y-cómo-se-ejecutan)
8. [Testcontainers: ciclo de vida del contenedor](#8-testcontainers-ciclo-de-vida-del-contenedor)
9. [Flyway: migraciones de base de datos](#9-flyway-migraciones-de-base-de-datos)
10. [Persistir un agregado en varias tablas (desarmar/re-ensamblar)](#10-persistir-un-agregado-en-varias-tablas-desarmarre-ensamblar)
11. [Sin FK entre agregados (frontera DDD)](#11-sin-fk-entre-agregados-frontera-ddd)
12. [`Mono.zip`: combinar flujos reactivos](#12-monozip-combinar-flujos-reactivos)
13. [Encoding UTF-8 en el build (trampa de Windows)](#13-encoding-utf-8-en-el-build-trampa-de-windows)
14. [`@SpringBootConfiguration` y la búsqueda por paquetes](#14-springbootconfiguration-y-la-búsqueda-por-paquetes)
15. [Relaciones one-to-many: JPA vs. R2DBC vs. agregados](#15-relaciones-one-to-many-jpa-vs-r2dbc-vs-agregados)
16. [La foreign key no es lo que permite consultar](#16-la-foreign-key-no-es-lo-que-permite-consultar)
17. [Mappers: dentro del adaptador, no en un módulo `helpers` global](#17-mappers-dentro-del-adaptador-no-en-un-módulo-helpers-global)
18. [Atomicidad: por qué `save()` del Plan necesita una transacción](#18-atomicidad-por-qué-save-del-plan-necesita-una-transacción)
19. [Upsert "check-then-act" y condiciones de carrera](#19-upsert-check-then-act-y-condiciones-de-carrera)
20. [La capa web: el DTO como tercera representación](#20-la-capa-web-el-dto-como-tercera-representación)
21. [Errores RFC 7807 (`ProblemDetail`) y switch exhaustivo](#21-errores-rfc-7807-problemdetail-y-switch-exhaustivo)
22. [Flag `-parameters` y slice test de WebFlux](#22-flag--parameters-y-slice-test-de-webflux)
23. [Ciclo de vida como tabla de transiciones e invariante explícita](#23-ciclo-de-vida-como-tabla-de-transiciones-e-invariante-explícita)
24. [Transactional Outbox: publicar eventos sin perderlos](#24-transactional-outbox-publicar-eventos-sin-perderlos)
25. [Atomicidad con `TransactionalOperator`: el cambio y su evento, todo o nada](#25-atomicidad-con-transactionaloperator-el-cambio-y-su-evento-todo-o-nada)
26. [Actualización perdida: bloqueo optimista con `@Version`, ETag e `If-Match`](#26-actualización-perdida-bloqueo-optimista-con-version-etag-e-if-match)
27. [Invariante entre filas: *write skew* y `SELECT ... FOR UPDATE`](#27-invariante-entre-filas-write-skew-y-select--for-update)
28. [Varias instancias y un solo relay: advisory lock de PostgreSQL](#28-varias-instancias-y-un-solo-relay-advisory-lock-de-postgresql)
29. [Credenciales obligatorias: quitar el valor por defecto no basta](#29-credenciales-obligatorias-quitar-el-valor-por-defecto-no-basta)
30. [Readiness y liveness: "estoy viva" no es "estoy lista"](#30-readiness-y-liveness-estoy-viva-no-es-estoy-lista)
31. [Tope de espera de locks: `lockWaitTimeout` y `RESOURCE_BUSY`](#31-tope-de-espera-de-locks-lockwaittimeout-y-resource_busy)
32. [Dockerfile y CI con GitHub Actions](#32-dockerfile-y-ci-con-github-actions)
33. [Keycloak en local: realm, roles y tokens](#33-keycloak-en-local-realm-roles-y-tokens)
34. [El servicio como *resource server*: validar y autorizar](#34-el-servicio-como-resource-server-validar-y-autorizar)
35. [Métricas con Micrometer, Prometheus y Grafana](#35-métricas-con-micrometer-prometheus-y-grafana)
36. [Cierre del servicio: la versión decide INSERT o UPDATE, retención del outbox y arquitectura como test](#36-cierre-del-servicio-la-versión-decide-insert-o-update-retención-del-outbox-y-arquitectura-como-test)
37. [Procesos en segundo plano del outbox: `SmartLifecycle`, el cleaner y cuánto cuesta el polling](#37-procesos-en-segundo-plano-del-outbox-smartlifecycle-el-cleaner-y-cuánto-cuesta-el-polling)

---

## 1. Arquitectura hexagonal (puertos y adaptadores)

**Idea central:** las dependencias apuntan hacia adentro. El dominio no conoce la
infraestructura; la infraestructura conoce al dominio.

- **Dominio** (`domain/model`, `domain/usecase`): reglas de negocio puras. Java sin
  Spring, sin base de datos, sin frameworks.
- **Puertos**: interfaces que el dominio define (ej. `AgentGateway`, `PlanGateway`,
  `EventPublisher`). El dominio dice *qué* necesita, no *cómo*.
- **Adaptadores**: implementaciones concretas de esos puertos en la capa de
  infraestructura (ej. `AgentRepositoryAdapter` sobre R2DBC).

**Consecuencia práctica:** cada capa se prueba con lo mínimo que necesita. El
dominio se testea sin Docker; solo el adaptador de persistencia necesita una base
real. Por eso la mayoría de los tests son rapidísimos.

---

## 2. Agregado (DDD)

**Pregunta que lo originó:** *"¿A qué te referís con agregado?"*

Un **agregado** es un grupo de objetos del dominio que se tratan como **una sola
unidad** para los cambios. Tiene una **raíz** (*aggregate root*) que es la única
puerta de entrada: nadie toca las piezas internas sin pasar por la raíz.

En el proyecto:

- `Plan` es la **raíz del agregado**.
- `Price` y `Feature` son piezas **internas**. No tienen vida propia: un precio
  existe *porque pertenece a un plan*.

**Regla de oro:** la raíz protege las invariantes del grupo. No se hace
`price.setAmount(...)` por fuera; se le pide al `Plan` con `plan.changePrice(...)`,
y el `Plan` valida (no dos precios para el mismo ciclo, estado válido, etc.).

> Analogía: un `Pedido` (raíz) y sus `ItemsDelPedido` (piezas internas). No se agrega
> un ítem por abajo; se le pide al pedido, que valida. El pedido entra y sale completo.

**Impacto en persistencia:** al guardar un agregado, se guarda el todo. `Agent` fue
el caso fácil (una sola tabla). `Plan` es el difícil: raíz + precios + features en
tres tablas (`plans`, `prices`, `plan_features`) que hay que desarmar al guardar y
re-ensamblar al leer.

---

## 3. Inmutabilidad del dominio

**Pregunta que lo originó:** *"¿Qué sentido tiene retornar un objeto nuevo si igual
se puede crear otro con el método de actualizar?"*

El `Plan` es inmutable: todos sus campos son `final` y las transiciones
(`publish`, `changePrice`, `archive`) **no modifican** el objeto, devuelven **uno
nuevo** vía `toBuilder()`.

**El punto NO es impedir el cambio** — el plan sí cambia de precio. El punto es
**prohibir la puerta de atrás** y obligar a que todo cambio pase por la raíz
(el guardián de las reglas).

```java
// MUTABLE (puerta de atrás): cualquiera deja el objeto en estado inválido
plan.setPrecio(-5000);        // nadie lo frena
plan.getPrices().clear();     // borró precios de un plan publicado

// INMUTABLE (puerta de adelante): el cambio pasa SÍ o SÍ por la validación
Plan nuevo = plan.changePrice(nuevoPrecio);
Plan pub   = plan.publish();  // falla si no hay precio o no está en DRAFT
```

**Beneficios concretos:**

- **Thread-safety gratis.** En un entorno reactivo/concurrente (WebFlux), un objeto
  inmutable no necesita locks: nadie lo cambia por debajo.
- **Sin efectos colaterales ocultos.** `changePrice` no ensucia el original; devuelve
  otro. Código predecible, fácil de testear y debuggear.
- **El historial no se pisa.** Se conservan el objeto viejo y el nuevo para comparar
  (así `PriceUpdated` obtiene el monto anterior).

> Conclusión: la inmutabilidad no impide crear una versión nueva (eso es lo deseado);
> impide modificar la existente salteándose las reglas.

---

## 4. `@Singular` (Lombok)

**Pregunta que lo originó:** *"¿Qué significa `@Singular` en `Plan`?"*

Anotación de Lombok que trabaja sobre el `@Builder`. Hace dos cosas:

**(a) Permite agregar elementos de a uno** con un método en singular:

```java
Plan p = Plan.builder()
        .name("Pro")
        .price(precioMensual)   // método singular generado por Lombok
        .price(precioAnual)
        .feature(featureSoporte)
        .build();
```

**(b) Hace la colección inmutable.** La lista guardada dentro del `Plan` es una copia
blindada: `plan.getPrices().add(...)` lanza excepción. Coherente con la inmutabilidad
del agregado.

También genera `clearPrices()`, usado en `changePrice` para reconstruir la lista:

```java
return toBuilder().clearPrices().prices(updated).build();
```

---

## 5. Eventos de dominio: `PriceUpdated`

**Pregunta que lo originó:** *"¿Por qué existe el evento `PriceUpdated`?"*

**Problema:** cuando cambia un precio, a varios servicios les puede importar
(Suscripciones, Analytics, Notificaciones... y otros que aún no existen). Si Catalog
tuviera que **llamar** a cada uno, quedaría acoplado a todos.

**Solución (arquitectura orientada a eventos):** Catalog no llama a nadie. **Anuncia
un hecho** (`PriceUpdated`) a RabbitMQ y se olvida. Quien le interese, que escuche.

Detalles importantes:

- El nombre está en **pasado** (`PriceUpdated`, no `UpdatePrice`): es un hecho
  consumado, no una orden.
- Lleva toda la info para actuar sin volver a preguntar: `eventId`, `occurredAt`,
  `agentId`, `planId`, `billingCycle`, `oldAmount` y `newAmount`.
- Routing key: `catalog.price.updated`, exchange `trianova.events`.

**Orden en el caso de uso (`PlanUseCase.changePrice`):** primero persistir, después
anunciar. No se anuncia "el precio cambió" si todavía no se guardó. El evento se arma
con el plan **anterior** (`before`) para conocer el monto viejo.

```java
return transactions.inTransaction(findExisting(planId)
        .flatMap(before -> planGateway.save(before.changePrice(newPrice))   // 1° PERSISTE
                .flatMap(saved -> eventPublisher.publish(                    // 2° ANUNCIA
                        PriceUpdated.of(before, newPrice)).thenReturn(saved))));
```

**Premio:** mañana nace un servicio nuevo interesado en precios; se suscribe a
`catalog.price.updated` y listo. Líneas tocadas en Catalog: **cero**.

Cómo se entrega el evento sin perderlo: entradas 24 (Transactional Outbox) y 25
(atomicidad entre el cambio y su evento).

---

## 6. Referencias a métodos (`agentGateway::save`)

**Pregunta que lo originó:** *"¿Ahí no deberías referirte al plan?"*

`agentGateway::save` es una **referencia a método**: azúcar sintáctico para una lambda.
Son equivalentes (`AgentUseCase.archiveAgent`):

```java
.map(Agent::archive)
.flatMap(agentGateway::save)                 // referencia a método
.flatMap(agent -> agentGateway.save(agent))  // lambda: exactamente lo mismo
```

El `agent` llega del operador anterior de la cadena reactiva (el `map` que emitió el
`Agent` archivado). `objeto::metodo` significa *"tomar el valor que llega y llamar a
`objeto.metodo(valor)`"*. El argumento es implícito pero está.

Se prefiere la referencia cuando solo se pasa el valor tal cual. Si hay que
transformarlo antes, se usa la lambda.

---

## 7. Pruebas: dónde viven y cómo se ejecutan

**Ubicación:** cada módulo lleva sus tests en `src/test` (al lado de `src/main`).

Convención de nombres:

- `*Test.java` → prueba unitaria (rápida, sin dependencias externas).
- `*IT.java` → prueba de **integración** (necesita infraestructura real, ej. Docker).

**Ejecución (desde `catalog-service`):**

```bash
./gradlew test                                              # todo el proyecto
./gradlew :driven-adapters-r2dbc-repository:test            # un módulo
./gradlew :driven-adapters-r2dbc-repository:test --tests "*AgentRepositoryAdapterIT"
```

- Gradle cachea: si no cambió nada, muestra `UP-TO-DATE`. Para forzar: `--rerun-tasks`.

**Ver resultados — reporte HTML** (siempre se genera):

```
<módulo>/build/reports/tests/test/index.html
```

Muestra % de éxito, duración, cada test y, si falla, el stack trace completo.

**Reportes de todo el proyecto:** `./gradlew check` corre todas las pruebas y, desde
`app-service` (el módulo que depende de todos), genera dos reportes agregados:

```
applications/app-service/build/reports/tests/unit-test/aggregated-results/index.html   # pruebas
applications/app-service/build/reports/jacoco/testCodeCoverageReport/html/index.html  # cobertura
```

---

## 8. Testcontainers: ciclo de vida del contenedor

**Pregunta que lo originó:** *"¿Para qué prender Docker si no creaste un contenedor?"*

Docker tiene dos partes: el **daemon** (motor) y los **contenedores** (cajas
concretas). Los tests de integración necesitan el **motor** prendido, no un
contenedor tuyo.

La librería **Testcontainers** levanta su **propio** PostgreSQL efímero para el test
y lo destruye al terminar. No usa `postgres_db_container` ni ningún contenedor
preexistente. Por eso el test es reproducible en cualquier máquina o pipeline:
siempre se trae una base limpia desde cero.

Ciclo de vida (declarativo, en `AgentRepositoryAdapterIT.java`):

```java
@Testcontainers(disabledWithoutDocker = true)   // activa la gestión; si no hay Docker, SALTA el test
@DataR2dbcTest
class AgentRepositoryAdapterIT {

    @Container                                   // marca el contenedor gestionado
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
```

- `static` → el contenedor se crea **una vez antes de toda la clase** y se destruye
  una vez al final. (No-`static` sería por cada `@Test`.)
- Nunca se llama a `.start()` ni `.stop()` a mano: las anotaciones lo gobiernan.

Conexión dinámica (el contenedor usa un puerto al azar):

```java
@DynamicPropertySource
static void r2dbcProps(DynamicPropertyRegistry registry) {
    registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://"
            + POSTGRES.getHost() + ":" + POSTGRES.getFirstMappedPort()
            + "/" + POSTGRES.getDatabaseName());
    // ...
}
```

**Orden de arranque del test:**

```
1. @Container (static)    → Docker levanta postgres:16-alpine
2. @DynamicPropertySource → Spring apunta a ese contenedor
3. @BeforeAll migrate()   → Flyway crea las tablas
4. @Test (cada uno)       → corren las pruebas
5. (fin de la clase)      → Testcontainers destruye el contenedor
```

**Dos formas de manejar el ciclo de vida en el proyecto:**

- **`@Container static` (un contenedor por clase):** los IT de los adaptadores
  (`AgentRepositoryAdapterIT`, `PlanRepositoryAdapterIT`, `OutboxIT`).
- **Patrón singleton (un contenedor por ejecución):** las pruebas del servicio
  completo heredan de `AbstractServiceIT`, que inicia los contenedores una sola vez
  con `Startables.deepStart(...)` y sin `@Container`. Así todas las clases comparten
  contenedores y el mismo contexto de Spring (que Spring cachea entre clases). Con
  `@Container`, cada clase detendría el contenedor al terminar y el contexto cacheado
  quedaría apuntando a un puerto muerto. Testcontainers (Ryuk) elimina los
  contenedores al terminar la JVM.

---

## 9. Flyway: migraciones de base de datos

**Pregunta que lo originó:** *"¿Qué es Flyway?"*

Herramienta de **migraciones**: mantiene el esquema de la base versionado y
sincronizado con el código, como Git pero para la estructura de la base.

- Los cambios se escriben en archivos SQL numerados: `V1__create_agents.sql`,
  `V2__...`, etc.
- Flyway lleva una tabla de control (`flyway_schema_history`) donde anota qué
  versiones ya aplicó. Aplica solo las que faltan, en orden, una sola vez cada una.

Invocación en el test (`AgentRepositoryAdapterIT.migrate()`):

```java
@BeforeAll
static void migrate() {
    Flyway.configure()
            .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
            .locations("classpath:db/migration")   // carpeta de los V#__*.sql
            .load()
            .migrate();                             // ejecuta las migraciones pendientes
}
```

- `.locations("classpath:db/migration")` apunta a
  `src/main/resources/db/migration/`, donde vive `V1__create_agents.sql`.
- Corre **después** de levantar el contenedor y **antes** de los `@Test`, para que
  las tablas existan cuando se prueba el adaptador.

**En la aplicación** nadie llama a Flyway a mano: Spring Boot lo ejecuta al arrancar el
`app-service`, sobre JDBC (`spring.flyway.url`), porque Flyway no funciona con R2DBC.
Aplica V1, V2 y V4 (módulo r2dbc-repository) y V3 y V5 (módulo rabbitmq), que comparten la
carpeta `classpath:db/migration`. El tráfico normal sigue por R2DBC.

---

## 10. Persistir un agregado en varias tablas (desarmar/re-ensamblar)

**Contexto:** `Agent` era una sola tabla, así que su adaptador reutilizó
`AdapterOperations` (entidad ↔ tabla, 1 a 1). `Plan` **no**: es un agregado que
se reparte en TRES tablas (`plans` raíz, `prices`, `plan_features`). Por eso
`PlanRepositoryAdapter` **no extiende** `AdapterOperations` — el caso es
multi-tabla y necesita orquestación propia.

**Al guardar (`save`):** se DESARMA el agregado y se persiste pieza por pieza:

1. *Upsert* de la raíz: sin versión se inserta; con versión se actualiza (entrada 36).
2. Los hijos (precios, features) se guardan con estrategia **"borrar e insertar"**:
   `deleteByPlanId(...)` y luego insertar el conjunto vigente.

```java
public Mono<Plan> save(Plan plan) {
    Mono<Plan> write = upsertRoot(dataFrom(plan))              // 1. raíz
            .flatMap(root -> replacePrices(plan)               // 2. borrar e insertar precios
                    .then(replaceFeatures(plan))               // 3. borrar e insertar features
                    .thenReturn(plan.toBuilder().version(root.getVersion()).build()));
    return LockTimeouts.asResourceBusy(write)
            .onErrorMap(OptimisticLockingFailureException.class,
                    e -> BusinessException.Type.CONCURRENT_MODIFICATION.build());
}
```

Devuelve el plan con la versión nueva que asignó la base (entrada 26) y traduce los
errores de bloqueo a errores de dominio (entradas 26 y 31).

**¿Por qué "borrar e insertar" y no actualizar fila por fila?** Porque `Price` y
`Feature` son **value objects sin identidad propia** en el dominio. No nos importa
*qué* fila es *cuál*; nos importa que el conjunto guardado sea exactamente el del
agregado. Su `id` en la tabla es una **llave subrogada**, generada al persistir y
nunca expuesta al dominio.

**Al leer (`findById`):** se RE-ENSAMBLA el agregado trayendo las tres partes y
reconstruyendo el `Plan` con sus listas (vía `@Singular`):

```java
private Mono<Plan> reassemble(PlanData data) {
    Mono<List<Price>>   prices   = priceRepository.findByPlanId(data.getId())...collectList();
    Mono<List<Feature>> features = featureRepository.findByPlanId(data.getId())...collectList();
    return Mono.zip(prices, features)
            .map(parts -> domainFrom(data, parts.getT1(), parts.getT2()));
}
```

**Lección clave:** el adaptador **protege al dominio de la forma de la base**. El
`Plan` del dominio no sabe que son tres tablas; recibe y entrega un agregado
completo. Toda la fealdad del SQL multi-tabla queda encerrada acá.

**Consistencia:** el `save` toca varias tablas, así que no puede quedar a mitad de
camino. No abre su propia transacción: se une a la del caso de uso que lo invoca
(entradas 18 y 25).

---

## 11. Sin FK entre agregados (frontera DDD)

**Decisión de diseño:** la tabla `plans` tiene `agent_id`, pero **no** hay una
llave foránea (`FOREIGN KEY`) de `plans.agent_id` hacia `agents.id`.

**¿Por qué?** `Agent` y `Plan` son **agregados distintos**. En DDD, un agregado se
referencia a otro **por identidad** (guardo su id), no por integridad referencial.

- Las FK **sí** se usan DENTRO de un agregado: `prices.plan_id` → `plans.id` con
  `ON DELETE CASCADE`, porque un precio no vive sin su plan.
- Las FK **no** se usan ENTRE agregados: acoplarían dos cosas que deben poder
  evolucionar (y hasta vivir en bases distintas) por separado.

> Regla práctica: FK hacia adentro del agregado, referencia por id hacia afuera.

---

## 12. `Mono.zip`: combinar flujos reactivos

`Mono.zip(a, b)` espera a que **ambos** `Mono` emitan y combina sus resultados en
una `Tuple`. Se usó en el re-ensamblado del `Plan` para traer precios y features
**en paralelo** y unirlos:

```java
return Mono.zip(prices, features)              // espera a los dos
        .map(parts -> domainFrom(data, parts.getT1(), parts.getT2()));
```

- `parts.getT1()` → resultado del primer `Mono` (lista de precios).
- `parts.getT2()` → resultado del segundo (lista de features).

Si cualquiera falla, el `zip` falla. Si uno estuviera vacío (no es el caso acá,
`collectList` siempre emite una lista aunque sea vacía), el `zip` no emitiría.

---

## 13. Encoding UTF-8 en el build (trampa de Windows)

**Síntoma:** al compilar aparecieron warnings `unmappable character (0x8D) for
encoding windows-1252` y los acentos se veían rotos (`RA�?Z`).

**Causa:** los archivos `.java` están en UTF-8, pero `javac`, si no se le dice nada,
usa el encoding **por defecto del sistema operativo**. En Windows es `windows-1252`,
que no entiende caracteres no-ASCII (acentos, ñ).

**Fix (en `main.gradle`, para todos los módulos):**

```groovy
tasks.withType(JavaCompile).configureEach {
    options.encoding = 'UTF-8'
}

test {
    systemProperty 'file.encoding', 'UTF-8'
}
```

**Lección:** nunca depender del encoding por defecto del sistema operativo. Con UTF-8
fijado en el build, el proyecto compila igual en Windows, en Linux y en el pipeline.

---

## 14. `@SpringBootConfiguration` y la búsqueda por paquetes

**Contexto:** `@DataR2dbcTest` es un *slice test* — no levanta toda la app, solo la
capa de datos. Para armar ese contexto necesita una `@SpringBootConfiguration` en el
classpath de test. En este módulo esa clase es `TestR2dbcApplication` (no hay `main`
propio; el `main` real es del `app-service`).

**La trampa:** Spring busca esa `@SpringBootConfiguration` **subiendo** por el árbol
de paquetes desde el test, nunca de costado. La clase estaba en
`com.trianova.catalog.r2dbc.agent`; el nuevo test de `Plan` vive en
`com.trianova.catalog.r2dbc.plan` — un paquete **hermano**, no ancestro. No la
habría encontrado.

**Fix:** mover `TestR2dbcApplication` al paquete padre común
`com.trianova.catalog.r2dbc`. Desde ahí es ancestro de `.agent` y de `.plan`, así
que todos los slice tests de los sub-paquetes la encuentran.

**Lección:** la clase ancla de los slice tests va en el **paquete raíz** del módulo
de test, para que la vean todos los sub-paquetes.

---

## 15. Relaciones one-to-many: JPA vs. R2DBC vs. agregados

Son tres capas distintas que en JPA venían mezcladas:

| Capa | Qué es | En este proyecto |
|---|---|---|
| Modelo de base de datos | FK + relaciones 1→N | Igual que siempre: `prices.plan_id → plans.id` |
| Mapeo objeto-tabla | Quién arma el "join" | JPA lo hacía solo (`@OneToMany`); **R2DBC no tiene esas anotaciones**: una entidad = una tabla plana, y el adaptador une a mano |
| Agregados (DDD) | Regla de diseño | Unir **dentro** de la frontera (Plan + Price + Feature); **referenciar por id** fuera (Plan → Agent) |

`priceRepository.findByPlanId(...)` es el `@OneToMany` de JPA, pero escrito de forma
explícita. Ninguna consulta queda oculta.

---

## 16. La foreign key no es lo que permite consultar

**Duda:** si no hay FK entre `plans` y `agents`, ¿cómo puede `findByAgentId` buscar?

Una FK es una **restricción de integridad** (garantiza que el valor exista en la otra
tabla y define qué pasa al borrar). **No** habilita las búsquedas. Se puede filtrar
por cualquier columna, tenga FK o no:

```sql
SELECT * FROM plans WHERE agent_id = 'agent-3';
```

Spring Data deriva ese `WHERE` del **nombre del método**: `findByAgentId` →
`WHERE agent_id = ?`. Además, ese método devuelve **planes**, nunca el `Agent`. Si
un caso de uso necesita el agente, lo pide aparte a `AgentGateway` por su id.
Así se cruza la frontera entre agregados: a propósito y de forma explícita.

---

## 17. Mappers: dentro del adaptador, no en un módulo `helpers` global

Un mapper conoce **dos** tipos: el del dominio (`Price`) y el del adaptador
(`PriceData`, específico de R2DBC). Si se mueve a un módulo `helpers` compartido,
ese módulo pasa a depender de cada tecnología (R2DBC, Mongo, DTOs REST...) y se
convierte en un cajón de sastre.

- **Sí:** extraer el mapeo a su propia **clase** dentro del mismo módulo del
  adaptador (`PlanDtoMapper` junto al controller, por ejemplo).
- **No:** un módulo global con todos los mappers.

Además, el mapper no "crea un objeto de más": traduce el mismo dato entre dos
idiomas (fila de tabla ↔ objeto de negocio). Por eso hay `priceRow` (dominio → datos)
y `priceFrom` (datos → dominio).

---

## 18. Atomicidad: por qué `save()` del Plan necesita una transacción

`save()` ejecuta varios pasos (upsert de `plans`, borrar precios, insertar precios,
features). Sin transacción, cada paso queda confirmado al terminar. Si falla el
insert **después** del delete, el plan queda **sin precios**, un estado que el
dominio nunca permitiría.

Con una transacción, todo es una unidad: o se aplica completo o se revierte
(**rollback**). En WebFlux se usa `TransactionalOperator`:

```java
.as(transactionalOperator::transactional)
```

**Resuelto en la entrada 25:** la transacción la abre el caso de uso y el `save` se
une a ella, junto con el insert del evento en el outbox.

---

## 19. Upsert "check-then-act" y condiciones de carrera

`upsertRoot` hace `existsById` → `update` o `insert`. Son **dos consultas
separadas**: si dos peticiones guardan el mismo id nuevo al mismo tiempo, ambas ven
`exists = false`, ambas hacen `INSERT` y la segunda choca con la primary key.

La alternativa atómica en PostgreSQL es una sola sentencia:

```sql
INSERT INTO plans (...) VALUES (...)
ON CONFLICT (id) DO UPDATE SET ...;
```

**Resuelto de otra forma (entrada 36):** se reemplazó la consulta previa por la versión del
registro. La carrera de dos inserciones del mismo id ya fallaba bien (una choca con la clave
primaria); lo grave era el registro borrado que resucitaba, que `ON CONFLICT` no evita.

---

## 20. La capa web: el DTO como tercera representación

El mismo precio existe ahora en tres formas, cada una en su capa:

```
JSON / DTO (PriceRequest)  ──PlanDtoMapper──▶  Price (dominio)  ──priceRow──▶  PriceData (tabla)
```

- El controller **solo traduce** HTTP ↔ caso de uso. Las reglas de negocio siguen
  en el dominio y los casos de uso (regla de la spec).
- Los DTOs de entrada se validan con Bean Validation (`@Valid`, `@NotBlank`,
  `@NotNull`). Si fallan, el caso de uso **ni se llama**.
- El monto viaja como **texto** en las respuestas (`"59900.00"`) para que ningún
  cliente lo lea como `double` y pierda precisión.
- El formato lo define el dominio (`Money.toPlainAmount`), el mismo que viaja en los
  eventos; `formatAmount` solo lo usa. Respeta los decimales de la moneda **sin redondear nunca**: la base
  devuelve `59900.0000` y sale `"59900.00"`; `0.0050` sale `"0.005"`, no `"0.01"`.

---

## 21. Errores RFC 7807 (`ProblemDetail`) y switch exhaustivo

Los errores salen como `application/problem+json` con `type`, `title`, `status`,
`detail` y `code`. Spring 6 trae `ProblemDetail`; `GlobalErrorHandler` extiende
`ResponseEntityExceptionHandler` para que también los errores propios de Spring
(JSON mal formado, validación) salgan en ese formato.

El mapeo `BusinessException.Type → HttpStatus` vive en el adaptador web (el dominio
no sabe qué es un 404) y usa un `switch` **sin `default`**:

```java
return switch (type) {
    case AGENT_NOT_FOUND, PLAN_NOT_FOUND -> HttpStatus.NOT_FOUND;
    ...
};
```

Si se agrega un tipo nuevo al enum, el código **deja de compilar** hasta asignarle
un código HTTP. El compilador recuerda lo que una persona podría olvidar.

Un error inesperado responde 500 con un mensaje genérico. El mensaje real **solo se
registra en el log** y nunca se envía al cliente, porque podría filtrar detalles
internos.

---

## 22. Flag `-parameters` y slice test de WebFlux

**`-parameters`:** `@PathVariable String id` (sin nombre explícito) necesita que el
bytecode conserve los nombres de los parámetros. El plugin de Spring Boot agrega ese
flag solo; este proyecto no aplica ese plugin, así que se agregó a mano en
`main.gradle`. Sin él, desde Spring 6.1 falla **en tiempo de ejecución**, no al
compilar.

**`@WebFluxTest` vs. `@DataR2dbcTest`:** ambos son slice tests con una clase ancla en
el paquete raíz. Diferencia: los repositorios R2DBC se descubren por
autoconfiguración, pero los controllers se descubren por **component scan**. Por eso
el ancla web usa `@SpringBootApplication` (incluye `@ComponentScan`) y no solo
`@SpringBootConfiguration`.

---

## 23. Ciclo de vida como tabla de transiciones e invariante explícita

**Problema:** Agent y Plan tenían el mismo ciclo de vida, pero cada uno lo
implementaba con `if` sueltos, y de forma distinta e incompleta: `archive()`
dejaba saltar de DRAFT a ARCHIVED, y un plan no se podía archivar.

**Solución:** un solo enum, `PublicationStatus`, que contiene la tabla de
transiciones (`canTransitionTo`) en un switch exhaustivo:

```
DRAFT --publish--> PUBLISHED --archive--> ARCHIVED
                       ^                      |
                       +-------restore--------+
```

- Solo un DRAFT se elimina (`isDeletable`), porque ningún cliente lo vio.
- No existe PUBLISHED -> DRAFT: para retirar algo publicado, se archiva.

**La invariante que guía todo:** *un agente PUBLISHED siempre tiene al menos un
plan PUBLISHED.* Cada operación se diseña preguntando si puede romperla:

| Operación | ¿Puede romperla? | Qué se hace |
|---|---|---|
| Borrar plan (solo DRAFT) | No: un DRAFT no cuenta | Nada |
| Archivar plan | Sí, si es el último | 409 |
| Publicar o restaurar agente | Sí | Se exige un plan publicado |
| Borrar agente (solo DRAFT) | No: nunca fue público | Se borran sus planes primero y después el agente |

**Orden de las validaciones:** primero el estado y después la invariante. Así, un
error de estado (INVALID_STATE_TRANSITION) no se disfraza de otro error ni gasta
una consulta innecesaria.

**Borrado de un agente:** primero sus planes y después el agente, todo dentro de una
transacción (entrada 25). Si algo falla, no se borra nada.

---

## 24. Transactional Outbox: publicar eventos sin perderlos

**Problema:** al cambiar un precio hay que hacer dos cosas: guardar en Postgres y
avisar a RabbitMQ. Son dos sistemas distintos, y no existe una transacción que
abarque a los dos. Cualquier orden falla:

- Guardar y después enviar: si RabbitMQ está caído, el precio cambió y nadie se entera.
- Enviar y después guardar: si el guardado falla, se avisó de un cambio que no existe.

**Solución:** no hablar con RabbitMQ desde el caso de uso. El evento se guarda en
una tabla `outbox` **de la misma base**, junto con el cambio. Con una transacción
(entrada 25), los dos se confirman o se descartan juntos. Después,
un proceso aparte (`OutboxRelay`) lee las filas pendientes, las envía y las marca.

```
caso de uso ──> plans + outbox (misma transacción)
                         │
OutboxRelay (cada 2 s) ──┴──> RabbitMQ ──> consumidores
```

**Piezas:**

| Clase | Rol |
|---|---|
| `OutboxEventPublisher` | Implementa el puerto `EventPublisher`: solo inserta en `outbox`. |
| `EventContract` | Traduce el evento de dominio al JSON del contrato (versión 1). |
| `OutboxRelay` | Envía un lote en orden y marca cada fila después de la confirmación del broker. |
| `RabbitEventSender` | Envía con *publisher confirms*: RabbitMQ responde "lo recibí". |
| `OutboxRelayScheduler` | Repite el relay cada intervalo mientras la app vive. |

**Al menos una vez:** si el relay cae entre la confirmación y la marca, la fila se
reenvía. Por eso cada evento lleva `eventId`: el consumidor descarta el repetido
(idempotencia). Es preferible un duplicado detectable a un evento perdido.

**Decisiones:**

- El contrato JSON usa records propios y no los eventos del dominio: un cambio
  interno no puede alterar sin querer lo que leen otros servicios.
- `concatMap` y corte en el primer fallo: un evento nunca adelanta a uno anterior.
- Spring AMQP en lugar de Reactor RabbitMQ (sin mantenimiento desde 2023). El envío
  bloqueante corre en `boundedElastic`, fuera del camino de las peticiones HTTP.
- `published_at` en lugar de un booleano: además de "si", dice "cuándo".

---

## 25. Atomicidad con `TransactionalOperator`: el cambio y su evento, todo o nada

**Bug reproducido:** `changePrice` hacía dos escrituras independientes: guardar el
precio y después insertar el evento en `outbox`. Sin transacción, cada sentencia se
confirma sola (*autocommit*). Si el insert del outbox fallaba, el precio ya estaba
guardado: la API respondía 500, el precio había cambiado y ningún servicio se
enteraba.

**Cómo se reproduce** (a mano con psql y, automático, en `TransactionalConsistencyIT`):

```sql
ALTER TABLE outbox ADD CONSTRAINT test_block CHECK (false) NOT VALID;  -- el outbox rechaza filas nuevas
-- PUT /api/v1/admin/plans/{id}/price con 69900  ->  500
--   antes de la corrección: prices.amount = 69900 (cambió) y ningún evento nuevo
--   después:                prices.amount = 59900 (rollback)
ALTER TABLE outbox DROP CONSTRAINT test_block;
```

`NOT VALID` aplica la restricción solo a las filas nuevas; las existentes no se revisan.

**Solución:** cada caso de uso que escribe más de una vez corre completo dentro de
una transacción, respetando la arquitectura hexagonal:

```
PlanUseCase ──usa──> TransactionalGateway          (puerto, en el dominio, sin Spring)
                            ▲ implementa
                     R2dbcTransactionalAdapter ──> TransactionalOperator   (infraestructura)
```

```java
// Caso de uso: la unidad atómica es "cambio de negocio + su evento".
public Mono<Plan> changePrice(String planId, Price newPrice) {
    return transactions.inTransaction(findExisting(planId)
            .flatMap(before -> planGateway.save(before.changePrice(newPrice))
                    .flatMap(saved -> eventPublisher.publish(PriceUpdated.of(before, newPrice))
                            .thenReturn(saved))));
}

// Adaptador R2DBC
public <T> Mono<T> inTransaction(Mono<T> work) {
    return work.as(operator::transactional);
}
```

**Cómo funciona por dentro:**

1. Al suscribirse al `Mono`, `TransactionalOperator` toma una conexión y ejecuta `BEGIN`.
2. Guarda la transacción en el **contexto de Reactor**, no en un `ThreadLocal`. En
   WebFlux una misma petición puede pasar por varios hilos: el contexto viaja con el
   flujo; un `ThreadLocal` se quedaría en el hilo anterior.
3. Los repositorios R2DBC y el `DatabaseClient` del outbox buscan la transacción en
   ese contexto y usan la misma conexión.
4. Si el `Mono` completa, `COMMIT`. Si emite un error, `ROLLBACK`, y el error sigue
   su camino hasta el controller (500).

**Decisiones:**

- **Un puerto en lugar de `@Transactional`.** Los casos de uso no dependen de Spring
  (entrada 1). El puerto declara *qué* se necesita (atomicidad); el adaptador decide
  *cómo* (transacción R2DBC).
- **La transacción envuelve el caso de uso completo**, no solo el `save`. Quien sabe
  que "cambio + evento" es una unidad es el caso de uso. `PlanRepositoryAdapter.save`
  no abre su propia transacción: se une a la del caso de uso.
- **Solo donde hace falta:** todas las operaciones de escritura de `PlanUseCase`
  (guardan y emiten) y `deleteAgent`. Además, `publishAgent` y `restoreAgent` corren en
  una transacción para sostener el bloqueo del agente (entrada 27). Un `save` único sin
  evento ni bloqueo ya es atómico.
- **RabbitMQ queda fuera.** Un rollback de PostgreSQL no puede "desenviar" un
  mensaje. Por eso el caso de uso solo escribe en el outbox, que está en la misma
  base, y el relay envía después (entrada 24).
- **Pruebas:** en las unitarias el puerto se reemplaza por `PassThroughTransactions`,
  que deja pasar el flujo. La atomicidad real solo se puede probar contra una base
  real (`TransactionalConsistencyIT`).

**Lo que la transacción NO resuelve:** atomicidad no es aislamiento. Con el nivel por
defecto de PostgreSQL (`READ COMMITTED`), dos transacciones concurrentes pueden leer
el mismo estado y decidir las dos con datos que ya no son ciertos. Ese es el origen de
la carrera de `archivePlan` y de la actualización perdida (*lost update*, entrada 26),
que se resuelven con bloqueos o versiones, no con más transacciones.

**Preguntas de entrevista:**

- *¿Qué garantiza la A de ACID?* Que un conjunto de operaciones se aplica completo o
  no se aplica nada.
- *¿Por qué a veces `@Transactional` no tiene efecto?* Spring la aplica con un proxy.
  Si un método llama a otro método anotado del mismo bean (`this.metodo()`), la
  llamada no pasa por el proxy y no hay transacción. Tampoco aplica sobre métodos
  privados. En código reactivo, además, se pierde si el trabajo sale del flujo
  (por ejemplo, un `subscribe()` suelto dentro del método).
- *¿Cómo se propaga una transacción en WebFlux si no hay `ThreadLocal`?* Por el
  `Context` de Reactor, que viaja con la suscripción.
- *¿Se puede incluir el envío a RabbitMQ en la transacción de la base?* Solo con una
  transacción distribuida (2PC/XA), lenta y frágil. El Transactional Outbox evita
  necesitarla.
- *¿Por qué las transacciones deben ser cortas?* Mientras está abierta, retiene una
  conexión del pool y los bloqueos de las filas que escribió. Nunca se hacen llamadas
  de red lentas dentro de una transacción.

---

## 26. Actualización perdida: bloqueo optimista con `@Version`, ETag e `If-Match`

**Bug reproducido:** dos administradores abren el plan "Pro". A le cambia el nombre a
"Pro Plus" y guarda. B, que todavía ve la versión anterior, le cambia la descripción y
guarda. El `PUT` reemplaza el plan completo, así que el cambio de B lleva el nombre
viejo y **borra en silencio el de A**. Los dos reciben 200. Esto es una actualización
perdida (*lost update*): el último que guarda gana sin enterarse de que pisó algo.

Una transacción no lo evita (entrada 25): cada `PUT` es atómico por separado; el
problema es que B decidió con datos que ya no eran ciertos.

**Cómo se reproduce** (a mano con dos pestañas de Postman y, automático, en
`OptimisticLockingIT`):

```
A y B leen el plan          -> ETag: "0"
A: PUT If-Match: "0"        -> 200, ETag: "1"
B: PUT If-Match: "0"        -> antes: 200 y pisa a A   después: 409 CONCURRENT_MODIFICATION
B: GET /admin/plans/{id}    -> ETag: "1", ve "Pro Plus", vuelve a editar con If-Match: "1"
```

**Solución: bloqueo optimista.** Cada fila lleva un número de versión que sube en cada
cambio. Guardar exige decir sobre qué versión se trabajó; si ya no es la vigente, se
rechaza. "Optimista" porque no bloquea nada al leer: asume que los choques son raros y
los detecta al escribir.

Son dos capas que se complementan:

1. **Cliente ↔ servidor (HTTP).** La versión viaja en el header `ETag` de cada
   respuesta con un único recurso y vuelve en `If-Match` en el `PUT`. El caso de uso
   compara: `plan.requireVersion(expected)`. Esto cubre el caso de la reproducción, en
   el que entre la lectura de B y su guardado pasan minutos.
2. **Servidor ↔ base de datos (`@Version`).** Entre que el servidor lee la fila y la
   guarda pasan milisegundos, y otra petición puede guardar en ese hueco. Spring Data
   lo cierra con un `UPDATE` condicional:

```sql
UPDATE plans SET name = ?, ..., version = 2 WHERE id = ? AND version = 1
-- 0 filas actualizadas  =>  OptimisticLockingFailureException
```

La comparación y la escritura son **una sola sentencia**, así que no hay hueco
posible: si dos peticiones parten de la versión 1, PostgreSQL aplica la primera y la
segunda no encuentra ninguna fila con `version = 1`.

```java
// Dato (adaptador R2DBC): Spring Data maneja la columna sola
@Version
private Long version;   // INSERT -> 0; cada UPDATE -> +1 con "WHERE version = ?"

// Adaptador: el error de Spring se traduce al error de dominio
.onErrorMap(OptimisticLockingFailureException.class,
        e -> BusinessException.Type.CONCURRENT_MODIFICATION.build());

// Caso de uso
public Mono<Plan> updatePlan(String id, long expectedVersion, Plan data) {
    return transactions.inTransaction(findExisting(id)
            .map(existing -> existing.requireVersion(expectedVersion))
            .flatMap(existing -> saveAndEmit(...)));
}
```

**Contrato HTTP:**

| Situación | Respuesta |
|---|---|
| Respuesta con un único plan o agente | header `ETag: "3"` y `"version": 3` en el cuerpo |
| `PUT` sin `If-Match` | **428** `PRECONDITION_REQUIRED` |
| `If-Match` que no es una versión (incluido `*`) | **400** `INVALID_INPUT` |
| `If-Match` con una versión vieja | **409** `CONCURRENT_MODIFICATION` |
| `If-Match` con la versión vigente | 200 y `ETag` con la versión nueva |

Aplica a `PUT /admin/plans/{id}` y `PUT /admin/agents/{id}`, los dos que reemplazan el
recurso completo. Para recargar después de un 409 están `GET /admin/plans/{id}` y
`GET /admin/agents/{id}`, que devuelven cualquier estado con su `ETag`.

**Decisiones:**

- **`If-Match` obligatorio (428).** Si fuera opcional, un cliente que se olvida del
  header vuelve a tener el bug. El servicio todavía no tiene clientes externos, así que
  exigirlo ahora es barato.
- **409 en lugar de 412.** RFC 9110 define 412 *Precondition Failed* para un
  `If-Match` que no coincide. Elegimos 409 porque el mismo choque también puede
  detectarlo `@Version` en operaciones sin `If-Match` (publicar, archivar,
  cambiar el precio), y así el cliente maneja un único código con un único `code`.
- **La versión vive en el dominio** (`Plan.version`, `Agent.version`) como un dato
  opaco. El caso de uso necesita compararla; el dominio no sabe que en la base es una
  columna ni que en HTTP es un `ETag`.
- **La raíz del plan se guarda primero.** Su `UPDATE` es el que compara la versión: si
  choca, los precios y features no se tocan, y la transacción del caso de uso revierte
  todo.
- **Las demás operaciones no piden `If-Match`** (publicar, archivar, cambiar el
  precio). No reemplazan el recurso con lo que el cliente vio, pero `@Version` igual
  las protege de pisarse entre sí en el servidor.

**Optimista vs. pesimista:**

| | Optimista (`@Version`) | Pesimista (`SELECT ... FOR UPDATE`) |
|---|---|---|
| Al leer | No bloquea nada | Bloquea la fila hasta el fin de la transacción |
| Choque | Se detecta al guardar; uno falla y reintenta | El segundo espera a que el primero termine |
| Sirve para | Ediciones humanas largas, pocos choques | Decisiones cortas dentro de una transacción |

Un bloqueo pesimista no sirve para el caso del `PUT`: no se puede mantener una fila
bloqueada los minutos que un administrador pasa editando un formulario.

**Preguntas de entrevista:**

- *¿Qué es una actualización perdida?* Dos procesos leen el mismo dato, los dos lo
  modifican y el segundo en guardar sobrescribe al primero sin saberlo.
- *¿Por qué `READ COMMITTED` no la evita?* Cada sentencia ve lo confirmado hasta ese
  momento, pero nada impide que dos transacciones lean lo mismo y escriban después. La
  decisión se toma con un dato que caducó entre la lectura y la escritura.
- *¿Cómo detecta Spring Data el choque?* Agrega `AND version = ?` al `UPDATE`. Si
  actualizó 0 filas, otra transacción cambió la versión y lanza
  `OptimisticLockingFailureException`.
- *¿Qué es un ETag y para qué sirve `If-Match`?* El ETag identifica una versión de un
  recurso. `If-Match` hace la petición condicional: "aplícala solo si el recurso sigue
  en esta versión". Con `If-None-Match` se hace lo inverso para caché (304).
- *¿Qué hace el cliente con un 409?* Recarga el recurso, muestra los cambios del otro y
  decide si vuelve a aplicar los suyos con la versión nueva. Reintentar a ciegas con la
  versión nueva sería volver a pisar el cambio.
- *¿Cuándo conviene el bloqueo pesimista?* Cuando los choques son frecuentes y la
  operación es corta, y reintentar sale más caro que esperar.

---

## 27. Invariante entre filas: *write skew* y `SELECT ... FOR UPDATE`

**Bug reproducido:** un agente publicado tiene dos planes publicados. La regla (entrada
23) dice que un agente publicado debe conservar al menos uno, así que archivar el
último devuelve 409 `AGENT_HAS_NO_PUBLISHED_PLAN`. De a uno funciona. Pero si dos
administradores archivan **cada uno un plan distinto al mismo tiempo**:

```
A: ¿le queda otro plan publicado al agente?  -> sí, el plan 2   -> archiva el plan 1
B: ¿le queda otro plan publicado al agente?  -> sí, el plan 1   -> archiva el plan 2
   (B pregunta antes de que A confirme, así que todavía ve el plan 1 publicado)
Resultado: los dos reciben 200 y el agente queda publicado con 0 planes.
```

Cada uno validó bien, pero con un dato que dejó de ser cierto un instante después.
Esto se llama **write skew**: dos transacciones leen el mismo conjunto, cada una
escribe una fila **distinta**, y la combinación de las dos rompe una regla que cada
una por separado respetaba.

**Por qué no alcanzaba con lo que ya teníamos:**

- **La transacción (entrada 25)** hace que cada archivado sea atómico, pero no aísla
  uno del otro. Con `READ COMMITTED`, el nivel por defecto de PostgreSQL, cada
  sentencia ve solo lo confirmado, y el archivado de A todavía no lo está.
- **`@Version` (entrada 26)** detecta choques sobre **la misma fila**. Acá A modifica
  el plan 1 y B el plan 2: no hay nada que comparar.

El mismo hueco existía desde el otro lado: publicar el agente (que cuenta sus planes
publicados) mientras otro administrador archiva su único plan publicado (que ve al
agente todavía en borrador). Además, `publishAgent` y `restoreAgent` ni siquiera
corrían en una transacción.

**Cómo se reproduce:** a mano, con un trigger de PostgreSQL que demora 5 segundos cada
archivado y dos pestañas de Postman. En automático, en `PublishedPlanInvariantRaceIT`,
con la misma técnica: un trigger con `pg_sleep(1.5)` limitado al agente del test, la
primera request sale, 300 ms después la segunda, y se verifica que una responda 200 y
la otra 409.

```sql
CREATE FUNCTION slow_archive() RETURNS trigger AS $$
BEGIN
  IF NEW.status = 'ARCHIVED' THEN PERFORM pg_sleep(5); END IF;
  RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER slow_archive BEFORE UPDATE ON plans FOR EACH ROW EXECUTE FUNCTION slow_archive();
```

Sin la demora, la ventana dura milisegundos y el bug aparece "a veces" en producción,
nunca cuando uno lo busca. Ensanchar la ventana a propósito es la forma de convertir
una carrera en un test que falla siempre.

**Solución: bloqueo pesimista sobre la fila del agente.** Toda operación que valida la
regla bloquea primero la fila del agente con `SELECT ... FOR UPDATE`. El bloqueo dura
hasta el fin de la transacción, así que la segunda operación **espera** en ese punto y,
cuando sigue, cuenta los planes viendo ya lo que confirmó la primera:

```
A: SELECT * FROM agents WHERE id = ? FOR UPDATE   -> obtiene el bloqueo
B: SELECT * FROM agents WHERE id = ? FOR UPDATE   -> espera...
A: cuenta planes (2), archiva el plan 1, COMMIT   -> libera el bloqueo
B: ...sigue; cuenta planes (1, solo el suyo)      -> 409 AGENT_HAS_NO_PUBLISHED_PLAN
```

```java
// Puerto (dominio): la intención, no el SQL
Mono<Agent> findByIdForUpdate(String id);

// Repositorio Spring Data (adaptador R2DBC)
@Query("SELECT * FROM agents WHERE id = :id FOR UPDATE")
Mono<AgentData> findByIdForUpdate(String id);

// PlanUseCase.archivePlan, dentro de inTransaction
findExisting(id)
        .map(Plan::archive)                                    // valida el estado sin bloquear
        .flatMap(seen -> agentGateway.findByIdForUpdate(seen.getAgentId())
                .map(Agent::isPublished)
                .defaultIfEmpty(false))
        .flatMap(agentPublished -> findExisting(id)            // vuelve a leer el plan con el bloqueo tomado
                .flatMap(plan -> keepsAPublishedPlanWithout(plan, agentPublished)
                        .flatMap(keeps -> keeps ? saveAndEmit(plan.archive(), ARCHIVED)
                                                : error(AGENT_HAS_NO_PUBLISHED_PLAN))));

// AgentUseCase.publishAgent y restoreAgent: ahora en transacción y con el mismo bloqueo
transactions.inTransaction(agentGateway.findByIdForUpdate(id)
        .map(transition)
        .flatMap(next -> /* cuenta planes publicados y guarda o rechaza */));
```

**Decisiones:**

- **Bloquear el agente y no los planes.** La regla es *del agente*: su fila es el
  único punto por el que pasan todas las operaciones que la afectan. Bloquear los
  planes publicados no serviría para `publishAgent`: si alguien está archivando el
  último, no hay una fila "que falta" para bloquear.
- **Solo dentro de una transacción.** Fuera de una, el bloqueo se libera al terminar
  la sentencia y no protege nada. Por eso `publishAgent` y `restoreAgent` pasaron a
  `inTransaction`.
- **Un método aparte en el puerto.** `findById` sigue sin bloquear: las lecturas del
  catálogo no deben hacer esperar a nadie. Solo los caminos que validan la regla usan
  `findByIdForUpdate`.
- **Las operaciones que solo suman planes publicados** (`publishPlan`, `restorePlan`)
  no bloquean: no pueden romper la regla.
- **Deadlocks: siempre el mismo orden.** Un deadlock aparece cuando A tiene la fila 1
  y espera la 2 mientras B tiene la 2 y espera la 1. Al agregar el bloqueo apareció
  uno: `archivePlan` bloquea el agente y después modifica el plan, pero `deleteAgent`
  borraba los planes primero y el agente después. Con los dos a la vez, cada uno
  esperaría al otro; PostgreSQL lo detecta y aborta uno con error. Por eso
  `deleteAgent` también bloquea el agente antes de tocar los planes: todos los caminos
  van en el orden **agente, después planes**.
- **Volver a leer después del bloqueo.** La primera versión del fix leía el plan, esperaba
  el bloqueo y guardaba **la copia leída antes de esperar**. Si mientras tanto
  `deleteAgent` había borrado el agente y sus planes, el `save` no encontraba la fila y
  la insertaba de nuevo: un plan archivado resucitado, sin agente. El bloqueo hacía que
  ese hueco, antes de milisegundos, se diera **siempre** que las dos operaciones se
  cruzaban. Ahora `archivePlan` vuelve a leer el plan después del bloqueo; si ya no
  existe, responde 404 `PLAN_NOT_FOUND`. Regla general: **todo lo que se decide con el
  bloqueo tomado se lee con el bloqueo tomado**.

**Alternativas que descartamos:**

| Alternativa | Por qué no |
|---|---|
| Aislamiento `SERIALIZABLE` | Detecta el *write skew*, pero aborta transacciones con error de serialización y obliga a reintentar todas las operaciones. Es más caro y más difícil de razonar. |
| Constraint o trigger en la base | La regla cruza dos tablas: no se expresa con un `CHECK`. Un trigger la movería fuera del dominio. |
| Columna contador en `agents` (`published_plans`) | Convierte el *write skew* en un choque sobre la misma fila (`@Version` lo detectaría), pero obliga a mantener un dato duplicado sincronizado. |
| `pg_advisory_xact_lock` | Funciona, pero es un bloqueo "invisible" que no está atado a ninguna fila. `FOR UPDATE` se entiende leyendo la consulta. |
| `FOR NO KEY UPDATE` | Es más fino: no bloquea a quien solo necesita la clave de la fila (por ejemplo, una FK que la referencia). `plans` no tiene FK hacia `agents` (entrada 11), así que acá no hay diferencia práctica y `FOR UPDATE` es el que todos reconocen. |

**Preguntas de entrevista:**

- *¿Qué es write skew?* Dos transacciones leen datos que se solapan, cada una escribe
  una fila distinta, y juntas violan una regla que ninguna violó por separado. No es
  una actualización perdida: nadie pisa a nadie.
- *¿Por qué no lo detecta el bloqueo optimista?* `@Version` compara la versión de la
  fila que se escribe. Si cada transacción escribe una fila distinta, ninguna versión
  cambió por debajo.
- *¿Qué hace `SELECT ... FOR UPDATE`?* Bloquea las filas leídas hasta el fin de la
  transacción. Otra transacción que intente bloquear o modificar esas filas espera. Las
  lecturas comunes (`SELECT` sin `FOR UPDATE`) no esperan.
- *¿Qué nivel de aislamiento usa PostgreSQL por defecto y qué permite?* `READ
  COMMITTED`: cada sentencia ve lo confirmado antes de empezar. Permite lecturas no
  repetibles, fantasmas y *write skew*. `REPEATABLE READ` en PostgreSQL evita los dos
  primeros pero no el *write skew*; `SERIALIZABLE` sí.
- *¿Cómo testeás una condición de carrera sin que el test sea frágil?* Ensanchando la
  ventana a propósito (un trigger con `pg_sleep`, un latch en el código) para que la
  intercalación peligrosa ocurra siempre, en vez de lanzar mil hilos y esperar suerte.
- *¿Cómo evitás deadlocks con bloqueos pesimistas?* Bloqueando siempre en el mismo
  orden y lo antes posible dentro de la transacción, y manteniendo las transacciones
  cortas.
- *¿Un `SELECT ... FOR UPDATE` bloquea el hilo en una app reactiva?* No. La espera ocurre
  en PostgreSQL; el driver R2DBC no bloquea y el event loop sigue atendiendo otras
  requests. Lo que sí queda tomado mientras se espera es una **conexión del pool**, y con
  muchas esperas simultáneas el pool se puede agotar (`lock_timeout` pone un tope).
- *¿Qué pasa con lo que leíste antes de tomar el bloqueo?* Puede estar viejo: otra
  transacción pudo cambiarlo mientras esperabas. Lo que se usa para decidir o guardar se
  vuelve a leer con el bloqueo tomado.

---

## 28. Varias instancias y un solo relay: advisory lock de PostgreSQL

**Bug reproducido:** con dos instancias del servicio, cada una tiene su propio relay
(entrada 24) leyendo la **misma** tabla `outbox`. Las dos preguntan "¿qué hay
pendiente?" y, si la segunda pregunta antes de que la primera marque la fila, las dos
mandan el mismo evento:

```
Relay A: lee e1 pendiente -> lo envía -> (todavía no lo marcó)
Relay B: lee e1 pendiente -> lo envía otra vez
RabbitMQ: dos mensajes con el mismo messageId; en outbox, una sola fila
```

**Cómo se reproduce:** a mano, con dos instancias (API en 8080 y 8081; administración en
8090 y 8091, con `SERVER_PORT` y `MANAGEMENT_PORT`), un trigger que
demora 5 s el `UPDATE` de `outbox` y una cola de prueba enlazada a `trianova.events` con
`#`. En automático, en `OutboxIT.twoRelaysRunningAtOnceSendEachEventOnlyOnce`: dos
`OutboxRelay` sobre la misma base, el segundo 300 ms después, y se verifica que llegue
un solo mensaje.

**Dos soluciones posibles y por qué elegimos una:**

| | `SELECT ... FOR UPDATE SKIP LOCKED` | Un solo relay (`pg_try_advisory_xact_lock`) |
|---|---|---|
| Cómo funciona | Cada relay bloquea las filas que toma; los demás las saltean y toman otras | En cada vuelta un solo relay obtiene el lock y envía; los demás se saltean la vuelta |
| Duplicados por concurrencia | No | No |
| Orden de los eventos | **Se puede romper**: B envía un evento nuevo mientras A todavía envía uno anterior | Se mantiene |
| Envío en paralelo | Sí | No |

Elegimos el relay único porque el servicio promete orden
(`eventsArriveInTheOrderTheyOccurred`) y el volumen de un catálogo es bajo. Con
`SKIP LOCKED`, un consumidor que aplica los eventos en el orden de llegada podría quedarse
con un precio viejo o un estado equivocado. Las fechas (`occurredAt`) no cambian; cambia
el orden de llegada. Si un día el volumen lo pide, se puede pasar a `SKIP LOCKED`
agregando al contrato un número de versión por plan para que los consumidores ordenen.

**Cómo se coordinan instancias que no se conocen.** Las instancias no se comunican entre
sí: comparten la base. `pg_try_advisory_xact_lock(clave)` es un lock **con nombre**, no
atado a ninguna fila, que PostgreSQL le da a una sola transacción a la vez:

```
Vuelta de A                                Vuelta de B
BEGIN                                      BEGIN
pg_try_advisory_xact_lock -> true          pg_try_advisory_xact_lock -> false
lee pendientes, envía, marca               COMMIT, envió 0 (reintenta en 2 s)
COMMIT -> libera el lock
```

- `try`: no espera. Si otro lo tiene, responde `false` al instante y no se queda esperando.
- `xact`: se libera solo al terminar la transacción (COMMIT, ROLLBACK o conexión caída).
  Si A muere a mitad del lote, B toma el lock en la vuelta siguiente.
- La clave sale de `hashtext('catalog-service.outbox-relay')`: un nombre legible en lugar
  de un número mágico. Otro servicio en la misma base debe usar otro nombre.

```java
public Mono<Long> publishPending() {
    return Mono.defer(() -> {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        return outbox.tryAcquireRelayLock()
                .flatMap(acquired -> Boolean.TRUE.equals(acquired) ? sendBatch(failure) : Mono.just(0L))
                .as(transactions::transactional)
                .flatMap(sent -> failure.get() == null ? Mono.just(sent) : Mono.error(failure.get()));
    });
}
```

**El detalle de `onErrorResume`: PostgreSQL y RabbitMQ no comparten transacción.** El lock
vive lo que dura la transacción, así que el lote entero (lock, lectura, envíos y marcas)
corre en una. `TransactionalOperator` decide solo por cómo termina el flujo: normal ->
COMMIT, con error -> ROLLBACK. Si el lote es e1, e2, e3 y falla el envío de e2:

| | Sin `onErrorResume` | Con `onErrorResume` |
|---|---|---|
| Fin del flujo | con error -> ROLLBACK | normal -> COMMIT |
| e1 | se **desmarca** (`published_at` vuelve a `NULL`) aunque RabbitMQ ya lo tiene | queda marcado |
| Vuelta siguiente | envía e1 **otra vez**, e2, e3 | envía e2, e3 |

Un ROLLBACK deshace el `UPDATE` en la base, pero no puede "desenviar" lo que RabbitMQ ya
confirmó. Por eso `onErrorResume` guarda el error aparte, deja terminar el flujo normal
para que se confirme lo ya enviado, y relanza el error después del COMMIT para que el
scheduler lo registre. e3 nunca se intenta: el orden se mantiene.

**Lo que ninguna versión puede evitar.** Si el proceso muere después de que RabbitMQ
confirmó e1 y antes del COMMIT, al reiniciar e1 sigue pendiente y se reenvía. No existe un
paso indivisible que abarque "enviar a RabbitMQ" y "marcar en PostgreSQL". Invertir el
orden (marcar y después enviar) sería peor: un crash en el medio **perdería** el evento.
El outbox elige duplicar antes que perder; por eso la garantía es **al menos una vez** y
los consumidores deben ser idempotentes (descartar por `eventId`).

**La trampa que encontró la verificación: leer todo el lote antes de escribir.** La
primera versión enviaba directo desde el `SELECT` (`findPending(...).concatMap(...)`). Con
32 o más pendientes, el relay se colgaba para siempre, con el lock tomado, y ninguna
instancia volvía a enviar nada, sin un solo error en el log:

```
Dentro de la transacción hay UNA conexión:
  SELECT (devuelve 40 filas)  -> concatMap pide 32 por adelantado y procesa la primera
  UPDATE de la fila 1         -> espera a que la conexión termine el SELECT
  el SELECT espera a que concatMap pida más filas
  concatMap pide más solo cuando termina el UPDATE      => espera circular
```

Antes no pasaba porque cada sentencia tomaba su propia conexión del pool. La solución es
`collectList()`: se lee el lote completo (hasta `batch-size`, 100), el `SELECT` termina y
recién ahí se envía y se marca. Lo cubre `OutboxIT.aBatchLargerThanTheReactorPrefetchIsSentCompletely`
con 40 pendientes. Los tests con mocks (`Flux.just(...)`) no podían detectarlo: hace falta
la base real y más filas que el *prefetch* del operador.

**Costo:** la transacción queda abierta mientras se envía a RabbitMQ y ocupa una conexión
de la base. Normalmente son milisegundos; el peor caso es el timeout de confirmación (10 s)
por mensaje. Es una sola conexión y solo en la instancia que tiene el lock. Además, si la
app se apaga a mitad de un lote, la transacción se cancela con ROLLBACK y se reenvía ese
lote al volver: sigue siendo "al menos una vez", y se acota con el apagado ordenado
pendiente.

**Preguntas de entrevista:**

- *¿Cómo coordinás varias instancias sin que se hablen?* A través de un recurso compartido
  que garantice exclusión: acá, un advisory lock de PostgreSQL. Otras opciones son un lock
  en Redis o una elección de líder (ZooKeeper, Kubernetes Lease).
- *¿Qué es un advisory lock?* Un lock con nombre que la aplicación pide y PostgreSQL
  administra, sin relación con ninguna fila. `pg_try_*` no espera; `*_xact_*` se libera al
  terminar la transacción.
- *¿`SKIP LOCKED` o un solo consumidor?* `SKIP LOCKED` reparte el trabajo y escala, pero
  pierde el orden global. Un consumidor único conserva el orden y no escala. Depende de si
  los consumidores toleran desorden.
- *¿Por qué el outbox es "al menos una vez" y no "exactamente una vez"?* Porque la base y
  el broker no comparten transacción: siempre hay un instante entre enviar y marcar. Se
  completa con consumidores idempotentes.
- *¿Qué hace `concatMap` y en qué se diferencia de `flatMap`?* Procesa los elementos de a
  uno y espera a que termine cada operación antes de empezar la siguiente, así que mantiene
  el orden. `flatMap` las lanza en paralelo y pueden terminar en cualquier orden.
- *¿Por qué no conviene escribir mientras leés un resultado en la misma transacción
  reactiva?* Porque hay una sola conexión: el `SELECT` en streaming la ocupa hasta que se
  consuman sus filas, y el `UPDATE` queda esperando detrás. Se lee el lote acotado completo
  (`collectList`) y después se escribe.

---

## 29. Credenciales obligatorias: quitar el valor por defecto no basta

**Problema:** el `application.yml` tenía `${DB_PASSWORD:catalog}` y
`${RABBIT_PASSWORD:guest}`. Si en un servidor alguien olvidaba las variables, la app
arrancaba igual con contraseñas de ejemplo y nadie se enteraba. Además, `docker-compose`
publicaba PostgreSQL y RabbitMQ en `0.0.0.0`, es decir, en todas las interfaces de red.

**La sorpresa:** al quitar el valor por defecto, la app **no** dice "falta la variable".
Al enlazar la configuración (`spring.r2dbc.*`, `spring.flyway.*`), Spring Boot ignora los
placeholders que no puede resolver y deja el texto tal cual:

```
FATAL: password authentication failed for user "${DB_USER}"
```

El usuario es literalmente `${DB_USER}`. Parece un problema de contraseña y es una variable
sin definir.

**Solución:** exigir las propiedades antes de que nada se conecte.

```java
@Bean
static BeanFactoryPostProcessor requireCredentials(Environment environment) {
    return beanFactory -> {
        DATABASE.forEach(environment::getRequiredProperty);
        environment.getRequiredProperty(ISSUER);
        if (!brokerCredentialsInAddress(environment)) {
            BROKER.forEach(environment::getRequiredProperty);
        }
    };
}
```

**También se exige el emisor de tokens** (`issuer-uri`, entrada 34): sin él no se puede
validar ningún JWT.

El arranque falla con `Could not resolve placeholder 'DB_USER' in value "${DB_USER}"`.

- **`BeanFactoryPostProcessor`:** corre antes de que Spring cree los beans, o sea antes de
  Flyway y de RabbitMQ. Es `static` para que Spring no tenga que crear la clase antes.
- **`getRequiredProperty`:** a diferencia del enlace de configuración, resuelve los
  placeholders de forma estricta.
- **Se validan las propiedades `spring.*`, no las variables `DB_*`:** quien configure con
  `SPRING_R2DBC_PASSWORD` también cumple.
- **Excepción:** si `spring.rabbitmq.addresses` trae `amqp://usuario:clave@host`, Spring toma
  las credenciales de la URI y no se exigen las del broker.
- **El test quita las variables del sistema operativo.** `ApplicationContextRunner` lee el
  entorno real: con `DB_USER` definido en la máquina o en CI, el resultado cambiaría.

**Desarrollo local:** las credenciales de `docker-compose` y el emisor de Keycloak local
(puerto 8180) viven en `application-local.yml`, y hay que pedirlas a propósito:

```bash
./gradlew :applications-app-service:bootRun --args='--spring.profiles.active=local'
```

No se activa solo: así es evidente cuándo se usan contraseñas de ejemplo. Nunca debe
activarse en un entorno desplegado.

**Puertos:** `"127.0.0.1:5432:5432"` publica el puerto solo para la propia máquina. Con
`"5432:5432"` queda abierto a cualquiera que alcance el equipo por red. El cambio se aplica
al recrear los contenedores (`docker compose up -d`).

**Preguntas de entrevista:**

- *¿Por qué no conviene un valor por defecto para una contraseña?* Porque convierte un
  error de configuración en un servicio inseguro que parece sano. Mejor fallar al arrancar
  (*fail fast*).
- *¿Qué hace `${VAR:default}` en Spring?* Usa la variable si existe y, si no, el valor tras
  los dos puntos.
- *¿Qué es un `BeanFactoryPostProcessor`?* Un componente que se ejecuta cuando Spring ya
  conoce las definiciones de los beans pero todavía no creó ninguno.
- *¿Dónde deben vivir los secretos en producción?* Fuera del repositorio: variables de
  entorno inyectadas por la plataforma o un gestor de secretos.

---

## 30. Readiness y liveness: "estoy viva" no es "estoy lista"

**Problema:** con la base apagada, `GET /actuator/health/readiness` respondía **200 UP**.
Una plataforma como Kubernetes seguía mandando tráfico a una instancia que solo podía
devolver errores. El health general (`/actuator/health`) sí mostraba `DOWN`, pero las
plataformas preguntan por *readiness*.

Son dos preguntas distintas:

| Sonda | Pregunta | Si falla, la plataforma... |
|---|---|---|
| *liveness* | ¿El proceso sigue sano? | **reinicia** la instancia |
| *readiness* | ¿Puede atender tráfico ahora? | **deja de mandarle** tráfico |

**Solución:** por defecto, el grupo *readiness* solo incluye el estado interno de la
aplicación. Se le agrega la base:

```yaml
management:
  endpoint:
    health:
      group:
        readiness:
          include: readinessState,r2dbc
```

```
Base caída:  readiness -> 503 DOWN  (no le manden tráfico)
             liveness  -> 200 UP    (no la reinicien)
```

**Decisiones:**

- **La base no entra en *liveness*.** Reiniciar la app no arregla una base caída; con ella
  en *liveness*, la plataforma reiniciaría todas las instancias en bucle.
- **RabbitMQ no entra en *readiness*.** Sin broker la API sigue guardando cambios y los
  eventos esperan en el outbox (entrada 24). Incluirlo sacaría de servicio algo que
  funciona.

Lo cubre `DatabaseReadinessIT`, que apaga su propio PostgreSQL.

**Preguntas de entrevista:**

- *¿Diferencia entre liveness y readiness?* La primera decide si reiniciar; la segunda, si
  enviar tráfico.
- *¿Qué dependencias van en readiness?* Las que son imprescindibles para atender. Una
  dependencia que se puede diferir (acá, el broker gracias al outbox) queda fuera.
- *¿Por qué es peligroso poner la base en liveness?* Una caída de la base provocaría
  reinicios masivos que no la solucionan y empeoran la recuperación.

---

## 31. Tope de espera de locks: `lockWaitTimeout` y `RESOURCE_BUSY`

**Problema:** si una transacción retenía la fila de un agente (entrada 27), cualquier otra
que pidiera el `FOR UPDATE` esperaba **sin límite**, ocupando una conexión del pool (10 por
defecto). Con unas pocas atascadas, el servicio entero se quedaba sin conexiones.

**Solución:**

```yaml
spring:
  r2dbc:
    properties:
      lockWaitTimeout: PT5S   # PostgreSQL: lock_timeout
```

Pasados 5 s, PostgreSQL cancela la sentencia (`canceling statement due to lock timeout`,
SQLSTATE `55P03`) y los adaptadores la traducen a `RESOURCE_BUSY` (409, "reintentar").

**La sorpresa:** Spring no la envuelve en `PessimisticLockingFailureException`, como se
podría suponer, sino en `DataAccessResourceFailureException`, que también representa fallos
de conexión. Por eso se filtra por el SQLSTATE de la causa: una base caída no debe
disfrazarse de "recurso ocupado".

```java
return error.getCause() instanceof R2dbcException cause && "55P03".equals(cause.getSqlState());
```

**Decisiones:**

- **Un error nuevo y no `CONCURRENT_MODIFICATION`:** "alguien ya lo cambió, recarga" y
  "alguien lo está usando, reintenta" son situaciones distintas.
- **El límite vale para toda espera de lock, así que la traducción también.** La primera
  versión solo traducía el `FOR UPDATE` del agente. Un `PUT` o un archivado del mismo
  agente hacen un `UPDATE` que espera ese mismo lock y habrían salido como 500, cuando
  antes esperaban y terminaban bien. Ahora `LockTimeouts` envuelve todas las escrituras
  de agentes y planes.

**Preguntas de entrevista:**

- *¿Qué diferencia hay entre `lock_timeout` y `statement_timeout`?* El primero limita
  cuánto se espera un lock; el segundo, cuánto dura la sentencia completa.
- *¿Por qué mirar el SQLSTATE y no el mensaje?* El código es estable; el texto cambia con
  el idioma y la versión del servidor.
- *¿Qué ocurre sin ningún tope?* Las peticiones atascadas acumulan conexiones hasta agotar
  el pool.

---

## 32. Dockerfile y CI con GitHub Actions

**Problema:** el servicio solo corría con `./gradlew bootRun` en una máquina de desarrollo,
y los tests solo se ejecutaban si alguien se acordaba.

**Imagen (`Dockerfile`):** dos etapas.

| Etapa | Contiene | Llega a producción |
|---|---|---|
| `build` | JDK 21 y el código; genera el jar | No |
| final | JRE 21 y el jar | Sí |

- La app corre con un usuario sin privilegios (`app`).
- `application-local.yml` se borra antes de compilar: las claves de desarrollo no viajan.
- Sin las variables de credenciales, el contenedor no arranca (entrada 29).

**Pipeline (`.github/workflows/ci.yml`):**

```
push a develop o PR a main:  test (./gradlew check) -> image (construye, no publica)
push a main:                 test                   -> image (construye y publica en GHCR)
```

`image` depende de `test` (`needs`): si un test falla, no hay imagen. La imagen se etiqueta
con el SHA del commit, así se sabe exactamente qué código contiene. `GITHUB_TOKEN` lo crea
GitHub en cada ejecución; no hay contraseñas guardadas.

**Trampas de venir de Windows:**

- Git había guardado `gradlew` sin permiso de ejecución; en Linux fallaba. Se corrige con
  `git update-index --chmod=+x gradlew`.
- La copia local tenía fines de línea CRLF, que rompen un script de shell dentro de Docker.
  `.gitattributes` fuerza LF para `gradlew`.

**Verde sin haber probado nada.** Las pruebas de integración usan
`disabledWithoutDocker = true`: si Testcontainers no logra hablar con Docker, se **saltan**
en lugar de fallar, y el pipeline publicaría una imagen sin haberlas ejecutado. Dos
medidas: Testcontainers subió de 1.20.3 a 1.21.4 (las versiones viejas no hablan con los
Docker más nuevos) y un paso del pipeline falla si alguna prueba quedó saltada.

**Preguntas de entrevista:**

- *¿Por qué un build multietapa?* La imagen final no lleva compilador ni código fuente:
  pesa menos y expone menos.
- *¿Por qué no correr como root en un contenedor?* Si alguien explota la app, tiene menos
  permisos.
- *¿Diferencia entre CI y CD?* CI integra y verifica cada cambio; CD lo entrega o lo
  despliega. Aquí hay CI y publicación de la imagen; el despliegue aún no.
- *¿Por qué etiquetar con el SHA y no solo `latest`?* `latest` cambia; el SHA permite saber
  qué hay desplegado y volver atrás.

---

## 33. Keycloak en local: realm, roles y tokens

**Idea central:** el catálogo **no hace login**. Un servidor de identidad (Keycloak)
comprueba quién es el usuario y entrega un **token** firmado; los servicios solo lo
validan y deciden según el rol.

```
Cliente -> Keycloak: usuario y contraseña -> token (JWT firmado con su clave privada)
Cliente -> catalog-service: petición + token -> verifica la firma y el rol
```

| Concepto | Qué es | Aquí |
|---|---|---|
| Realm | Espacio aislado de usuarios y aplicaciones | `trianova` |
| Client | Aplicación que pide tokens | `postman` |
| Role | Permiso | `ADMIN` |
| JWT | Token con datos (`claims`) y firma | los roles van en `realm_access.roles` |

La configuración vive en `keycloak/trianova-realm.json` y se importa al crear el
contenedor (`start-dev --import-realm`). Lo que se cambie en la consola web se pierde al
recrearlo. Un usuario sin roles recibe un token **sin** el claim `realm_access`.

**Flujo directo solo para pruebas.** El cliente `postman` envía usuario y contraseña a
Keycloak (*password grant*). En una aplicación real no: el usuario escribe la contraseña
en la pantalla de Keycloak (*authorization code* con PKCE) y la aplicación nunca la ve.
Las claves del archivo son de juguete y solo sirven en local.

**Preguntas de entrevista:**

- *¿Autenticación o autorización?* Autenticar es probar quién eres (Keycloak); autorizar es
  decidir qué puedes hacer (cada servicio).
- *¿Cómo valida un servicio un JWT sin preguntar a Keycloak en cada petición?* Con la clave
  pública del emisor (endpoint JWKS): verifica la firma localmente.
- *¿Por qué los tokens duran poco (aquí, 5 minutos)?* Porque no se pueden revocar
  fácilmente; si se filtra uno, sirve por poco tiempo.
- *¿Por qué se desaconseja el password grant?* La aplicación ve la contraseña y no permite
  login social ni segundo factor de forma normal.

---

## 34. El servicio como *resource server*: validar y autorizar

**Antes:** cualquiera podía crear, publicar o borrar con `/api/v1/admin/**`.

**Ahora:** el servicio valida el JWT que emite Keycloak (entrada 33) y decide por rol.

```
Petición + token -> ¿firma válida, emisor correcto, no expirado?  no -> 401
                 -> ¿la ruta exige un rol que el token no tiene?  sí -> 403
                 -> controlador
```

- **No pregunta a Keycloak en cada petición:** descarga la clave pública del emisor
  (`issuer-uri`) y verifica la firma localmente. Por eso arranca aunque Keycloak esté
  apagado; lo necesita al validar el primer token.
- **Roles de Keycloak:** vienen en `realm_access.roles` y hay que convertirlos en
  autoridades `ROLE_*`; sin ese conversor, `hasRole("ADMIN")` nunca se cumple.
- **CSRF desactivado:** protege sesiones basadas en cookies; aquí no hay cookies.
- **401 frente a 403:** 401 es "no sé quién eres"; 403, "sé quién eres y no puedes".
- **Errores:** mismo formato RFC 7807 con `code` (`UNAUTHENTICATED`, `FORBIDDEN`).

**Pruebas sin Keycloak:** las de integración reemplazan el `ReactiveJwtDecoder` con dos
tokens fijos (`TestTokens`); las de controladores usan `mockJwt()`. Las reglas se prueban
en `SecurityRulesIT`.

**Pendiente:** no se comprueba la audiencia (`aud`): cualquier token del realm es válido
como identidad. Para administrar sigue haciendo falta el rol.

**Preguntas de entrevista:**

- *¿Qué es un resource server?* Un servicio que protege recursos validando tokens que
  emitió otro.
- *¿Qué es JWKS?* El endpoint donde el emisor publica sus claves públicas.
- *¿Por qué validar en cada servicio si ya hay un gateway?* *Zero trust*: la red interna
  no se considera segura y el servicio necesita el rol para decidir.
- *¿Por qué no se puede revocar un JWT fácilmente?* Se valida sin consultar al emisor; por
  eso duran poco.

---

## 35. Métricas con Micrometer, Prometheus y Grafana

**Problema:** el cuelgue del relay de la entrada 28 no dejaba ningún error en el log. Sin
números, nadie se habría enterado hasta que un cliente reclamara.

```
catalog-service ──/actuator/prometheus──▶ Prometheus ──▶ Grafana
   Micrometer           (puerto 8090)        guarda        gráficas
```

| Pieza | Rol |
|---|---|
| Micrometer | Mide dentro de la app; Spring Boot ya registra peticiones, memoria, conexiones |
| Prometheus | Pide las métricas cada 15 s (*pull*) y guarda la serie temporal |
| Grafana | Consulta Prometheus y dibuja |

**Métricas propias del outbox:**

- `outbox_pending`: eventos sin enviar.
- `outbox_oldest_pending_age_seconds`: la clave. Un relay detenido no produce errores, pero
  esta edad sube sin parar. Es la métrica que habría delatado el bug.
- `outbox_relay_failures_total`: vueltas del relay que fallaron.

**Gauge en una app reactiva:** Prometheus lee un *gauge* de forma síncrona. Consultar la
base en ese momento bloquearía un hilo del event loop. Por eso el valor vive en memoria
(`AtomicLong`) y un temporizador propio de `OutboxMetrics` lo refresca cada 15 s con un
`COUNT` y un `MIN(created_at)`, sin depender del relay.

**El error que encontró la revisión:** la primera versión guardaba la **edad** ya calculada.
Si el relay se colgaba, nadie la refrescaba y quedaba congelada: justo lo contrario de lo
que se buscaba. Ahora se guarda el **instante** del evento más viejo y la edad se calcula
cuando Prometheus la lee. Calcular una resta no bloquea, así que puede hacerse ahí.

**Y el segundo, de la revisión de 4 lentes:** el refresco seguía dependiendo del relay. Si el
último refresco vio la cola vacía y el relay se colgaba en la vuelta siguiente, nadie
volvía a consultar: pendientes en 0 y "todo sano". Ahora las métricas tienen su **propio
temporizador**, con un tiempo límite por consulta. Lección: lo que vigila a un componente
no puede depender de que ese componente funcione.

**Puerto de administración:** el actuator se movió al 8090, que no se expone a internet.
Prometheus no sabe pedir tokens a Keycloak, y así las métricas no quedan públicas en el
8080. Dos detalles:

- En WebFlux, las reglas de seguridad **también** se aplican en ese puerto: hubo que dejar
  pasar `/actuator/prometheus` de forma explícita.
- Si alguien configurara los dos puertos iguales, las métricas quedarían públicas en la API.
  `ManagementPortGuard` detiene el arranque en ese caso.

**Trampa de las pruebas:** Spring Boot desactiva la exportación de métricas en las pruebas;
`MetricsIT` la activa con `@AutoConfigureObservability`.

**Preguntas de entrevista:**

- *¿Pull o push?* Prometheus tira (*pull*) de cada servicio; si un servicio deja de
  responder, eso mismo ya es una señal.
- *¿Counter o gauge?* Un contador solo sube (fallos totales); un gauge sube y baja
  (pendientes ahora).
- *¿Por qué medir la edad y no solo la cantidad?* Con poco tráfico, pocos pendientes pueden
  esconder un relay detenido; la edad no.
- *¿Por qué no publicar las métricas en el puerto público?* Revelan rutas, volumen y
  detalles internos útiles para un atacante.

---

## 36. Cierre del servicio: la versión decide INSERT o UPDATE, retención del outbox y arquitectura como test

### 1. El registro que "resucita"

**Bug:** un administrador abre un plan para editarlo; otro lo borra; el primero guarda. El
guardado hacía `existsById` -> la fila ya no existe -> `INSERT`: el plan **vuelve a aparecer**
con los datos viejos y sin que nadie lo note. Pasaba con planes y con agentes.

```
A lee el plan (versión 0)      B borra el plan      A guarda su copia
                                                     antes: existsById = false -> INSERT  (resucita)
                                                     ahora: tiene versión -> UPDATE ... WHERE version = 0
                                                            no encuentra fila -> 409 CONCURRENT_MODIFICATION
```

**Solución:** la versión (`@Version`, entrada 26) dice si el registro es nuevo. Un registro
**nuevo** no trae versión y se inserta; uno que **ya existió** trae su versión y solo puede
actualizarse. Si la fila ya no está, el `UPDATE ... WHERE version = ?` no toca nada y Spring lo
convierte en `OptimisticLockingFailureException`, que el adaptador traduce a
`CONCURRENT_MODIFICATION`.

- `AdapterOperations.save` llama a `isNew(data)`. Por defecto sigue consultando si existe, para
  los adaptadores sin versión; `AgentRepositoryAdapter` lo sobrescribe (`version == null`).
- `PlanRepositoryAdapter.upsertRoot` aplica la misma regla.
- Un `INSERT` con un id que ya existe falla por la clave primaria en lugar de pisar la fila.

**Por qué no `ON CONFLICT`:** la entrada 19 proponía `INSERT ... ON CONFLICT DO UPDATE`.
Resuelve la carrera de dos inserciones, pero **seguiría resucitando** la fila borrada, porque un
upsert siempre termina escribiendo. El problema real no era la atomicidad de la consulta sino
no saber si el registro había existido antes: eso lo dice la versión.

### 2. Retención del outbox

**Problema:** cada cambio deja una fila en `outbox` y nunca se borraba. La tabla crece sin
límite, y el índice de pendientes (parcial) no ayuda a las filas publicadas.

`OutboxCleaner` borra las filas **ya publicadas** con más de 7 días (`app.events.outbox.retention`),
en lotes de 1.000 (`cleanup-batch-size`), cada hora (`cleanup-interval`).

```sql
DELETE FROM outbox WHERE id IN (
    SELECT id FROM outbox
    WHERE published_at IS NOT NULL AND published_at < :cutoff
    ORDER BY published_at LIMIT :limit)
```

- **Subconsulta con `LIMIT`:** `DELETE` de PostgreSQL no admite `LIMIT` directamente.
- **Nunca borra un pendiente**, por viejo que sea: sigue esperando su envío (lo prueba un test).
- **Índice parcial** `idx_outbox_published` (migración V5): sin él, cada lote recorre la tabla
  completa. Cuesta una escritura extra al marcar un evento como publicado.
- **Lotes:** una sola sentencia sobre millones de filas mantendría bloqueadas muchas filas y
  generaría mucho trabajo de una vez.
- **Sin lock:** borrar lo mismo dos veces no tiene efecto, así que varias instancias pueden
  limpiar a la vez.
- Mismo patrón que las métricas: un temporizador propio (`SmartLifecycle`), independiente del relay.

### 3. La arquitectura como test (ArchUnit)

`ArchitectureTest` falla si alguien rompe las reglas del hexágono:

| Regla | Qué protege |
|---|---|
| El dominio y los casos de uso no dependen de Spring, R2DBC ni Jakarta | El negocio es Java puro |
| El dominio no conoce casos de uso ni adaptadores | Las dependencias apuntan hacia adentro |
| Web, persistencia y mensajería no se conocen entre sí | Cada adaptador se puede cambiar sin tocar los demás |

**Hallazgo honesto:** hoy la estructura de módulos de Gradle ya impide esas dependencias (el
módulo del dominio ni siquiera tiene Spring en su classpath). Un test que nunca falla no
demuestra nada, así que se comprobó con una mutación: dándole Spring al módulo del dominio y
anotando una clase, la regla falla. ArchUnit protege contra el día en que alguien **agregue** esa
dependencia al `build.gradle`.

### 4. Ajustes menores

- `ManagementPortGuard` distingue "puerto sin definir" de "puerto igual al de la API", con un mensaje para cada caso.
- El panel de errores 5xx excluye el actuator, igual que el de peticiones.
- `OutboxRelaySchedulerTest`: una vuelta con error se cuenta y el bucle sigue.
- `LockTimeoutIT` cubre también publicar un plan y borrar un agente.

### 5. Qué queda diferido, a propósito

| Pendiente | Por qué se deja |
|---|---|
| Comprobar la audiencia (`aud`) del token | Solo importa cuando haya más de un servicio o cliente |
| CORS | Hace falta cuando exista un frontend en un navegador |
| Apagado ordenado | Decisión tomada: los datos ya son consistentes; es una mejora de despliegue |
| Health en el puerto de la API | Decisión tomada: se mantiene en el puerto de administración |
| Dónde desplegar | Depende del presupuesto y de la primera venta |

**Preguntas de entrevista:**

- *¿Cómo sabe un repositorio si debe insertar o actualizar cuando el id lo asigna el dominio?*
  Con un dato que lo diga: la versión, un indicador `isNew` o una consulta previa (que es
  vulnerable a carreras).
- *¿Por qué `ON CONFLICT DO UPDATE` no resuelve la fila que resucita?* Porque un upsert
  siempre escribe: no distingue "nunca existió" de "existió y la borraron".
- *¿Por qué borrar por lotes y no todo de una vez?* Para no bloquear muchas filas ni saturar
  el registro de transacciones, y para poder interrumpir sin perder lo avanzado.
- *¿Qué ganas con ArchUnit si Gradle ya separa los módulos?* Protege contra cambios de
  configuración y cubre reglas que el compilador no ve (qué paquete puede usar a cuál).
- *¿Cómo compruebas que un test de arquitectura funciona?* Introduciendo la violación a
  propósito y viendo que falla.

---

## 37. Procesos en segundo plano del outbox: `SmartLifecycle`, el cleaner y cuánto cuesta el polling

El módulo `rabbitmq` tiene tres procesos que viven mientras viva la aplicación y que nadie
dispara desde una petición HTTP. Esta entrada explica cómo se mantienen vivos, qué decide el
cleaner y si el costo del outbox se justifica.

### 1. `SmartLifecycle`: arranque y apagado ordenados

Es una interfaz de Spring: llama a `start()` cuando el contexto termina de levantar y a
`stop()` cuando se cierra.

```java
public interface SmartLifecycle {
    void start();
    void stop();
    boolean isRunning();                              // Spring solo llama a stop() si es true
    default boolean isAutoStartup() { return true; }  // false: Spring ni llama a start()
    default int getPhase() { return DEFAULT_PHASE; }
}
```

Lo usan tres clases, todas con el mismo patrón: `start()` crea una suscripción de Reactor y
la guarda en un `Disposable`; `stop()` la cancela.

| Clase | Qué mantiene vivo | Configuración |
|---|---|---|
| `OutboxRelayScheduler` | Bucle que envía a RabbitMQ | `app.events.relay.interval` (2s), `app.events.relay.enabled` |
| `OutboxMetrics` | Refresco de métricas | `app.events.metrics.refresh-interval` (15s) |
| `OutboxCleaner` | Borrado de eventos publicados viejos | `app.events.outbox.cleanup-interval` (1h) |

```java
@Override
public void start() {
    loop = Mono.defer(relay::publishPending)
            .onErrorResume(error -> { metrics.relayFailed(); LOG.warn(...); return Mono.empty(); })
            .then(Mono.delay(interval))     // espera después de terminar la vuelta
            .repeat()
            .subscribe();                   // aquí recién arranca; devuelve el Disposable
}

@Override
public void stop() { if (loop != null) loop.dispose(); loop = null; }
```

- `subscribe()` devuelve un `Disposable`: es la única forma de cancelar lo que se arrancó. Por
  eso se guarda en un campo `volatile` (`start()` y `stop()` pueden correr en hilos distintos).
- `isAutoStartup()` es el interruptor: con `app.events.relay.enabled=false` Spring no llama a
  `start()`. Así los tests y las instancias que solo atienden HTTP no levantan el relay.
- Métricas y cleaner usan `Flux.interval(Duration.ZERO, intervalo)` con `onBackpressureDrop()` y
  `concatMap`: disparan **por reloj**, sin solaparse si una vuelta se atrasa. El relay, en cambio,
  espera el intervalo **después** de terminar cada vuelta.

| Alternativa | Por qué no |
|---|---|
| `@Scheduled` | Pensado para hilos bloqueantes; aquí todo es reactivo |
| `@PostConstruct` | Arranca antes de tiempo y no tiene gancho de apagado |
| `CommandLineRunner` | Solo arranque, sin `stop()`, y corre una vez |

**Límite conocido:** `stop()` solo cancela la suscripción; no espera a que termine la vuelta en
curso. Si el relay estaba enviando, la transacción hace *rollback* y lo no marcado se reintenta
al arrancar (el consumidor deduplica por `eventId`). Es seguro, pero no es un apagado ordenado;
eso quedó diferido (entrada 36).

### 2. El cleaner: dos números distintos y una condición

| Propiedad | Valor | Responde a |
|---|---|---|
| `retention` | 7 días | ¿Qué tan viejo debe ser un evento publicado para borrarlo? |
| `cleanup-interval` | 1 hora | ¿Cada cuánto se despierta el cleaner a revisar? |

La hora **no** significa "borrar lo de hace una hora": solo es la frecuencia de revisión. Lo que
se borra lo decide la retención.

Ninguno de los dos valores está en `application.yml`: viven como valor por defecto en las
anotaciones `@Value` de `OutboxCleaner` (`${app.events.outbox.cleanup-interval:1h}`). Se
pueden sobrescribir agregando la propiedad al yml. Como usa `Flux.interval(Duration.ZERO, ...)`,
hace una limpieza inmediata al arrancar y después una por hora.

La decisión de qué borrar está en un solo SQL (`OutboxRepository.deletePublishedBefore`):

```sql
DELETE FROM outbox
WHERE id IN (
    SELECT id FROM outbox
    WHERE published_at IS NOT NULL      -- ya se envió
      AND published_at < :cutoff        -- y se envió hace más de la retención
    ORDER BY published_at
    LIMIT :limit)                       -- lote de 1.000
```

con `cutoff = Instant.now().minus(retention)`. Se deben cumplir las dos condiciones:

| Fila | `published_at` | ¿Se borra? |
|---|---|---|
| Pendiente, de hace 30 días | `NULL` | No, nunca: sigue esperando su envío |
| Publicada hace 2 días | hace 2 días | No, es más nueva que el corte |
| Publicada hace 9 días | hace 9 días | Sí |

- Se compara contra `published_at`, **no** contra `created_at`: lo que cuenta es cuándo salió.
- Un pendiente jamás se toca, aunque RabbitMQ lleve semanas caído.
- `cleanOnce()` repite lotes hasta que uno borra menos que `batchSize`: así no se bloquean miles
  de filas en una sola operación.
- Los 7 días son una decisión de negocio, no una regla técnica. Una fila publicada ya cumplió su
  función; se conserva un tiempo para diagnosticar ("no me llegó el evento X"), para reenviar
  manualmente y para tener margen ante fallos de fin de semana.

### 3. ¿Es costoso el polling? ¿Vale la pena el outbox?

El relay despierta cada 2 s: unas 43.200 vueltas al día por instancia. Aun así, el costo de una
vuelta vacía es de milisegundos, porque los índices parciales (`idx_outbox_pending`,
`idx_outbox_published`) solo contienen las filas relevantes: en estado normal casi no hay
pendientes y el índice está casi vacío.

| Proceso | Frecuencia | Costo |
|---|---|---|
| Relay | cada 2 s | Bajo si no hay nada pendiente; abre una transacción y toma una conexión del pool unos ms |
| Métricas | cada 15 s | Bajo (`COUNT` y `MIN` sobre el índice parcial) |
| Cleaner | cada 1 h | Bajo; sube solo con un backlog grande |

El costo real del outbox no es CPU sino **complejidad** (10 clases, un advisory lock, una
transacción con `onErrorResume` y sus tests). La pregunta correcta no es "¿cambia seguido?"
sino "¿qué pasa si se pierde un evento?":

| Enfoque | Si RabbitMQ cae o la app muere justo después del commit |
|---|---|
| Publicar directo tras el commit | El precio cambió en la base, el evento se perdió y nadie se entera |
| Outbox | El evento queda guardado y sale cuando RabbitMQ vuelve |

Que los precios cambien poco **empeora** el caso del publicado directo: un fallo que ocurre una
vez al año es el que nadie detecta, y el consumidor queda con un precio viejo indefinidamente.

**Contrapeso honesto:** hoy no existe ningún consumidor. El outbox es una garantía para un
servicio de la fase 2 que todavía no está construido, y eso es construir con anticipación.

**Decisión tomada:** se conserva el outbox y **no se cambia nada por ahora**. La palanca
disponible, sin tocar código, es subir `app.events.relay.interval` (p. ej. a 30 s: 2.880 vueltas
al día y hasta 30 s de latencia, irrelevante si los precios cambian pocas veces al año). Una
mejora mayor sería disparar el relay tras cada commit y dejar el polling lento solo de respaldo;
a escala mayor, CDC (Debezium) evita el polling, a cambio de operar un componente más.

**Medición pendiente:** las métricas actuales no miden el costo del relay (solo pendientes, edad
del más viejo y fallos). Para medirlo haría falta un `Timer` alrededor de `publishPending()`.

### 4. Qué eventos emite el servicio

Solo hay dos tipos y ambos son de **planes**:

| Evento | Cuándo |
|---|---|
| `PriceUpdated` | Cambia el precio de un plan (`PlanUseCase.changePrice`) |
| `PlanChanged` | Un plan se crea, edita, publica, archiva, restaura o elimina |

El agente no emite eventos propios: cambiar su nombre o descripción no genera nada. La única
excepción indirecta es eliminar un agente, que emite un `PlanChanged DELETED` por cada uno de
sus planes (`AgentUseCase`). El precio vive en el plan, no en el agente. Archivar un agente no
emite nada.

**Preguntas de entrevista:**

- *¿Por qué `SmartLifecycle` y no `@PostConstruct` para un bucle en segundo plano?* Porque
  ofrece arranque y apagado ordenados; con `@PostConstruct` no hay gancho de apagado y el
  proceso quedaría huérfano.
- *¿Para qué sirve `isRunning()`?* Spring solo llama a `stop()` si devuelve `true`; evita
  detener algo que nunca arrancó.
- *¿Qué diferencia hay entre `retention` y `cleanup-interval`?* La primera decide qué se borra
  (edad desde la publicación); la segunda, cada cuánto se revisa.
- *¿Por qué el cleaner compara con `published_at` y no con `created_at`?* Porque importa cuándo
  salió el evento, no cuándo se generó.
- *Si los datos cambian poco, ¿sobra el outbox?* No: la frecuencia no cambia el riesgo de
  perder un evento, y un fallo raro es el más difícil de detectar. Lo que sí se puede ajustar
  es el intervalo de polling.
