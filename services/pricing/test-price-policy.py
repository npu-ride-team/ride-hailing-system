"""Use a temporary MySQL, a real pricing JVM and the local identity/order/route fixtures."""

from datetime import datetime, timedelta, timezone
from pathlib import Path
import sys
import tempfile

SERVICE = Path(__file__).resolve().parent
sys.path.insert(0, str(SERVICE.parents[1] / "deploy/d-services"))
from run import Stack

P = "/pricing/api/pricing"


def verify(stack):
    stack.seed()
    now = datetime.now(timezone(timedelta(hours=8)))
    rate = dict(
        cityCode="XIAN",
        vehicleType="STANDARD",
        baseFen=1100,
        includedMeters=3000,
        perKmFen=200,
        perMinuteFen=10,
    )
    calendar = dict(
        nightStart=(now.hour - 1) % 24,
        nightEnd=(now.hour + 2) % 24,
        nightFen=200,
        holidayDates=[str(now.date()), str(now.date() + timedelta(days=1))],
        holidayFen=300,
    )
    draft = dict(rate=rate, schedule=calendar, effectiveAt=None)
    route = dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route")
    path = P + "/policies"
    compare = stack.call(
        "ADMIN",
        path + "/simulate",
        dict(candidate=draft, at=now.isoformat(), distanceMeters=5000, durationSeconds=600),
    )
    assert compare["changeFen"] == 600 and compare["proposed"]["amountFen"] == 2100
    item = stack.call("ADMIN", path, draft)
    change = path + "/" + item["id"] + "/"
    assert stack.call("ADMIN", change + "APPROVE", method="POST")["state"] == "APPROVED"
    assert stack.call("PASSENGER", P + "/quotes", route)["amountFen"] == 1500
    assert stack.call("ADMIN", change + "PUBLISH", method="POST")["ruleVersion"] == 2
    quote = stack.call("PASSENGER", P + "/quotes", route)
    assert (quote["nightFen"], quote["holidayFen"], quote["amountFen"]) == (200, 300, 2100)
    order = stack.state.add_order(quote["id"])
    assert stack.call("ADMIN", change + "WITHDRAW", method="POST")["state"] == "WITHDRAWN"
    assert stack.call("PASSENGER", P + "/quotes", route)["amountFen"] == 1500
    bill = stack.call("DRIVER", f"{P}/orders/{order}/bill", method="POST")
    assert (bill["nightFen"], bill["holidayFen"], bill["amountFen"], bill["ruleVersion"]) == (
        200,
        300,
        2600,
        2,
    )
    print("MySQL: projected 1500 -> 2100 fen, quote matched. After withdrawal, new quote 1500, original bill 2600.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="pricing-policy-") as directory:
        stack = Stack(directory, mysql=True)
        try:
            stack.lab.start()
            stack.start("pricing", jar=Path(sys.argv[1]) if len(sys.argv) > 1 else None)
            verify(stack)
        finally:
            stack.close()
