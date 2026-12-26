"""Loopback A/B/C contract fixtures for the D profile. Never use live credentials."""

import hmac
import json
import re
import secrets
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

from channel_book import ChannelBook, ChannelConflict


class DemoState:
    def __init__(self, channel_db=None):
        self.secret = secrets.token_urlsafe(32)
        self.password = secrets.token_urlsafe(16)
        self.tokens = {role: secrets.token_urlsafe(24) for role in ("PASSENGER", "DRIVER", "ADMIN")}
        self.identities = {self.tokens[role]: {"id": i, "role": role} for i, role in enumerate(self.tokens, 1)}
        self.orders = {}
        self.events = {}
        self.deliveries = {}
        self.channel = ChannelBook(channel_db) if channel_db else None
        self.payout_result = "SUCCESS"
        self.drop_payout_ack = False
        self.drop_ack = False
        self.offline = False
        self.lock = threading.RLock()

    def add_order(self, quote, order_id=None):
        with self.lock:
            order_id = order_id or max(self.orders, default=0) + 1
            self.orders[order_id] = dict(
                id=order_id,
                passengerId=1,
                driverId=2,
                status="PAYMENT_REQUESTED",
                quoteId=quote,
                cityCode="XIAN",
            )
            return order_id

    def accept_event(self, event):
        with self.lock:
            if self.offline:
                return 503, {"message": "fixture receiver offline"}
            key = event.get("eventId")
            kind = event.get("eventType")
            if (
                not key
                or not event.get("paymentId")
                or not event.get("orderId")
                or not isinstance(event.get("amountFen"), int)
                or event["amountFen"] <= 0
                or kind not in ("PAYMENT_SUCCEEDED", "REFUND_SUCCEEDED")
                or (kind == "REFUND_SUCCEEDED" and not event.get("refundId"))
            ):
                return 400, {"message": "invalid funding event"}
            order = self.orders.get(event["orderId"])
            if not order:
                return 404, {}
            self.deliveries[key] = self.deliveries.get(key, 0) + 1
            if key in self.events and self.events[key] != event:
                return 409, {"message": "event ID reused with a different payload"}
            if key not in self.events:
                self.events[key] = event
                if kind == "PAYMENT_SUCCEEDED":
                    order["status"] = "PAID"
                # Keep fulfillment and refunds independent: a delayed payment cannot erase a refund.
                # Refund IDs, like payment IDs, refer to facts even if delivered out of order.
                if kind == "REFUND_SUCCEEDED":
                    order.setdefault("refunds", {})[event["refundId"]] = event["amountFen"]
            if self.drop_ack:
                self.drop_ack = False
                return 503, {"message": "fixture committed event but acknowledgement was lost"}
            return 200, {"acknowledged": True}


class JsonHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # demo credentials never enter request logs

    def send_json(self, status, value):
        payload = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


class Fixture(JsonHandler):
    def handle_request(self):
        state = self.server.state
        if not hmac.compare_digest(self.headers.get("X-Internal-Token", ""), state.secret):
            return self.send_json(403, {})
        path = urlsplit(self.path).path
        user = state.identities.get(self.headers.get("Authorization", "").removeprefix("Bearer "))
        length = int(self.headers.get("Content-Length", 0))
        if length > 65536 or length < 0:
            return self.send_json(413, {})
        body = json.loads(self.rfile.read(length)) if length else {}
        if path == "/internal/identity":
            return self.send_json(200 if user else 401, user or {})
        if path == "/internal/reauth" and self.command == "POST":
            valid = user is not None and hmac.compare_digest(body.get("password", ""), state.password)
            return self.send_json(200 if valid else 403, {"verified": valid})
        if path.startswith("/internal/routes/"):
            route_id = path.rsplit("/", 1)[1]
            if route_id != "demo-route":
                return self.send_json(404, {})
            return self.send_json(
                200,
                dict(routeId=route_id, cityCode="XIAN", distanceMeters=5000, durationSeconds=600),
            )
        match = re.fullmatch(r"/internal/orders/(\d+)(/measurement)?", path)
        if match:
            order = state.orders.get(int(match[1]))
            if not order:
                return self.send_json(404, {})
            if match[2]:
                return self.send_json(
                    200,
                    dict(
                        routeId="demo-route",
                        cityCode="XIAN",
                        distanceMeters=7000,
                        durationSeconds=1200,
                        measurementRef="measured-" + match[1],
                    ),
                )
            return self.send_json(200, order)
        if path == "/internal/cities/XIAN/occupancy":
            with state.lock:
                count = sum(o["status"] != "PAID" for o in state.orders.values())
            return self.send_json(200, {"orders": count, "drivers": 0, "vehicles": 0})
        channel = re.fullmatch(r"/internal/channel/(payments|refunds)/([a-zA-Z0-9_-]{1,36})", path)
        if channel and self.command == "GET":
            kind = "PAYMENT" if channel[1] == "payments" else "REFUND"
            result = state.channel.lookup(kind, channel[2]) if state.channel else {"status": "UNKNOWN"}
            return self.send_json(200, result)
        payout = re.fullmatch(r"/internal/channel/withdrawals/([a-zA-Z0-9_-]{1,36})", path)
        if payout and self.command == "PUT":
            if not isinstance(body, dict) or body.get("withdrawalId") != payout[1]:
                return self.send_json(400, {})
            if not state.channel:
                return self.send_json(503, {})
            try:
                result = state.channel.payout(body, state.payout_result)
            except ChannelConflict:
                return self.send_json(409, {})
            except ValueError:
                return self.send_json(400, {})
            with state.lock:
                if state.drop_payout_ack:
                    state.drop_payout_ack = False
                    return self.send_json(503, {})
            return self.send_json(
                200,
                dict(
                    withdrawalId=payout[1],
                    ownerId=body["ownerId"],
                    amountFen=body["amountFen"],
                    status=result,
                ),
            )
        if path == "/internal/events" and self.command == "POST":
            return self.send_json(*state.accept_event(body))
        return self.send_json(HTTPStatus.NOT_FOUND, {})

    do_GET = do_POST = do_PUT = handle_request


def serve(handler, port=0):
    server = ThreadingHTTPServer(("127.0.0.1", port), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server
