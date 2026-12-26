"""Run via docker compose exec -T peer python -B distributed/smoke_lab.py on a fresh D lab."""

import json
import os
import sys
import time
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from api_client import request


def internal(path, payload=None):
    req = Request(
        "http://127.0.0.1:8099" + path,
        data=payload,
        headers={"X-Internal-Token": os.environ["D_INTERNAL_TOKEN"]},
    )
    with urlopen(req, timeout=5) as response:
        return json.load(response)


def eventually(check):
    for _ in range(90):
        if check():
            return
        time.sleep(1)
    raise TimeoutError("Lab state did not converge")


def verify():
    base = "http://web"
    admin = os.environ["D_ADMIN_BEARER"]
    passenger = os.environ["D_PASSENGER_BEARER"]
    request(base, "/pricing/api/pricing/cities", admin, dict(code="XIAN", name="西安", enabled=True))
    request(
        base,
        "/pricing/api/pricing/rules",
        admin,
        dict(
            cityCode="XIAN",
            vehicleType="STANDARD",
            baseFen=1000,
            includedMeters=3000,
            perKmFen=200,
            perMinuteFen=10,
        ),
    )
    args = dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route")
    quote = request(base, "/pricing/api/pricing/quotes", passenger, args)
    assert quote["amountFen"] == 1500
    order = internal("/fixture/orders", quote["id"].encode("ascii"))["id"]
    bill = request(base, f"/pricing/api/pricing/orders/{order}/bill", admin, method="POST")
    assert bill["amountFen"] == 2000
    path = f"/payment/api/finance/orders/{order}/payments"
    payload = dict(requestKey="lab-" + quote["id"], channel="ALIPAY", outcome="SUCCESS")
    paid = request(base, path, passenger, payload)
    assert request(base, path, passenger, payload)["id"] == paid["id"]
    assert len(request(base, path, passenger)) == 1
    eventually(lambda: internal(f"/internal/orders/{order}")["status"] == "PAID")
    print("XXL executor, broker, Inbox and order fixture acknowledged a 2000 fen payment.")

    # Use an isolated Nacos group. Clean up the temporary limit even on failure.
    config = "http://nacos:8848/nacos/v1/cs/configs"
    query = dict(dataId="d.window.limit", group="D_LAB")
    assert request("http://lab:8097", "/ready")["windowLimit"] == 30
    try:
        with urlopen(config, urlencode(dict(query, content="1")).encode(), timeout=5) as reply:
            assert reply.read().strip() == b"true"
        eventually(lambda: request("http://lab:8097", "/ready")["windowLimit"] == 1)
        time.sleep(11)
        request(base, "/pricing/api/pricing/quotes", passenger, args)
        try:
            request(base, "/pricing/api/pricing/quotes", passenger, args)
        except ValueError as failure:
            assert ": 429 " in str(failure)
        else:
            raise AssertionError("Redis window did not reject the second request")
    finally:
        with urlopen(Request(config + "?" + urlencode(query), method="DELETE"), timeout=5) as reply:
            assert reply.read().strip() == b"true"
    eventually(lambda: request("http://lab:8097", "/ready")["windowLimit"] == 30)
    print("Nacos updated the Redis limit, HTTP 429 observed, default restored.")


if __name__ == "__main__":
    verify()
