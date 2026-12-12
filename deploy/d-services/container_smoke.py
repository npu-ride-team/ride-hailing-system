"""Verify the gateway, Vue distribution, both container images, DNS and two databases."""
import json
import os
from urllib.request import urlopen
from run import request

base = "http://127.0.0.1:" + os.environ.get("D_WEB_PORT", "8090")
admin = os.environ["D_ADMIN_BEARER"]
passenger = os.environ["D_PASSENGER_BEARER"]
assert request(base, "/api/session", admin)["role"] == "ADMIN"
with urlopen(base, timeout=10) as reply:
    assert b'<div id="app"' in reply.read()
request(base, "/pricing/api/pricing/cities", admin, {"code":"XIAN","name":"西安","enabled":True})
request(base, "/pricing/api/pricing/rules", admin, dict(cityCode="XIAN",vehicleType="STANDARD",
        baseFen=1000, includedMeters=3000, perKmFen=200,perMinuteFen=10))
assert request(base, "/pricing/api/pricing/quotes",passenger,
               dict(cityCode="XIAN",vehicleType="STANDARD",routeId="demo-route"))["amountFen"] == 1500
assert request(base, "/payment/api/finance/wallet",passenger)["balanceFen"] == 0
print("Container smoke passed: web, session, quote, wallet, two schema owners.")
