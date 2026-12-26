# Tomato Live Backend

Modular Spring Boot 3.4.5 (Java 21) backend for **Tomato Live** — real-time food ordering, signed payment webhooks, race-safe concurrent dispatch, live Redis GEO rider tracking with SSE ETA streaming, and grounded AI order support.

---

## Architecture

```mermaid
flowchart LR
    Client["Customers / Restaurants / Riders / Ops"] --> Security["Spring Security + Stateless JWT"]
    PaymentGW["Payment Provider"] --> Webhook["POST /api/payments/webhook (HMAC-SHA256)"]
    Security --> Orders["order module (Idempotent Orders & FSM)"]
    Security --> Dispatch["dispatch module (Pessimistic Locking)"]
    Security --> Tracking["tracking module (Redis GEO + SSE Hub)"]
    Security --> Support["support module (Grounded AI + Fallback)"]
    Eval["POST /api/eval/actors"] --> Actor["actor module"]

    Orders --> PG[("PostgreSQL (Neon)")]
    Webhook --> PG
    Dispatch --> PG
    Actor --> PG
    Support --> PG

    Orders -->|"Idempotency cache"| Redis[("Redis (Upstash)")]
    Orders -->|"READY order queue"| Redis
    Tracking -->|"GEOADD / 60s online TTL"| Redis
    Support -->|"Live location & online status"| Redis
    Support -.->|"Optional tool-calling (OPENAI_API_KEY)"| OpenAI["OpenAI Chat Completions"]
```

### Module Layout (`com.tomatolive`)

| Package | Responsibility |
| --- | --- |
| `actor` | `Actor` entity (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), repository, and service |
| `order` | Idempotent order creation (`Idempotency-Key` backed by Redis + PostgreSQL unique constraint), strict status state machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, `CANCELLED`), domain events |
| `payment` | `POST /api/payments/webhook` with HMAC-SHA256 `X-Signature` verification (`t=<unix>,v1=<hex>`, 5-minute replay window) and idempotent `payment_events` persistence |
| `dispatch` | Background Redis queue worker (`DispatchWorker`), 30-second offer expiry sweep, and race-safe atomic offer acceptance (`DispatchService`) |
| `tracking` | High-frequency rider GPS pings stored in Redis GEO (`riders:geo`) with 60s online TTL, Haversine ETA calculation, and SSE streaming (`GET /api/orders/{id}/track`) |
| `support` | Grounded AI order support (`POST /api/support/ask`) with OpenAI tool-calling when `OPENAI_API_KEY` is set and a deterministic tool-grounded fallback plus ops `delay_reason` classification |
| `eval` | Test/eval actor seeding (`POST /api/eval/actors`, gated by `EVAL_ENABLED=true`) |
| `security` | Stateless JJWT 0.12.x authentication filter, role authorities, JSON 401/403 handlers |
| `common` | API exceptions, `ErrorResponse`, and `GlobalExceptionHandler` |
| `config` | `AppProperties`, `RedisConfig` (supports `redis://` and `rediss://`), and Swagger/OpenAPI config (`/docs`) |

---

## Key Engineering Guarantees

### 1. Preventing Double-Assignment, Capacity Overflows, and Late-Timeout Accepts

Offer acceptance (`POST /api/riders/{id}/offers/{offerId}/accept` in `DispatchService.acceptOffer`) runs inside a single PostgreSQL transaction using **pessimistic write locks** (`SELECT ... FOR UPDATE`):

1. **No stale L1 cache reads**: Performs a scalar JPQL lookup (`findOrderIdById`) before acquiring locks so Hibernate cannot return an unlocked cached `DeliveryOffer`.
2. **Canonical global lock ordering (deadlock prevention)**: Every mutating dispatch path acquires locks strictly in the order:
   `Order` -> `Actor` (rider) -> `DeliveryOffer`.
3. **Atomic validation under lock**:
   - Offer must belong to the authenticated rider and still be `PENDING`.
   - **Late-timeout rejection**: Checks `!offer.getExpiresAt().isAfter(now)` (or `createdAt <= now - 30s`). Even if the background timeout sweep hasn't run yet, accepting after the 30-second TTL fails immediately with `409 CONFLICT` (`OFFER_EXPIRED`).
   - **No double assignment**: Checks `order.getRiderId() != null` -> `409 CONFLICT` (`ORDER_ALREADY_ASSIGNED`).
   - **Order readiness**: Checks `order.getStatus() == OrderStatus.READY` -> `409 CONFLICT` (`ORDER_NOT_READY`).
   - **Capacity enforcement**: Counts the rider's active orders (`PLACED`, `ACCEPTED`, `READY`, `PICKED_UP`) while holding the rider row lock; if `activeOrders >= capacity` -> `409 CONFLICT` (`RIDER_AT_CAPACITY`).
4. **Atomic superseding**: Marks the winning offer `ACCEPTED`, assigns `order.riderId`, and bulk-updates all other `PENDING` offers for the same order to `REJECTED` (`supersedeOtherPendingOffers`).
5. **Timeout sweep & re-queue**: `DispatchWorker.sweepExpiredOffers()` runs every 2 seconds, locking `Order -> DeliveryOffer`, transitioning expired `PENDING` offers to `EXPIRED`, and re-enqueueing unassigned `READY` orders onto `dispatch:queue` after transaction commit.

### 2. Scaling Rider Location Writes

High-frequency GPS pings (`POST /api/riders/{id}/location`, e.g., 100 riders pinging every 5 seconds = 20 writes/s) **never write to PostgreSQL**:

- `RiderLocationService.updateLocation` executes two O(log N) / O(1) Redis operations:
  - `GEOADD riders:geo <lng> <lat> <riderId>` (clamped to valid Web Mercator bounds)
  - `SET rider:online:<riderId> 1 EX 60` (60-second online liveness TTL)
- Radius queries (`findNearbyOnlineRiders`) fetch sorted candidates with distance + coordinates in one `GEORADIUS` call and verify liveness in a single batched `MGET` (`multiGet`).
- Offline riders whose TTL expires are lazily evicted during queries and periodically purged by `RiderLocationCleanupScheduler` (every 30 seconds).
- SSE broadcasts read rider coordinates directly from Redis and only query PostgreSQL for active orders when at least one SSE emitter is connected.

### 3. Live Tracking SSE Event Payloads

**Endpoint:** `GET /api/orders/{id}/track` (`Accept: text/event-stream`, authenticated as the order's `CUSTOMER`, `RESTAURANT`, assigned `RIDER`, or `ADMIN`).

Every SSE `data:` frame is a JSON object (`OrderTrackingEvent`):

```json
{
  "event_type": "LOCATION_UPDATED",
  "order_id": "8c5d9e2a-...",
  "status": "PICKED_UP",
  "rider_id": "3a1b7f4c-...",
  "rider_lat": 12.972415,
  "rider_lng": 77.596102,
  "eta_seconds": 318,
  "distance_km": 2.21,
  "updated_at": "2026-12-25T08:30:15.123Z"
}
```

| `event_type` | When emitted |
| --- | --- |
| `SNAPSHOT` | Immediately upon connecting to `/api/orders/{id}/track` |
| `STATUS_UPDATED` | After order status transitions or payment webhook confirmation (`AFTER_COMMIT`) |
| `RIDER_ASSIGNED` | Immediately after a rider accepts a dispatch offer (`AFTER_COMMIT`) |
| `LOCATION_UPDATED` | Whenever the assigned rider posts a GPS ping to `/api/riders/{id}/location` |

- **Heartbeats**: Server sends SSE comment frames (`:ping`) every 20 seconds to keep proxies/load balancers open.
- **ETA model**: Before `PICKED_UP`, Haversine distance from rider to restaurant at 25 km/h plus a 180s pickup buffer. After `PICKED_UP`, Haversine distance from rider to drop-off at 25 km/h. `DELIVERED` returns `eta_seconds: 0`, `distance_km: 0.0`.
- **Stream closure**: Automatically closes after emitting a terminal status (`DELIVERED` or `CANCELLED`).

### 4. Grounded AI Order Support (`POST /api/support/ask`)

Accessible to authenticated `CUSTOMER`, `RESTAURANT`, `RIDER` (assigned or offered), and `ADMIN` actors.

**Request:**
```json
{
  "order_id": "8c5d9e2a-...",
  "question": "Where is my order and why is it delayed?"
}
```

**Internal grounding tools (`SupportToolService`):**
1. `get_order_details` — real status, payment state, items, drop-off, timestamps (`created_at`, `paid_at`, `updated_at`)
2. `get_dispatch_offers` — full offer history and counts (`pending`, `accepted`, `rejected`, `expired`)
3. `get_rider_details_and_location` — assigned rider profile, capacity, Redis online status, and GPS coordinates
4. `get_live_eta` — Haversine ETA & distance from `EtaCalculator`

- When `OPENAI_API_KEY` is configured, `OpenAiSupportClient` runs an OpenAI tool-calling loop (`mode: "openai_tool_calling"`, default model `gpt-4o-mini`, strictly scoped to the validated `order_id`).
- When `OPENAI_API_KEY` is blank or the OpenAI API is unavailable, `SupportService` automatically returns a deterministic tool-grounded answer (`mode: "deterministic_fallback"`).
- Every response includes a deterministic ops `delay_reason` classification computed from real DB/Redis state:
  - `ON_TRACK`
  - `PREP_DELAY`
  - `NO_RIDER_AVAILABLE`
  - `RIDER_OFFER_TIMEOUT`
  - `TRANSIT_DELAY`

---

## Configuration

Set these environment variables (or place them in a local `.env` file loaded via `spring.config.import: optional:file:.env[.properties]`):

| Variable | Required | Default | Description |
| --- | --- | --- | --- |
| `DB_URL` | Yes | — | PostgreSQL JDBC URL (e.g. `jdbc:postgresql://<host>/neondb?sslmode=require`) |
| `DB_USER` | Yes | — | PostgreSQL username |
| `DB_PASS` | Yes | — | PostgreSQL password |
| `REDIS_URL` | Yes | — | Redis URL (`redis://` or `rediss://`) |
| `JWT_SECRET` | Yes | — | HMAC secret for signing JWTs (min 32 chars) |
| `WEBHOOK_SECRET` | No | `whsec_aiopen_r2_test` | HMAC-SHA256 secret for `POST /api/payments/webhook` |
| `EVAL_ENABLED` | No | `true` | Enables `POST /api/eval/actors` |
| `OPENAI_API_KEY` | No | *(blank)* | Enables OpenAI tool-calling on `POST /api/support/ask` (falls back deterministically when blank) |
| `PORT` | No | `8080` | HTTP server port |
| `DDL_AUTO` | No | `update` | Hibernate schema management mode |

Optional tuning properties in `application.yml`: `DISPATCH_OFFER_TTL_SECONDS` (30), `DISPATCH_SEARCH_RADIUS_KM` (50.0), `RIDER_ONLINE_TTL_SECONDS` (60), `TRACKING_AVG_SPEED_KMH` (25.0), `TRACKING_PICKUP_BUFFER_SECONDS` (180), `app.openai.model` (`gpt-4o-mini`).

---

## Local Run Instructions

### Prerequisites
- Java 21 (JDK)
- Maven 3.9+ (or use `./mvnw` / `mvnw.cmd`)
- PostgreSQL & Redis instances configured in `.env`
- Python 3.9+ (optional, for the zero-dependency load simulator)

### Compile & Run
```bash
mvn clean test-compile
mvn spring-boot:run
```

Interactive OpenAPI / Swagger UI is served at:
- `http://localhost:8080/docs`
- `http://localhost:8080/v3/api-docs`

### Run Concurrency & Timeout Integration Tests (G1)
```bash
mvn test -Dtest=DispatchConcurrencyTest
```

`DispatchConcurrencyTest` verifies against real PostgreSQL pessimistic locks:
1. 5 riders concurrently accepting offers for the same order -> strictly 1 `200`, 4 `409`.
2. 1 rider (`capacity=1`) concurrently accepting offers for 5 orders -> strictly 1 `200`, 4 `409`.
3. Late offer acceptance after the 30-second timeout -> rejected with `409` (`OFFER_EXPIRED`), and `expireTimedOutOffers()` transitions it to `EXPIRED` (`OFFER_NOT_PENDING`).

### Run Concurrency Load Simulator (G2)
Uses only the Python standard library (zero `pip install` needed):

```bash
python simulator/load_test.py --url http://localhost:8080
```

Defaults: 100 moving riders (pinging GPS every 5s, capacity 2), 10 restaurants, 20 customers, and 300 orders paced over 120 seconds with HMAC-SHA256 webhooks signed with `whsec_aiopen_r2_test`. Verifies zero double assignments and zero capacity overflows against server ground truth and exits `0` on pass.

---

## Cloud Deployment (Docker)

The multi-stage `Dockerfile` compiles the project with **Maven + Eclipse Temurin 21 JDK** and ships a minimal **Eclipse Temurin 21 JRE Alpine** runtime image running as a non-root user. It honors the `PORT` environment variable (`-Dserver.port=${PORT:-8080}`) and sets `-Djava.net.preferIPv4Stack=true`.

### Build & Run Locally with Docker
```bash
docker build -t tomato-live-backend .

docker run --rm -p 8080:8080 \
  --env-file .env \
  -e PORT=8080 \
  tomato-live-backend
```

### Deploy to Cloud Platforms (Render / Cloud Run / Railway / Fly.io)
1. Point the service to the repository root `Dockerfile`.
2. Configure the required environment variables (`DB_URL`, `DB_USER`, `DB_PASS`, `REDIS_URL`, `JWT_SECRET`, and optionally `WEBHOOK_SECRET`, `EVAL_ENABLED`, `OPENAI_API_KEY`).
3. The platform injects `PORT`; the container entrypoint binds automatically to `-Dserver.port=${PORT:-8080}`.

---

## Test Logins & Actor Seeding

No static passwords are stored. Generate test `CUSTOMER`, `RESTAURANT`, and `RIDER` actors with valid JWT tokens via `POST /api/eval/actors` (`EVAL_ENABLED=true`):

```bash
curl -X POST https://onrender.com \
  -H "Content-Type: application/json" \
  -d '{"riders":2,"restaurants":1,"customers":1,"near":{"lat":17.3850,"lng":78.4867},"rider_capacity":2}'
```

- **Live Swagger UI:** `https://onrender.com`
- **Webhook Secret (Test Mode):** `whsec_aiopen_r2_test`
- **Env Template:** Copy `.env.example` to `.env` for local execution (no secrets are stored in Git history).

---

## Feature Status

| ID | Requirement | Status | Implementation |
| --- | --- | --- | --- |
| **M1** | JWT Auth, Roles & Uniform Error Format | Complete | `SecurityConfig`, `JwtAuthenticationFilter`, `GlobalExceptionHandler` |
| **M2** | Order State Machine & Idempotent Creation | Complete | `OrderService` (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` + `CANCELLED`) |
| **M3** | Redis GEO Location Store & 60s Offline TTL | Complete | `RiderLocationService` (`riders:geo`, `rider:online:{id}` 60s TTL) |
| **M4** | Async Dispatch Queue, 30s Timeout & Locks | Complete | `DispatchWorker`, `DispatchService` (`Order -> Actor -> DeliveryOffer` `FOR UPDATE` locks) |
| **M5** | Live SSE Tracking & Dynamic Haversine ETA | Complete | `TrackingController` (`GET /api/orders/{id}/track`, `SseEmitter`) |
| **M6** | Signed Payment Webhook & Replay Guard | Complete | `PaymentWebhookController` (`HMAC-SHA256`, 5-min window, `payment_events` dedup) |
| **M7** | Grounded AI Support & Delay Classification | Complete | `SupportService` (4 live tool calls + deterministic ops delay classifier) |
| **G1** | Multi-Threaded Dispatch Race Tests | Complete | `DispatchConcurrencyTest` (JUnit 5 concurrent accept & timeout tests) |
| **G2** | 100-Rider / 300-Order Concurrency Simulator | Complete | `simulator/load_test.py` (stdlib Python load & invariant verifier) |

---

## AI Usage Log

- **Tools Used:** Google Antigravity IDE (Gemini) for modular Spring Boot scaffolding, test generation, and documentation structuring.
- **How AI Was Used:**
  1. Scaffolded the Spring Boot 3.4.5 package structure (`actor`, `order`, `payment`, `dispatch`, `tracking`, `support`, `eval`).
  2. Generated JUnit 5 concurrency race tests (`DispatchConcurrencyTest`) and the zero-dependency Python load simulator (`simulator/load_test.py`).
  3. Assisted with cloud deployment configuration (Neon JDBC SSL parameters, Upstash `rediss://` TLS config, and GCS Maven Central mirror caching in `Dockerfile`).
- **Human Verification:** Manually reviewed and verified all state machine transitions, canonical `SELECT FOR UPDATE` lock ordering, HMAC-SHA256 webhook signature verification, Redis TTL rules, and end-to-end live smoke tests on Render.

