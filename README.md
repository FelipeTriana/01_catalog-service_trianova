# Trianova — Catalog Service

Primer microservicio del backend SaaS de Trianova AI. Responde a una sola pregunta:
**¿qué vende Trianova y a qué precio?** (agentes, planes, precios y features).

Construido con **arquitectura hexagonal** (estructura multi-módulo por capas), **Spring WebFlux**
y **Java 21**. La especificación técnica completa está en
`../Catalog-Service-Especificacion-Tecnica.pdf`.

> Para estudiar el proyecto en orden, empieza por [HOJA-DE-RUTA-ESTUDIO.md](HOJA-DE-RUTA-ESTUDIO.md); la
> bitácora [APRENDIZAJE.md](APRENDIZAJE.md) explica cada decisión.

## Requisitos

- Un JDK para correr Gradle (vale JDK 17+).
- **No** necesitás instalar Java 21: Gradle lo descarga solo vía *toolchain* (foojay).

## Estructura (hexagonal, multi-módulo Gradle)

```
domain/
  model/      # Entidades, objetos de valor, enums y puertos (gateways). Java puro, sin Spring.
  usecase/    # Casos de uso: AgentUseCase y PlanUseCase.
infraestructure/
  entry-points/reactive-web/   # Controllers REST, DTOs y errores RFC 7807.
  driven-adapters/
    r2dbc-repository/          # Persistencia reactiva en PostgreSQL (migraciones V1, V2 y V4).
    rabbitmq/                  # Eventos vía Transactional Outbox (migración V3) + relay a RabbitMQ.
    security/                  # Resource server que valida el JWT de Keycloak (próximo paso).
  helpers/r2dbc-commons/       # AdapterOperations reactivo.
applications/app-service/      # Arranque, wiring de casos de uso y configuración (application.yml).
```

## Eventos publicados

Exchange topic `trianova.events`. Contrato JSON en `EventContract` (versión 1).

| Routing key | Cuándo |
|---|---|
| `catalog.plan.changed` | Plan creado, editado, publicado, archivado, restaurado o borrado (`changeType`). |
| `catalog.price.updated` | Cambio de precio de un ciclo; lleva `oldAmount` (null si el ciclo es nuevo) y `newAmount`. |

Entrega **al menos una vez**: los consumidores deben descartar duplicados por `eventId`
(también viaja como `messageId` del mensaje AMQP).

Con varias instancias, en cada vuelta un solo relay envía (advisory lock de PostgreSQL):
los eventos no se duplican por concurrencia y llegan en el orden en que ocurrieron.

Configuración:

| Propiedad | Default | Uso |
|---|---|---|
| `spring.rabbitmq.publisher-confirm-type` | — | **Obligatoria:** `correlated`. Sin confirmaciones el servicio no arranca. |
| `app.events.exchange` | `trianova.events` | Exchange de destino. |
| `app.events.relay.interval` | `2s` | Espera entre lotes del relay. |
| `app.events.relay.batch-size` | `100` | Eventos por lote. |
| `app.events.relay.enabled` | `true` | Apaga el relay (p. ej. en una instancia solo HTTP). |
| `app.events.outbox.retention` | `7d` | Cuánto se conservan los eventos ya publicados. |
| `app.events.outbox.cleanup-interval` | `1h` | Cada cuánto se limpia el outbox. |
| `app.events.outbox.cleanup-batch-size` | `1000` | Filas borradas por lote. |
| `app.events.metrics.refresh-interval` | `15s` | Cada cuánto se refrescan las métricas del outbox. |

**Regla de oro:** las dependencias apuntan siempre hacia adentro (hacia el dominio).

## Edición concurrente (ETag / If-Match)

Cada respuesta con un único plan o agente trae su versión en el header `ETag` (y en el
campo `version`). Los `PUT /api/v1/admin/plans/{id}` y `PUT /api/v1/admin/agents/{id}`
reemplazan el recurso completo, así que exigen devolverla en `If-Match`:

| Caso | Respuesta |
|---|---|
| Sin `If-Match` | 428 `PRECONDITION_REQUIRED` |
| Versión vieja (alguien guardó antes) | 409 `CONCURRENT_MODIFICATION`: recargar con `GET /api/v1/admin/plans/{id}` o `GET /api/v1/admin/agents/{id}` |
| Versión vigente | 200 con el `ETag` nuevo |

La regla "un agente publicado conserva al menos un plan publicado" también se respeta
con administradores simultáneos: archivar un plan, publicar o restaurar un agente
bloquean la fila del agente (`SELECT ... FOR UPDATE`) antes de validarla. Si dos
archivan a la vez los dos últimos planes publicados, uno recibe 200 y el otro 409
`AGENT_HAS_NO_PUBLISHED_PLAN`. Si una escritura espera más de 5 s un recurso retenido por otra,
la respuesta es 409 `RESOURCE_BUSY`: reintentar.

## Correr el servicio

```bash
# Infraestructura local: PostgreSQL 16 y RabbitMQ (consola en http://localhost:15672, guest/guest)
docker compose up -d

# Arranca en http://localhost:8080; Flyway aplica V1..V5 al iniciar.
# El perfil local usa las credenciales de docker-compose; solo para tu máquina.
./gradlew :applications-app-service:bootRun --args='--spring.profiles.active=local'

# Salud. readiness exige la base; liveness no depende de nada externo.
# El actuator vive en el puerto de administración (8090), no en el de la API.
curl http://localhost:8090/actuator/health
curl http://localhost:8090/actuator/health/readiness
```

Variables obligatorias fuera del perfil local (sin ellas el arranque falla): `DB_USER`,
`DB_PASSWORD`, `RABBIT_USER`, `RABBIT_PASSWORD` y `JWT_ISSUER_URI` (el realm de Keycloak).

Variables opcionales (con su default): `DB_HOST` (localhost), `DB_PORT` (5432), `DB_NAME`
(catalog), `RABBIT_HOST` (localhost), `RABBIT_PORT` (5672), `SERVER_PORT` (8080) y
`MANAGEMENT_PORT` (8090; debe ser distinto de `SERVER_PORT`, o el servicio no arranca).

## Identidad (Keycloak, solo local)

`docker compose up -d` también levanta Keycloak en http://localhost:8180 (consola:
`admin`/`admin`) e importa el realm `trianova` desde `keycloak/`. Usuarios de prueba:
`admin@trianova.test`/`admin` (rol `ADMIN`) y `cliente@trianova.test`/`cliente`.

Pedir un token:

```bash
curl -d grant_type=password -d client_id=postman -d username=admin@trianova.test -d password=admin \
  http://localhost:8180/realms/trianova/protocol/openid-connect/token
```

Ese realm es **solo para local**: claves de juguete y sin protección contra fuerza bruta.
Nunca se importa en un Keycloak compartido o desplegado.

## Seguridad

El servicio valida el JWT de Keycloak y autoriza por rol; no hace login.

| Ruta | Acceso |
|---|---|
| `GET /api/v1/agents`, detalle y planes | Público |
| `/api/v1/admin/**` | Rol `ADMIN` |
| `/actuator/health/**`, `/actuator/info`, `/actuator/prometheus` | Público, solo en el puerto 8090 |
| Cualquier otra | Token válido |

Sin token válido: 401 `UNAUTHENTICATED`. Sin permiso: 403 `FORBIDDEN`. Todavía no se
comprueba la audiencia del token.

Usar el token: `curl -H "Authorization: Bearer <token>" http://localhost:8080/api/v1/admin/agents`

## Métricas (Prometheus y Grafana)

El servicio publica sus métricas en http://localhost:8090/actuator/prometheus. Ese puerto
no se expone a internet, así Prometheus las lee sin token.

| Métrica | Qué indica |
|---|---|
| `outbox_pending` | Eventos guardados que todavía no salieron a RabbitMQ |
| `outbox_oldest_pending_age_seconds` | Cuánto lleva esperando el más viejo: si sube sin parar, el relay está detenido |
| `outbox_relay_failures_total` | Vueltas del relay que terminaron con error |
| `http_server_requests_seconds_*` | Peticiones por ruta, código de respuesta y tiempo |

`docker compose up -d` levanta además Prometheus (http://localhost:9090) y Grafana
(http://localhost:3000, `admin`/`admin`) con el panel *Catalog Service* ya armado.
Prometheus lee la app en `host.docker.internal:8090`, así que la app corre en tu máquina
(`bootRun`) y no dentro de Docker. Las métricas del outbox se refrescan con su propio
temporizador (`app.events.metrics.refresh-interval`, 15 s), independiente del relay: un relay
colgado o apagado no las congela, y la edad del más viejo sube sin parar.

Si en http://localhost:9090/targets la app aparece **DOWN**, permite Java en el firewall de
Windows para redes privadas: Prometheus la alcanza desde Docker, no desde `localhost`.

El puerto 8090 escucha en todas las interfaces: en un despliegue **no debe publicarse**
hacia internet; solo Prometheus, dentro de la red interna, tiene que alcanzarlo.

## Imagen Docker y CI

```bash
docker build -t catalog-service .
```

La imagen exige `DB_USER`, `DB_PASSWORD`, `RABBIT_USER`, `RABBIT_PASSWORD`, `JWT_ISSUER_URI` y, fuera de
`localhost`, `DB_HOST` y `RABBIT_HOST`. GitHub Actions corre los tests y construye la imagen
en cada push a `develop` o `main` y en los PR a `main`; solo desde `main` la publica en
`ghcr.io/felipetriana/catalog-service`, etiquetada con el SHA del commit.

## Comandos

```bash
# Compilar y correr las pruebas (la primera vez descarga Gradle 8.10 y el JDK 21)
./gradlew build

# Solo pruebas
./gradlew test

# Reporte de cobertura (JaCoCo)
./gradlew jacocoTestReport
```

## Estado actual

- [x] Esqueleto multi-módulo en Java 21 (Gradle 8.10).
- [x] Capa de dominio: `Agent`, `Plan`, `Price`, `Feature`, `Money` + puertos, con pruebas unitarias.
- [x] Casos de uso (`AgentUseCase`, `PlanUseCase`).
- [x] Adaptadores: REST, R2DBC, RabbitMQ (Outbox).
- [x] Seguridad: JWT de Keycloak y rol `ADMIN` para administrar.
- [x] app-service: arranque, wiring, configuración y docker-compose (prueba de humo HTTP → outbox → RabbitMQ).
- [x] Transacciones: cada cambio y su evento en el outbox se confirman o se revierten juntos.
- [x] Concurrencia: bloqueo optimista con `@Version` e `If-Match` (sin actualizaciones perdidas).
- [x] Concurrencia: bloqueo pesimista del agente al validar sus planes publicados (sin *write skew*).
- [x] Concurrencia: un solo relay activo con advisory lock (sin envíos duplicados entre instancias).
- [x] Configuración: credenciales obligatorias y puertos de la infraestructura local solo en `127.0.0.1`.
- [x] Operación: la base forma parte de *readiness*.
- [x] Operación: tope de 5 s a la espera de locks.
- [x] Entrega: Dockerfile y CI en GitHub Actions (el despliegue está pendiente).
- [x] Datos: un registro borrado no resucita al guardarse una copia vieja; el outbox se limpia solo.
- [x] Arquitectura: reglas del hexágono comprobadas por un test (ArchUnit).

## Decisiones diferidas

| Tema | Por qué se deja |
|---|---|
| Audiencia (`aud`) del token | Importa cuando haya más de un servicio o cliente |
| CORS | Hace falta cuando exista un frontend en un navegador |
| Apagado ordenado | Mejora de despliegue; los datos ya son consistentes |
| Dónde desplegar | Pendiente de decidir (con ARM si es Oracle) |
| Cobro, suscripciones y facturación | Otros servicios del diseño (Customer, Order, Payment...) |
- [x] Operación: métricas en Prometheus y panel en Grafana (el outbox incluido).
