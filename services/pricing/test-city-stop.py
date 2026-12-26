"""Measure city-stop contention with real JVMs, HTTP and a disposable MySQL 8 server."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
import hmac
import json
import os
from pathlib import Path
import sys
import tempfile
import threading
import time
from unittest.mock import patch
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener

SERVICE = Path(__file__).resolve().parent
sys.path.insert(0, str(SERVICE.parents[1] / "deploy/d-services"))
from demo_peer import Fixture
from run import Stack

CITIES = "/api/pricing/cities"
QUOTES = "/api/pricing/quotes"
HTTP = build_opener(ProxyHandler({}))


@dataclass
class Occupancy:
    delay: float = 0
    orders: int = 0
    entered: threading.Event = field(default_factory=threading.Event)
    replied: threading.Event = field(default_factory=threading.Event)
    release: threading.Event = field(default_factory=threading.Event)


class CityFixture(Fixture):
    def do_GET(self):
        if not hmac.compare_digest(self.headers.get("X-Internal-Token", ""), self.server.state.secret):
            return self.send_json(403, {})
        if self.path == "/internal/routes/shanghai":
            return self.send_json(
                200,
                dict(routeId="shanghai", cityCode="SH", distanceMeters=5000, durationSeconds=600),
            )
        if self.path == "/internal/cities/XIAN/occupancy":
            probe = self.server.occupancy
            probe.entered.set()
            probe.release.wait(probe.delay)
            probe.replied.set()
            try:
                self.send_json(200, dict(orders=probe.orders, vehicles=0, drivers=0))
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                pass  # Timeout and killed-JVM scenarios intentionally close this socket.
            return
        super().do_GET()


@dataclass
class Reply:
    status: int
    body: object
    ms: int

    def expect(self, status):
        assert self.status == status, f"Expected HTTP {status}, got {self.status}: {self.body}"
        return self


def call(worker, role, path, body=None, method=None):
    headers = {"Content-Type": "application/json"}
    if role == "INTERNAL":
        headers["X-Internal-Token"] = worker.state.secret
    else:
        headers["Authorization"] = "Bearer " + worker.state.tokens[role]
    data = None if body is None else json.dumps(body).encode()
    req = Request(f"http://127.0.0.1:{worker.ports['pricing']}{path}", data, headers, method=method)
    start = time.monotonic()
    try:
        response = HTTP.open(req, timeout=10)
    except HTTPError as error:
        response = error
    with response:
        payload = response.read()
        return Reply(
            response.status,
            json.loads(payload) if payload else None,
            round((time.monotonic() - start) * 1000),
        )


def city(worker, enabled, code="XIAN"):
    return call(worker, "ADMIN", CITIES, dict(code=code, name=code, enabled=enabled))


def quote(worker, code):
    return call(
        worker,
        "PASSENGER",
        QUOTES,
        dict(
            cityCode=code,
            vehicleType="STANDARD",
            routeId="demo-route" if code == "XIAN" else "shanghai",
        ),
    )


def seed(worker):
    for code in ("XIAN", "SH"):
        city(worker, True, code).expect(200)
        call(
            worker,
            "ADMIN",
            "/api/pricing/rules",
            dict(
                cityCode=code,
                vehicleType="STANDARD",
                baseFen=1000,
                includedMeters=3000,
                perKmFen=200,
                perMinuteFen=10,
            ),
        ).expect(200)
        quote(worker, code).expect(200)


def check_status(worker, expected):
    cities = call(worker, "ADMIN", CITIES).expect(200).body
    xian = next(c for c in cities if c["code"] == "XIAN")
    assert xian["status"] == expected and xian["enabled"] == (expected == "ENABLED"), xian
    visible = call(worker, "PASSENGER", CITIES).expect(200).body
    assert {c["code"] for c in visible} == ({"SH", "XIAN"} if expected == "ENABLED" else {"SH"})


def contention(worker, baseline):
    if not baseline:
        quote_id = quote(worker, "XIAN").expect(200).body["id"]
        binding = f"/internal/quotes/{quote_id}/bindings/101"
    probe = worker.peer.occupancy = Occupancy(delay=2, orders=1)
    with ThreadPoolExecutor(3) as pool:
        stop = pool.submit(city, worker, False)
        assert probe.entered.wait(8), "Stop did not reach the occupancy fixture"
        local = pool.submit(quote, worker, "XIAN")
        other = pool.submit(quote, worker, "SH")
        sh = other.result().expect(200)
        assert not probe.replied.is_set(), "Other-city quote did not finish while occupancy was in flight"
        xian = local.result().expect(200 if baseline else 409)
        assert probe.replied.is_set() == baseline, "Unexpected ordering of same-city quote and occupancy response"
        if not baseline:
            check_status(worker, "CHECKING")
            city(worker, False).expect(409)
            city(worker, True).expect(409)
            call(worker, "INTERNAL", binding, method="PUT").expect(409)
            assert not probe.replied.is_set(), "Concurrent edits or binding waited for occupancy"
        stopped = stop.result().expect(409)  # The occupancy reply reported an active order.
    if not baseline:
        check_status(worker, "ENABLED")
        call(worker, "INTERNAL", binding, method="PUT").expect(200)
        worker.peer.occupancy = Occupancy()
        city(worker, False).expect(409)
        assert not worker.peer.occupancy.entered.is_set(), "An existing reservation should block the check"
        call(worker, "INTERNAL", binding + "?aborted=true", method="DELETE").expect(200)
    return dict(
        occupancyDelayMs=2000,
        stopHttp=stopped.status,
        stopMs=stopped.ms,
        sameCityHttp=xian.status,
        sameCityMs=xian.ms,
        otherCityHttp=sh.status,
        otherCityMs=sh.ms,
    )


def late_response(worker):
    # Expire the first lease before the HTTP timeout, then deliver its successful response
    # while another check owns the city. Only the disposable lab database is modified.
    with ThreadPoolExecutor(2) as pool:
        old = worker.peer.occupancy = Occupancy(delay=5)
        first = pool.submit(city, worker, False)
        assert old.entered.wait(8)
        worker.lab.cli(
            "UPDATE pricing_city_stop_check SET expires_at=NOW(3)-INTERVAL 1 SECOND WHERE city_code='XIAN'",
            database="pricing",
        )
        current = worker.peer.occupancy = Occupancy(delay=5, orders=1)
        second = pool.submit(city, worker, False)
        assert current.entered.wait(8), "New stop did not acquire the expired lease"
        old.release.set()
        first.result().expect(409)
        check_status(worker, "CHECKING")
        current.release.set()
        second.result().expect(409)
    check_status(worker, "ENABLED")


def recovery(worker, jar):
    worker.peer.occupancy = Occupancy(delay=4)
    city(worker, False).expect(503)
    check_status(worker, "ENABLED")
    with ThreadPoolExecutor(1) as pool:
        probe = worker.peer.occupancy = Occupancy(delay=5)
        stop = pool.submit(city, worker, False)
        assert probe.entered.wait(8)
        check_status(worker, "CHECKING")
        worker.processes["pricing"].kill()
        worker.stop("pricing")
        probe.release.set()
        try:
            stop.result()
        except (ConnectionError, URLError):
            pass
        else:
            raise AssertionError("Stopped JVM unexpectedly returned a response")
    worker.start("pricing", jar=jar)
    deadline = time.monotonic() + 7
    while quote(worker, "XIAN").status == 409:
        assert time.monotonic() < deadline, "City remained blocked after lease expiry"
        time.sleep(0.2)
    check_status(worker, "ENABLED")
    quote(worker, "XIAN").expect(200)
    worker.peer.occupancy = Occupancy()
    city(worker, False).expect(200)
    check_status(worker, "DISABLED")
    quote(worker, "XIAN").expect(409)


def verify(root, jar, baseline):
    worker = Stack(root, mysql=True)
    worker.peer.RequestHandlerClass = CityFixture
    try:
        worker.lab.start()
        with patch.dict(os.environ, D_CITY_STOP_LEASE_SECONDS="5"):
            worker.start("pricing", jar=jar)
        seed(worker)
        result = contention(worker, baseline)
        if not baseline:
            late_response(worker)
            recovery(worker, jar)
            result["checks"] = [
                "concurrent-edits",
                "binding",
                "occupied",
                "late-reply",
                "timeout",
                "restart",
                "unoccupied-stop",
            ]
        result["mysql"] = worker.lab.cli("SELECT VERSION()").stdout.decode().strip()
        print(json.dumps(result), flush=True)
        return result
    finally:
        worker.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline-jar", type=Path, help="Compare the pre-fix pricing JAR on a fresh database")
    parser.add_argument("--jar", type=Path, default=SERVICE / "target/pricing-service.jar")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="ride-city-stop-") as directory:
        verify(Path(directory), (args.baseline_jar or args.jar).resolve(), bool(args.baseline_jar))
