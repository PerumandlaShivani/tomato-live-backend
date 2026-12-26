# Tomato Live — System Architecture & Trade-offs

## 1. High-Level Architecture Diagram

```text
+-------------------+       +-------------------+       +-------------------+
|   Customer App    |       |  Restaurant App   |       |     Rider App     |
+---------+---------+       +---------+---------+       +---------+---------+

          |                           |                           |
          | POST /api/orders          | POST /api/orders/         | POST /api/riders/
          | (Idempotency-Key)         |   :id/status (READY)      |   :id/location (5s)
          v                           v                           v
+---------------------------------------------------------------------------+
|                     Spring Boot 3 API Gateway (Java 21)                   |
|  - Stateless JWT Auth & Role Guards (CUSTOMER, RESTAURANT, RIDER, ADMIN)  |
|  - HMAC-SHA256 Payment Webhook Verifier (POST /api/payments/webhook)      |
|  - Grounded AI Support Tool Executor (POST /api/support/ask)              |
+-----+-------------------------------+-------------------------------+-----+

      |                               |                               |
      | Pessimistic Locks             | RPUSH / LPOP                  | GEOADD + EX 60s
      | (SELECT FOR UPDATE)           | dispatch:queue                | riders:geo
      v                               v                               v
+-------------------+       +-------------------+       +-------------------+
|    PostgreSQL     |       |  Async Dispatch   |       |    Redis Store    |
|   (Neon Cloud)    |<------+      Worker       +------>|  (Upstash TLS)    |
| - actors          |       | - Polls queue     |       | - riders:geo      |
| - orders          |       | - 30s offer TTL   |       | - rider:online:id |
| - order_items     |       | - Timeout sweep   |       | - dispatch:queue  |
| - delivery_offers |       +---------+---------+       | - idempotency     |
| - payment_events  |                 |                 +-------------------+
+-------------------+                 | Status / GPS Events
                                      v
                        +---------------------------+
                        |  SSE Realtime Gateway     |
                        |  GET /api/orders/:id/track|
                        |  - Dynamic Haversine ETA  |
                        +---------------------------+
```

---

## 2. Data Model

### PostgreSQL Relational Tables
* **`actors`**: Stores `id` (UUID), `role` (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), `display_name`, `capacity` (max concurrent orders for riders), `active_order_count`, and home/restaurant coordinates (`lat`, `lng`).
* **`orders`**: Stores `id` (UUID), `customer_id`, `restaurant_id`, `rider_id` (nullable until accepted), `status` (`PLACED`, `ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`), `total`, `delivery_address`, `dropoff_lat`, `dropoff_lng`, `idempotency_key` (unique), `created_at`, `paid_at`, and `updated_at`.
* **`order_items`**: Stores line items (`id`, `order_id`, `name`, `quantity`, `unit_price`).
* **`delivery_offers`**: Stores `id` (UUID), `order_id`, `rider_id`, `status` (`PENDING`, `ACCEPTED`, `REJECTED`, `EXPIRED`), `created_at`, and `expires_at` (`created_at + 30s`).
* **`payment_events`**: Stores `event_id` (unique primary key for webhook idempotency), `order_id`, `amount`, and `processed_at`.

### Redis In-Memory Structures
* **`riders:geo` (Sorted Set / GEO)**: Stores live `(lng, lat)` coordinates for active riders.
* **`rider:online:{riderId}` (String with 60s TTL)**: Refreshed on every 5-second location ping (`SET ... EX 60`). Expiry automatically marks silent riders offline.
* **`dispatch:queue` (List)**: Asynchronous queue decoupling `READY` order transitions from rider matching.
* **`idempotency:{key}` (String with TTL)**: Caches serialized `201 Created` order responses for duplicate `Idempotency-Key` headers.

---

## 3. Core Engineering Trade-offs & Concurrency Guarantees

### 1. Preventing Double Assignment & Capacity Overflow
* **Decision:** PostgreSQL row-level pessimistic locking (`SELECT ... FOR UPDATE`) inside a single ACID transaction when accepting offers (`POST /api/riders/:id/offers/:offerId/accept`), rather than optimistic locking (`@Version`).
* **Trade-off:** Under burst contention (100 riders competing for 300 orders), optimistic locking triggers high retry failures. Acquiring locks in a strict canonical order (**`Order → Rider → DeliveryOffer`**) eliminates deadlocks and guarantees that once one rider wins the lock, competing threads immediately receive `409 Conflict`.

### 2. Handling Late Offer Acceptance (> 30 Seconds)
* **Decision:** Dual enforcement via write-time expiration validation plus a 2-second scheduled sweep.
* **Trade-off:** Even if the background scheduler has not yet flipped a stale offer to `EXPIRED`, the accept endpoint checks `now.isAfter(offer.getExpiresAt())` first and rejects late requests with `409 Conflict`. The background worker marks timed-out offers `EXPIRED` and re-queues the `READY` order to the next nearest online rider (excluding riders who already timed out on that order).

### 3. Scaling High-Frequency GPS Location Writes (50,000 Orders/Day)
* **Decision:** Write-heavy 5-second rider GPS pings (`POST /api/riders/:id/location`) hit Redis in memory (`GEOADD` + `EX 60`) with zero relational database writes per ping.
* **Trade-off:** Avoids PostgreSQL row-lock contention and WAL write amplification across thousands of concurrent riders while enabling sub-millisecond radius queries (`GEOSEARCH`) during dispatch.

### 4. Server-Sent Events (SSE) vs. WebSockets
* **Decision:** `GET /api/orders/:id/track` uses HTTP `text/event-stream` (SSE) with 20-second keep-alive heartbeats.
* **Trade-off:** Customer live tracking is unidirectional (server-to-client). SSE works natively over standard HTTP/TLS proxies and load balancers without sticky-session overhead while streaming real-time status changes and Haversine ETAs.
