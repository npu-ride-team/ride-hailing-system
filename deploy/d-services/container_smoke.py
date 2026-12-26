"""Verify the gateway, Vue distribution, both container images, DNS and two databases."""

import json
import os
import secrets
import sys
from urllib.request import Request, urlopen
from api_client import request
from trace_probe import verify_export

base = "http://127.0.0.1:" + os.environ.get("D_WEB_PORT", "8090")
traced = sys.argv[1:] == ["--trace"]
if traced:
    base = "http://web"
admin = os.environ["D_ADMIN_BEARER"]
passenger = os.environ["D_PASSENGER_BEARER"]
assert request(base, "/api/session", admin)["role"] == "ADMIN"
with urlopen(base, timeout=10) as reply:
    assert b'<div id="app"' in reply.read()
city_path = "/pricing/api/pricing/cities"
xian = {"code": "XIAN", "name": "西安", "enabled": True}
request(base, city_path, admin, xian)
if traced:
    # The private fixture has no orders yet. Exercise the MySQL stop and reopen path.
    request(base, city_path, admin, dict(xian, enabled=False))
    assert request(base, city_path, admin)[0]["status"] == "DISABLED"
    assert not request(base, city_path, passenger)
    request(base, city_path, admin, xian)
    assert request(base, city_path, passenger)[0]["status"] == "ENABLED"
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
quote = request(
    base,
    "/pricing/api/pricing/quotes",
    passenger,
    dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route"),
)
assert quote["amountFen"] == 1500
assert request(base, "/payment/api/finance/wallet", passenger)["balanceFen"] == 0
print("Container smoke passed: web, session, quote, wallet, two schema owners.")

if traced:
    internal = os.environ["D_INTERNAL_TOKEN"]
    bind = Request(
        "http://127.0.0.1:8099/fixture/orders",
        data=quote["id"].encode("ascii"),
        headers={"X-Internal-Token": internal},
    )
    with urlopen(bind, timeout=5) as response:
        order = json.load(response)["id"]
    bill = request(base, f"/pricing/api/pricing/orders/{order}/bill", admin, method="POST")
    assert bill["amountFen"] == 2000
    trace_id = secrets.token_hex(16)
    payload = dict(requestKey="smoke-" + quote["id"], channel="ALIPAY", outcome="SUCCESS")
    path = f"/payment/api/finance/orders/{order}/payments"
    paid = request(base, path, passenger, payload, traceparent=f"00-{trace_id}-{secrets.token_hex(8)}-01")
    assert paid["amountFen"] == 2000 and paid["status"] == "SUCCESS"
    assert request(base, path, passenger, payload)["id"] == paid["id"]
    finance = "/payment/api/finance"
    reference = "?referenceId=" + paid["id"]
    postings = request(base, finance + "/journal" + reference, admin)
    assert len(postings) == 1 and postings[0]["amountFen"] == 2000
    assert len(request(base, finance + "/audit" + reference, admin)) == 1
    assert request(base, finance + "/reconciliation/items", admin) == []
    print("Verified one posting, one audit record and clean item reconciliation after payment retry.")
    verify_export("http://jaeger:16686", trace_id, (internal, admin, passenger))
