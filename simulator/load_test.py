#!/usr/bin/env python3
"""
G2 Concurrency & Dispatch Load Simulator for Tomato Live Backend.

Uses ONLY the Python standard library (zero pip installs required).

Default scenario:
  - Spawns 100 moving riders (capacity=2), 10 restaurants, and 20 customers via POST /api/eval/actors
  - Each rider pings GPS location every 5 seconds and polls/accepts pending offers
  - Creates 300 orders over 120 seconds (2 minutes), signs payment.succeeded webhooks with
    HMAC-SHA256 using whsec_aiopen_r2_test, and marks orders READY
  - Advances accepted orders through PICKED_UP -> DELIVERED after a short transit delay
  - Verifies zero double assignments and zero rider capacity overflows
"""

import argparse
import concurrent.futures
import hashlib
import hmac
import json
import math
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid


TERMINAL_STATUSES = {"DELIVERED", "CANCELLED"}


def http_json(method, url, body_bytes=None, headers=None, timeout=20.0):
    req_headers = {"Accept": "application/json"}
    if headers:
        req_headers.update(headers)
    if body_bytes is not None and "Content-Type" not in req_headers:
        req_headers["Content-Type"] = "application/json"

    req = urllib.request.Request(url=url, data=body_bytes, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            parsed = json.loads(raw) if raw.strip() else None
            return resp.status, parsed
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw) if raw.strip() else None
        except json.JSONDecodeError:
            parsed = {"raw": raw}
        return exc.code, parsed
    except Exception as exc:  # noqa: BLE001
        return 0, {"error": str(exc)}


def sign_webhook(secret, raw_body, timestamp=None):
    ts = str(int(time.time()) if timestamp is None else int(timestamp))
    signing_input = ts.encode("utf-8") + b"." + raw_body
    digest = hmac.new(secret.encode("utf-8"), signing_input, hashlib.sha256).hexdigest()
    return f"t={ts},v1={digest}"


class SimulationMetrics:
    def __init__(self, rider_capacity):
        self.lock = threading.Lock()
        self.rider_capacity = rider_capacity
        self.orders_created = 0
        self.order_create_failures = 0
        self.webhooks_succeeded = 0
        self.webhook_failures = 0
        self.orders_ready = 0
        self.ready_failures = 0
        self.location_pings_ok = 0
        self.location_pings_failed = 0
        self.offer_polls_ok = 0
        self.offer_polls_failed = 0
        self.offers_accepted_200 = 0
        self.offers_conflict_409 = 0
        self.offers_accept_other = 0
        self.orders_picked_up = 0
        self.orders_delivered = 0
        self.order_winners = {}  # order_id -> list of (rider_id, offer_id)
        self.rider_active_orders = {}  # rider_id -> set of order_ids
        self.max_concurrent_load_seen = 0
        self.capacity_overflow_events = []
        self.double_assignment_events = []
        self.created_orders = {}  # order_id -> {"customer_token": ..., "rider_id": None}

    def record_order_created(self, order_id, customer_token):
        with self.lock:
            self.orders_created += 1
            self.created_orders[order_id] = {"customer_token": customer_token}

    def record_accept_200(self, order_id, rider_id, offer_id):
        with self.lock:
            self.offers_accepted_200 += 1
            winners = self.order_winners.setdefault(order_id, [])
            winners.append((rider_id, offer_id))
            if len(winners) > 1:
                self.double_assignment_events.append((order_id, list(winners)))

            active = self.rider_active_orders.setdefault(rider_id, set())
            active.add(order_id)
            if len(active) > self.max_concurrent_load_seen:
                self.max_concurrent_load_seen = len(active)
            if len(active) > self.rider_capacity:
                self.capacity_overflow_events.append((rider_id, len(active), self.rider_capacity))

    def record_order_delivered(self, order_id, rider_id):
        with self.lock:
            self.orders_delivered += 1
            active = self.rider_active_orders.get(rider_id)
            if active is not None:
                active.discard(order_id)


def run_rider_loop(
    rider,
    rider_index,
    base_url,
    center_lat,
    center_lng,
    ping_interval,
    complete_after,
    stop_event,
    metrics,
):
    rider_id = rider["id"]
    token = rider["token"]
    auth_headers = {"Authorization": f"Bearer {token}"}
    angle = (rider_index * 2.0 * math.pi) / 100.0
    radius = 0.004 + (rider_index % 10) * 0.0007
    assigned_jobs = {}  # order_id -> {"accepted_at": ts, "picked_up": bool}

    while not stop_event.is_set():
        now = time.time()
        # Move smoothly in a small loop around the restaurant cluster
        angle += 0.15
        lat = center_lat + radius * math.sin(angle)
        lng = center_lng + radius * math.cos(angle)

        loc_body = json.dumps({"lat": round(lat, 6), "lng": round(lng, 6)}, separators=(",", ":")).encode("utf-8")
        loc_status, _ = http_json(
            "POST",
            f"{base_url}/api/riders/{rider_id}/location",
            body_bytes=loc_body,
            headers=auth_headers,
            timeout=15.0,
        )
        with metrics.lock:
            if loc_status == 200:
                metrics.location_pings_ok += 1
            else:
                metrics.location_pings_failed += 1

        # Poll pending offers
        poll_status, poll_data = http_json(
            "GET",
            f"{base_url}/api/riders/{rider_id}/offers",
            headers=auth_headers,
            timeout=15.0,
        )
        if poll_status == 200 and isinstance(poll_data, dict):
            with metrics.lock:
                metrics.offer_polls_ok += 1
            for offer in poll_data.get("offers", []):
                offer_id = offer.get("offer_id")
                order_id = offer.get("order_id")
                if not offer_id or not order_id:
                    continue
                acc_status, _ = http_json(
                    "POST",
                    f"{base_url}/api/riders/{rider_id}/offers/{offer_id}/accept",
                    headers=auth_headers,
                    timeout=15.0,
                )
                if acc_status == 200:
                    metrics.record_accept_200(order_id, rider_id, offer_id)
                    assigned_jobs[order_id] = {"accepted_at": time.time(), "picked_up": False}
                elif acc_status == 409:
                    with metrics.lock:
                        metrics.offers_conflict_409 += 1
                else:
                    with metrics.lock:
                        metrics.offers_accept_other += 1
        else:
            with metrics.lock:
                metrics.offer_polls_failed += 1

        # Optionally advance assigned orders through PICKED_UP -> DELIVERED to cycle rider capacity
        if complete_after > 0:
            for order_id, job in list(assigned_jobs.items()):
                elapsed = now - job["accepted_at"]
                if not job["picked_up"] and elapsed >= complete_after * 0.4:
                    pick_body = json.dumps({"status": "PICKED_UP"}, separators=(",", ":")).encode("utf-8")
                    st, _ = http_json(
                        "POST",
                        f"{base_url}/api/orders/{order_id}/status",
                        body_bytes=pick_body,
                        headers=auth_headers,
                        timeout=15.0,
                    )
                    if st == 200:
                        job["picked_up"] = True
                        with metrics.lock:
                            metrics.orders_picked_up += 1
                elif job["picked_up"] and elapsed >= complete_after:
                    deliv_body = json.dumps({"status": "DELIVERED"}, separators=(",", ":")).encode("utf-8")
                    st, _ = http_json(
                        "POST",
                        f"{base_url}/api/orders/{order_id}/status",
                        body_bytes=deliv_body,
                        headers=auth_headers,
                        timeout=15.0,
                    )
                    if st == 200:
                        metrics.record_order_delivered(order_id, rider_id)
                        assigned_jobs.pop(order_id, None)

        stop_event.wait(ping_interval)


def submit_single_order(
    order_index,
    base_url,
    customer,
    restaurant,
    center_lat,
    center_lng,
    webhook_secret,
    metrics,
):
    cust_headers = {
        "Authorization": f"Bearer {customer['token']}",
        "Idempotency-Key": f"sim-order-{order_index}-{uuid.uuid4().hex[:12]}",
    }
    dropoff_lat = round(center_lat + ((order_index % 11) - 5) * 0.002, 6)
    dropoff_lng = round(center_lng + (((order_index // 11) % 11) - 5) * 0.002, 6)
    amount = 150.00 + (order_index % 5) * 25.00

    order_payload = {
        "restaurant_id": restaurant["id"],
        "items": [{"name": "Masala Dosa", "quantity": 1, "unit_price": amount}],
        "delivery_address": f"Sim Lane #{order_index}",
        "dropoff_lat": dropoff_lat,
        "dropoff_lng": dropoff_lng,
    }
    order_bytes = json.dumps(order_payload, separators=(",", ":")).encode("utf-8")
    status, data = http_json(
        "POST",
        f"{base_url}/api/orders",
        body_bytes=order_bytes,
        headers=cust_headers,
        timeout=20.0,
    )
    if status != 201 or not isinstance(data, dict) or not data.get("id"):
        with metrics.lock:
            metrics.order_create_failures += 1
        return

    order_id = data["id"]
    metrics.record_order_created(order_id, customer["token"])

    # Send signed payment.succeeded webhook
    webhook_payload = {
        "id": f"evt_sim_{order_index}_{uuid.uuid4().hex[:10]}",
        "type": "payment.succeeded",
        "data": {"order_id": order_id, "amount": amount},
    }
    webhook_bytes = json.dumps(webhook_payload, separators=(",", ":")).encode("utf-8")
    sig_header = sign_webhook(webhook_secret, webhook_bytes)
    wh_status, _ = http_json(
        "POST",
        f"{base_url}/api/payments/webhook",
        body_bytes=webhook_bytes,
        headers={"X-Signature": sig_header},
        timeout=20.0,
    )
    if wh_status == 200:
        with metrics.lock:
            metrics.webhooks_succeeded += 1
    else:
        with metrics.lock:
            metrics.webhook_failures += 1
        return

    # Transition order to READY (triggers background Redis dispatch queue)
    ready_bytes = json.dumps({"status": "READY"}, separators=(",", ":")).encode("utf-8")
    ready_status, _ = http_json(
        "POST",
        f"{base_url}/api/orders/{order_id}/status",
        body_bytes=ready_bytes,
        headers={"Authorization": f"Bearer {restaurant['token']}"},
        timeout=20.0,
    )
    if ready_status == 200:
        with metrics.lock:
            metrics.orders_ready += 1
    else:
        with metrics.lock:
            metrics.ready_failures += 1


def verify_server_invariants(base_url, metrics, rider_capacity):
    print("\nVerifying ground-truth order state from server...")
    orders_snapshot = list(metrics.created_orders.items())
    server_double_mismatches = []
    server_active_by_rider = {}
    status_counts = {}
    fetch_failures = 0

    def fetch_order(item):
        order_id, meta = item
        return order_id, http_json(
            "GET",
            f"{base_url}/api/orders/{order_id}",
            headers={"Authorization": f"Bearer {meta['customer_token']}"},
            timeout=20.0,
        )

    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
        for order_id, (st, data) in pool.map(fetch_order, orders_snapshot):
            if st != 200 or not isinstance(data, dict):
                fetch_failures += 1
                continue
            order_status = data.get("status", "UNKNOWN")
            status_counts[order_status] = status_counts.get(order_status, 0) + 1
            server_rider = data.get("rider_id")

            # Verify winning accept matches server-assigned rider_id
            winners = metrics.order_winners.get(order_id, [])
            if len(winners) > 1:
                server_double_mismatches.append((order_id, f"multiple_200_accepts={winners}"))
            elif len(winners) == 1 and server_rider and winners[0][0] != server_rider:
                server_double_mismatches.append(
                    (order_id, f"winner={winners[0][0]} vs server_rider={server_rider}")
                )

            if server_rider and order_status not in TERMINAL_STATUSES:
                server_active_by_rider.setdefault(server_rider, []).append(order_id)

    server_capacity_overflows = [
        (rider_id, len(oids), rider_capacity)
        for rider_id, oids in server_active_by_rider.items()
        if len(oids) > rider_capacity
    ]

    return {
        "status_counts": status_counts,
        "fetch_failures": fetch_failures,
        "server_double_mismatches": server_double_mismatches,
        "server_capacity_overflows": server_capacity_overflows,
    }


def main():
    parser = argparse.ArgumentParser(description="Tomato Live G2 Concurrency Load Simulator (stdlib only)")
    parser.add_argument("--url", default="http://localhost:8080", help="Target backend base URL")
    parser.add_argument("--riders", type=int, default=100, help="Number of moving riders (default: 100)")
    parser.add_argument("--orders", type=int, default=300, help="Total orders to submit (default: 300)")
    parser.add_argument("--duration", type=float, default=120.0, help="Order pacing window in seconds (default: 120)")
    parser.add_argument("--ping-interval", type=float, default=5.0, help="Rider GPS ping interval in seconds (default: 5)")
    parser.add_argument("--complete-after", type=float, default=15.0, help="Seconds after accept to deliver (0 disables)")
    parser.add_argument("--rider-capacity", type=int, default=2, help="Per-rider max concurrent active orders (default: 2)")
    parser.add_argument("--restaurants", type=int, default=10, help="Number of restaurants (default: 10)")
    parser.add_argument("--customers", type=int, default=20, help="Number of customers (default: 20)")
    parser.add_argument("--center-lat", type=float, default=12.9716, help="Cluster center latitude")
    parser.add_argument("--center-lng", type=float, default=77.5946, help="Cluster center longitude")
    parser.add_argument("--webhook-secret", default="whsec_aiopen_r2_test", help="HMAC webhook signing secret")
    parser.add_argument("--drain-seconds", type=float, default=15.0, help="Extra seconds after pacing ends for dispatch drain")
    args = parser.parse_args()

    base_url = args.url.rstrip("/")
    print(f"Starting load test against {base_url}")
    print(
        f"Config: riders={args.riders}, orders={args.orders}, duration={args.duration}s, "
        f"ping_interval={args.ping_interval}s, rider_capacity={args.rider_capacity}"
    )

    seed_payload = {
        "riders": args.riders,
        "restaurants": args.restaurants,
        "customers": args.customers,
        "near": {"lat": args.center_lat, "lng": args.center_lng},
        "rider_capacity": args.rider_capacity,
    }
    seed_bytes = json.dumps(seed_payload, separators=(",", ":")).encode("utf-8")
    status, seeded = http_json("POST", f"{base_url}/api/eval/actors", body_bytes=seed_bytes, timeout=60.0)
    if status != 200 or not isinstance(seeded, dict):
        print(f"ERROR: Failed to seed actors via POST /api/eval/actors (HTTP {status}): {seeded}")
        sys.exit(2)

    riders = seeded.get("riders", [])
    restaurants = seeded.get("restaurants", [])
    customers = seeded.get("customers", [])
    if len(riders) < args.riders or not restaurants or not customers:
        print(
            f"ERROR: Incomplete seed response: riders={len(riders)}, "
            f"restaurants={len(restaurants)}, customers={len(customers)}"
        )
        sys.exit(2)

    print(f"Seeded {len(riders)} riders, {len(restaurants)} restaurants, {len(customers)} customers.")

    metrics = SimulationMetrics(args.rider_capacity)
    stop_event = threading.Event()

    rider_pool = concurrent.futures.ThreadPoolExecutor(max_workers=max(1, len(riders)))
    rider_futures = [
        rider_pool.submit(
            run_rider_loop,
            rider,
            idx,
            base_url,
            args.center_lat,
            args.center_lng,
            args.ping_interval,
            args.complete_after,
            stop_event,
            metrics,
        )
        for idx, rider in enumerate(riders)
    ]

    order_pool = concurrent.futures.ThreadPoolExecutor(max_workers=20)
    order_futures = []
    start_time = time.time()
    interval = args.duration / max(1, args.orders)

    print(f"Submitting {args.orders} orders over {args.duration:.1f}s (~{1.0 / interval if interval > 0 else 0:.2f} orders/s)...")
    try:
        for i in range(args.orders):
            target_time = start_time + i * interval
            sleep_for = target_time - time.time()
            if sleep_for > 0:
                time.sleep(sleep_for)
            customer = customers[i % len(customers)]
            restaurant = restaurants[i % len(restaurants)]
            order_futures.append(
                order_pool.submit(
                    submit_single_order,
                    i,
                    base_url,
                    customer,
                    restaurant,
                    args.center_lat,
                    args.center_lng,
                    args.webhook_secret,
                    metrics,
                )
            )
            if (i + 1) % 50 == 0 or (i + 1) == args.orders:
                elapsed = time.time() - start_time
                print(
                    f"  Progress: {i + 1}/{args.orders} orders queued ({elapsed:.1f}s) | "
                    f"ready={metrics.orders_ready} accepted={metrics.offers_accepted_200} "
                    f"conflicts_409={metrics.offers_conflict_409} delivered={metrics.orders_delivered}"
                )

        for fut in order_futures:
            fut.result()

        if args.drain_seconds > 0:
            print(f"Order submission complete. Draining dispatch/riders for {args.drain_seconds:.1f}s...")
            time.sleep(args.drain_seconds)
    finally:
        stop_event.set()
        order_pool.shutdown(wait=True)
        for fut in rider_futures:
            fut.result()
        rider_pool.shutdown(wait=True)

    verification = verify_server_invariants(base_url, metrics, args.rider_capacity)

    total_double = len(metrics.double_assignment_events) + len(verification["server_double_mismatches"])
    total_capacity_overflows = len(metrics.capacity_overflow_events) + len(verification["server_capacity_overflows"])

    print("\n================ LOAD TEST SUMMARY ================")
    print(f"Elapsed time               : {time.time() - start_time:.1f}s")
    print(f"Orders created / failed    : {metrics.orders_created} / {metrics.order_create_failures}")
    print(f"Webhooks ok / failed       : {metrics.webhooks_succeeded} / {metrics.webhook_failures}")
    print(f"Orders READY / failed      : {metrics.orders_ready} / {metrics.ready_failures}")
    print(f"Rider pings ok / failed    : {metrics.location_pings_ok} / {metrics.location_pings_failed}")
    print(f"Offer polls ok / failed    : {metrics.offer_polls_ok} / {metrics.offer_polls_failed}")
    print(f"Offer accepts 200 / 409    : {metrics.offers_accepted_200} / {metrics.offers_conflict_409} (other={metrics.offers_accept_other})")
    print(f"Orders picked up / deliv.  : {metrics.orders_picked_up} / {metrics.orders_delivered}")
    print(f"Max concurrent load/rider  : {metrics.max_concurrent_load_seen} (capacity={args.rider_capacity})")
    print(f"Server order status counts : {verification['status_counts']} (fetch_failures={verification['fetch_failures']})")
    print(f"Double assignments         : {total_double}")
    print(f"Capacity overflows         : {total_capacity_overflows}")
    print("===================================================")

    if total_double > 0:
        print("FAIL: Double assignment detected:", metrics.double_assignment_events, verification["server_double_mismatches"])
    if total_capacity_overflows > 0:
        print("FAIL: Capacity overflow detected:", metrics.capacity_overflow_events, verification["server_capacity_overflows"])

    if total_double == 0 and total_capacity_overflows == 0:
        print("PASS: Zero double assignments and zero capacity overflows verified.")
        sys.exit(0)
    sys.exit(1)


if __name__ == "__main__":
    main()
