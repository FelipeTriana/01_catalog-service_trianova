# Hoja de ruta de estudio — Catalog Service

Esta guía ordena **qué estudiar y en qué orden** para entender todo lo construido. Cada etapa
dice qué concepto aprender, dónde verlo en el código, qué entradas de la bitácora
([APRENDIZAJE.md](APRENDIZAJE.md)) leer y un ejercicio para comprobar que lo entendiste.

## Cómo estudiar cada etapa

1. **Lee** el concepto en la bitácora, sin mirar el código.
2. **Busca** el código indicado y léelo con la explicación al lado.
3. **Corre** el test que lo prueba y míralo pasar.
4. **Rómpelo a propósito** (ejercicio): quita una línea y mira qué test falla y por qué.
5. **Explícalo en voz alta**, como en una entrevista, con las preguntas del final de cada entrada.

Si no puedes explicar una etapa sin leer, repítela antes de seguir.

Comandos útiles:

```powershell
docker compose up -d                                   # PostgreSQL, RabbitMQ, Keycloak, Prometheus, Grafana
./gradlew :applications-app-service:bootRun --args='--spring.profiles.active=local'
./gradlew check                                        # todos los tests
./gradlew :domain-usecase:test                         # solo la lógica de negocio
```

---

## Etapa 1 — La forma del proyecto: arquitectura hexagonal

**Concepto:** el negocio en el centro, sin saber nada de bases de datos, web ni mensajería. Los
adaptadores (web, base de datos, RabbitMQ) se conectan por **puertos** (interfaces).

| Dónde verlo | Qué mirar |
|---|---|
| `domain/model` | Entidades y los puertos (`AgentGateway`, `PlanGateway`, `EventPublisher`) |
| `domain/usecase` | Los casos de uso: orquestan el dominio usando solo puertos |
| `infraestructure/driven-adapters` | Implementan los puertos (R2DBC, RabbitMQ) |
| `infraestructure/entry-points` | Controladores REST: traducen HTTP a casos de uso |
| `applications/app-service` | Arranca todo y une las piezas |

**Bitácora:** 1, 6, 17. **Test que lo protege:** `ArchitectureTest` (entrada 36).

**Ejercicio:** en `domain-model/build.gradle` agrega una dependencia de Spring y anota una
clase del dominio con `@Component`. Corre `./gradlew check` y mira qué regla falla. Revierte.

**Debes poder explicar:** por qué las flechas de dependencia apuntan hacia adentro.

---

## Etapa 2 — El dominio: reglas del negocio

**Concepto:** las reglas viven en el dominio, no en los controladores. Objetos inmutables,
agregados y objetos de valor.

| Dónde verlo | Qué mirar |
|---|---|
| `Agent`, `Plan` | Estados `DRAFT -> PUBLISHED -> ARCHIVED` y qué transición está permitida |
| `Money`, `Price` | Dinero con `BigDecimal` y moneda, nunca `double` |
| `PlanUseCase.archivePlan` | La regla "un agente publicado conserva un plan publicado" |

**Bitácora:** 2, 3, 4, 5, 23. **Tests:** los de `domain-model` y `domain-usecase`.

**Ejercicio:** intenta archivar el último plan publicado de un agente publicado desde Postman.
Luego busca en el código dónde nace el error `AGENT_HAS_NO_PUBLISHED_PLAN`.

**Debes poder explicar:** qué es un agregado y por qué `Plan` no se modifica, se reconstruye.

---

## Etapa 3 — Programación reactiva (Reactor)

**Concepto:** `Mono` (0 o 1 resultado) y `Flux` (0 a N), operadores y por qué no se bloquea el hilo.

| Operador | Para qué se usa aquí |
|---|---|
| `flatMap` / `concatMap` | Encadenar pasos asincrónicos; `concatMap` conserva el orden (el relay) |
| `switchIfEmpty` / `defaultIfEmpty` | "No existe" convertido en error de negocio |
| `onErrorMap` / `onErrorResume` | Traducir o contener errores |
| `Mono.defer` | Que algo se evalúe al suscribirse, no al construirse |

**Bitácora:** 12 y las partes de `concatMap` y `onErrorResume` de la 28.

**Ejercicio:** en `OutboxRelay`, cambia `concatMap` por `flatMap` y razona qué se rompe (el orden
de los eventos). Después revierte.

**Debes poder explicar:** por qué en una app reactiva nada se ejecuta hasta que alguien se suscribe.

---

## Etapa 4 — Persistencia con R2DBC y Flyway

**Concepto:** acceso a la base sin bloquear, migraciones versionadas y cómo se guarda un agregado
que ocupa varias tablas.

| Dónde verlo | Qué mirar |
|---|---|
| `db/migration` (V1 a V5) | La evolución del esquema, una migración por cambio |
| `PlanRepositoryAdapter` | Un `Plan` desarmado en tres tablas y vuelto a armar |
| `AdapterOperations` | La clase base reutilizable |

**Bitácora:** 8, 9, 10, 11, 15, 16, 18, 19, 36.

**Ejercicio:** crea un plan y mira en psql las filas de `plans`, `prices` y `plan_features`.
Cambia el precio y comprueba que no quedan filas huérfanas.

**Debes poder explicar:** por qué no hay clave foránea entre planes y agentes, y qué decide
si un guardado es INSERT o UPDATE.

---

## Etapa 5 — Transacciones y concurrencia (la parte más valiosa)

**Concepto:** cuatro problemas distintos, cuatro herramientas distintas.

| Problema | Herramienta | Entrada | Test |
|---|---|---|---|
| El cambio se guarda pero su evento no | Transacción (`TransactionalOperator`) | 18, 25 | `TransactionalConsistencyIT` |
| Dos administradores se pisan (*lost update*) | Bloqueo optimista: `@Version`, `ETag`, `If-Match` | 26 | `OptimisticLockingIT` |
| Una regla que cruza filas (*write skew*) | `SELECT ... FOR UPDATE` | 27 | `PublishedPlanInvariantRaceIT` |
| Dos instancias envían el mismo evento | *Advisory lock* | 28 | `OutboxIT` |
| Esperas sin fin por un lock | `lockWaitTimeout` | 31 | `LockTimeoutIT` |

**Ejercicio (el más importante):** para cada fila, reproduce el bug a mano como hicimos (dos
pestañas de Postman y un trigger con `pg_sleep`) y luego corre el test de la tabla. Después quita
la corrección y comprueba que el test falla.

**Debes poder explicar:** la diferencia entre bloqueo optimista y pesimista, qué es el nivel de
aislamiento `READ COMMITTED` y por qué no evita estos casos.

---

## Etapa 6 — Eventos y el Transactional Outbox

**Concepto:** publicar un evento sin perderlo ni inventarlo, aunque la base y el broker no
compartan transacción.

```
cambio + fila en outbox (misma transacción) -> relay -> RabbitMQ -> consumidores
```

| Dónde verlo | Qué mirar |
|---|---|
| `OutboxEventPublisher` | Escribe el evento en la tabla, no en RabbitMQ |
| `OutboxRelay` + `OutboxRelayScheduler` | Lee pendientes, envía con confirmación y marca |
| `OutboxCleaner` | Borra los publicados viejos |
| `EventContract` | El JSON exacto que recibirá otro servicio |

**Bitácora:** 5, 24, 28, 36. **Ejercicio:** apaga RabbitMQ, crea un plan y mira cómo el evento
espera en `outbox`. Enciéndelo y míralo salir.

**Debes poder explicar:** por qué la garantía es "al menos una vez" y qué debe hacer un
consumidor para tolerar duplicados.

---

## Etapa 7 — La capa web: contratos y errores

| Concepto | Dónde | Entrada |
|---|---|---|
| DTO como tercera representación del dato | `web/*/dto` | 20 |
| Errores en formato RFC 7807 (`ProblemDetail`) | `GlobalErrorHandler` | 21 |
| Tests de la capa web sin base de datos | `AgentControllerTest` (`@WebFluxTest`) | 22 |
| `ETag`, `If-Match` y los códigos 428, 409 | `ETags` | 26 |

**Ejercicio:** pide un plan inexistente y un `PUT` sin `If-Match`; compara las dos respuestas de error.

---

## Etapa 8 — Seguridad con Keycloak

**Concepto:** tu servicio **no hace login**: valida un token firmado y autoriza por rol.

```
Postman -> Keycloak (usuario y clave) -> token JWT
Postman -> catalog-service (token) -> verifica firma, emisor y rol ADMIN
```

| Dónde verlo | Qué mirar |
|---|---|
| `keycloak/trianova-realm.json` | Realm, rol y usuarios de prueba |
| `SecurityConfig` | Reglas de acceso y la conversión de roles |
| `RequiredCredentialsConfig` | El servicio no arranca sin credenciales |

**Bitácora:** 29, 33, 34. **Tests:** `SecurityRulesIT`, `RequiredCredentialsConfigTest`.

**Ejercicio:** pega un token de admin en un decodificador de JWT (solo con los de prueba) y busca
`realm_access`. Cambia una letra del token y mira el 401.

**Debes poder explicar:** autenticación frente a autorización, y qué falta (la audiencia, `aud`).

---

## Etapa 9 — Operación: Docker, CI, salud y métricas

| Tema | Dónde | Entrada |
|---|---|---|
| Imagen en dos etapas, usuario sin privilegios | `Dockerfile` | 32 |
| Pipeline: probar, construir y publicar | `.github/workflows/ci.yml` | 32 |
| *Liveness* frente a *readiness* | `application.yml` | 30 |
| Prometheus y Grafana, métricas del outbox | `observability/`, `OutboxMetrics` | 35 |

**Ejercicio:** apaga PostgreSQL y mira `/actuator/health/readiness` pasar a `DOWN` mientras
`liveness` sigue `UP`. Detén el relay (`app.events.relay.enabled=false`) con eventos pendientes
y mira subir la edad del evento más viejo en Grafana.

**Debes poder explicar:** por qué el monitoreo no puede depender de lo que monitorea (entrada 35).

---

## Etapa 10 — Cómo se prueba todo esto

| Tipo | Ejemplo | Para qué |
|---|---|---|
| Unitarias con mocks | `PlanUseCaseTest` | Lógica rápida y aislada |
| Integración con contenedores reales | `OutboxIT`, `*RepositoryAdapterIT` | SQL, locks y mensajes de verdad |
| Carreras provocadas | `PublishedPlanInvariantRaceIT` | Un trigger con `pg_sleep` ensancha la ventana |
| Arquitectura | `ArchitectureTest` | Protege las reglas del hexágono |

**Bitácora:** 7, 8 y las secciones de pruebas de cada entrada.

**Idea clave:** un test debe haber **fallado** alguna vez. Por eso cada corrección empezó con un
test en rojo, y por eso se comprobó con una mutación que el de arquitectura funciona.

---

## Lo que queda fuera (y por qué)

| Tema | Estado |
|---|---|
| Audiencia del token, CORS, apagado ordenado | Diferidos a propósito (README, "Decisiones diferidas") |
| Customer, Order, Payment, Subscription | Los siguientes servicios de tu diseño |
| Que el agente de IA funcione | El "Mundo 2": no se toca todavía |
| Dónde desplegar | Sin decidir; ver la comparación de opciones gratuitas |

## Orden sugerido y ritmo

| Semana | Etapas |
|---|---|
| 1 | 1 y 2 (arquitectura y dominio): lo que más rápido se aprende |
| 2 | 3 y 4 (reactivo y persistencia) |
| 3 | 5 (concurrencia): tómate el tiempo, es lo más valioso para entrevistas |
| 4 | 6 y 7 (eventos y web) |
| 5 | 8 y 9 (seguridad y operación) |
| 6 | 10 y repaso: explica cada etapa en voz alta, sin mirar |

## Autoevaluación final

Si puedes responder esto sin mirar el código, entendiste el proyecto:

1. ¿Por qué el dominio no importa Spring?
2. ¿Qué pasa si el servicio se cae entre enviar un evento a RabbitMQ y marcarlo como publicado?
3. ¿Por qué `@Version` no detecta el *write skew* y qué lo detecta?
4. ¿Qué hace `onErrorResume` en el relay y qué pasaría sin él?
5. ¿Por qué un relay colgado no deja errores y cómo se detecta?
6. ¿Qué valida el servicio de un token y qué no (todavía)?
7. ¿Por qué un registro borrado no "resucita" ahora al guardarse una copia vieja?
