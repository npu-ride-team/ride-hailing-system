"""Consumer checks against only the A/B/C HTTP fixture. Extra response fields are allowed."""

import json
import sys
import unittest
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from demo_peer import DemoState, Fixture, serve


def check(role, data, /, **required):
    for key, kind in required.items():
        if type(data.get(key)) is not kind:
            raise ValueError(f"{role}.{key}: expected {kind.__name__}")
        if kind is int and data[key] <= 0:
            raise ValueError(f"{role}.{key}: must be positive")
        if kind is str and not data[key].strip():
            raise ValueError(f"{role}.{key}: empty")
    return data


def order(data):
    check("A", data, id=int, passengerId=int, driverId=int, quoteId=str, status=str)
    if data["status"] != "PAYMENT_REQUESTED":
        raise ValueError("A.status: unexpected payable state")


def identity(data):
    check("B", data, id=int, role=str)
    if data["role"] not in ("PASSENGER", "DRIVER", "ADMIN"):
        raise ValueError("B.role: unknown identity")


def route(data):
    return check("C", data, cityCode=str, routeId=str, distanceMeters=int, durationSeconds=int)


class Contracts(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = serve(Fixture)
        cls.state = cls.server.state = DemoState()
        cls.state.add_order("quote-1", 41)

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def query(self, path, bearer="", token=None, body=None):
        headers = {
            "X-Internal-Token": self.state.secret if token is None else token,
            "Authorization": "Bearer " + bearer,
            "Content-Type": "application/json",
        }
        url = f"http://127.0.0.1:{self.server.server_port}/internal/" + path
        req = Request(url, None if body is None else json.dumps(body).encode(), headers)
        with build_opener(ProxyHandler({})).open(req, timeout=15) as reply:
            return json.load(reply)

    def test_a_payable_order_and_compatible_extension(self):
        data = self.query("orders/41")
        order(dict(data, optionalDisplayLabel="x"))
        self.assertEqual((data["id"], data["quoteId"]), (41, "quote-1"))
        for changed in (dict(data, driverId=None), dict(data, status="FINISHED")):
            with self.assertRaisesRegex(ValueError, "A[.]"):
                order(changed)

    def test_b_identity_drift_and_auth(self):
        for role, bearer in self.state.tokens.items():
            data = self.query("identity", bearer)
            identity(data)
            self.assertEqual(role, data["role"])
            with self.assertRaisesRegex(ValueError, "B[.]"):
                identity(dict(data, id=True))
        for token, status in ((None, 401), ("invalid", 403)):
            with self.assertRaises(HTTPError) as failure:
                self.query("identity", token=token)
            self.assertEqual(failure.exception.code, status)

    def test_c_meter_second_contract_and_measurement(self):
        initial = self.query("routes/demo-route")
        final = self.query("orders/41/measurement")
        route(initial)
        route(final)
        check("C", final, measurementRef=str)
        self.assertEqual(initial["routeId"], final["routeId"])
        self.assertEqual((initial["distanceMeters"], final["durationSeconds"]), (5000, 1200))
        renamed = dict(initial)
        renamed["distanceKm"] = renamed.pop("distanceMeters") / 1000
        for changed in (
            renamed,
            dict(initial, durationSeconds=0),
            dict(initial, distanceMeters="5000"),
        ):
            with self.assertRaisesRegex(ValueError, "C[.]"):
                route(changed)

    def test_a_receiver_ack_and_idempotent_delivery(self):
        self.state.add_order("quote-2", 42)
        data = dict(
            eventId="event-1",
            orderId=42,
            paymentId="payment-1",
            amountFen=2000,
            eventType="PAYMENT_SUCCEEDED",
            occurredAt="2026-12-13T00:00:00Z",
        )
        for _ in range(2):
            result = self.query("events", body=data)
            self.assertIs(result.get("acknowledged"), True)
        self.assertEqual(self.state.orders[42]["status"], "PAID")
        self.assertEqual(len(self.state.events), 1)
        with self.assertRaises(HTTPError) as failure:
            self.query("events", body=dict(data, amountFen=999))
        self.assertEqual(failure.exception.code, 409)


if __name__ == "__main__":
    unittest.main()
