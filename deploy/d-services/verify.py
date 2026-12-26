"""Real MySQL + two JVMs + loopback contract fixtures. All databases are disposable."""

import argparse
import concurrent.futures
import json
import math
from pathlib import Path
import statistics
import tempfile
import time

from run import Stack
from backup import digest

P = "/pricing/api/pricing"
F = "/payment/api/finance"


def wait_until(check, detail):
    for _ in range(150):
        if check():
            return
        time.sleep(0.25)
    raise AssertionError(detail)


def ready_order(stack, quote):
    order = stack.state.add_order(quote["id"])
    bill = stack.call("DRIVER", f"{P}/orders/{order}/bill", method="POST")
    assert (bill["baseFen"], bill["distanceFen"], bill["timeFen"], bill["amountFen"]) == (
        1000,
        800,
        200,
        2000,
    )
    return order


def measure(inputs, fn, workers=4):
    def timed(arg):
        begin = time.perf_counter()
        result = fn(arg)
        return (time.perf_counter() - begin) * 1000, result

    begin = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(workers) as pool:
        samples = list(pool.map(timed, inputs))
    wall = time.perf_counter() - begin
    durations = sorted(ms for ms, _ in samples)
    report = dict(
        samples=len(samples),
        concurrency=workers,
        errors=0,
        requestsPerSecond=round(len(samples) / wall, 1),
        medianMs=round(statistics.median(durations), 1),
        p95Ms=round(durations[math.ceil(0.95 * len(samples)) - 1], 1),
    )
    return report, [result for _, result in samples]


def verify(stack, rollback, record):
    call = stack.call
    stack.lab.start()
    stack.start_both()
    stack.seed()
    db_version = stack.lab.cli("SELECT VERSION()").stdout.decode().strip()
    record("Isolated MySQL " + db_version + ", pricing and payment ready")
    quote_request = dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route")

    def quote(_):
        result = call("PASSENGER", P + "/quotes", quote_request)
        assert result["amountFen"] == 1500
        return result

    def pay(order):
        return call(
            "PASSENGER",
            f"{F}/orders/{order}/payments",
            dict(requestKey=f"payment-{order}", channel="ALIPAY", outcome="SUCCESS"),
        )

    order = ready_order(stack, quote(0))
    record("Order 1: 1,500 fen quoted; 2,000 fen billed (1,000 + 800 + 200)")
    stack.state.offline = True
    _, attempts = measure([order] * 4, pay)
    assert len({p["id"] for p in attempts}) == 1
    assert call("DRIVER", F + "/wallet")["balanceFen"] == 2000
    ops = lambda: call("ADMIN", F + "/operations")
    wait_until(lambda: any(e["attempts"] >= 1 for e in ops()["events"]), "outage was not observed")
    record("Recipient offline: four simultaneous payment submissions, one income, one pending notification")
    stack.stop("payment")
    stack.state.offline = False
    stack.state.drop_ack = True
    stack.start("payment")
    wait_until(lambda: ops()["sent"] == 1, "pending event did not recover")
    assert len(stack.state.events) == 1 and sum(stack.state.deliveries.values()) >= 2
    assert stack.state.orders[order]["status"] == "PAID"
    record("Payment restarted: acknowledgement lost once, redelivery observed, order PAID exactly once")
    password = stack.state.password
    refund = call(
        "ADMIN",
        f"{F}/orders/{order}/refunds",
        dict(requestKey="refund-1", amountFen=300, reason="演示部分退款", password=password),
    )
    assert refund["status"] == "PROCESSING"
    stack.state.offline = True
    call("ADMIN", f"{F}/refunds/{refund['id']}/resolve", dict(approved=True, password=password))
    assert call("DRIVER", F + "/wallet")["balanceFen"] == 1700
    assert not call("ADMIN", F + "/reconciliation")
    record("Partial refund 300 fen: driver balance and ledger 1,700 fen")
    # Stop both writers, restore to separate schemas, retain the original databases.
    for s in stack.ports:
        stack.stop(s)
    start = time.perf_counter()
    digests = stack.lab.backup_restore()
    stack.start_both("_restored")
    assert ops()["pending"] == 1
    assert call("PASSENGER", f"{P}/orders/{order}/bill")["amountFen"] == 2000
    assert call("ADMIN", f"{F}/orders/{order}/refunds")[0]["status"] == "SUCCESS"
    assert call("DRIVER", F + "/wallet")["balanceFen"] == 1700
    assert len(call("ADMIN", F + "/journal?referenceId=" + refund["id"])) == 2
    assert len(call("ADMIN", F + "/audit?referenceId=" + refund["id"])) == 2
    assert not call("ADMIN", F + "/reconciliation/items")
    restore_seconds = round(time.perf_counter() - start, 2)
    record(f"Independent restore in {restore_seconds}s: bill, refund, balance and pending event recovered")
    stack.state.offline = False
    wait_until(lambda: ops()["sent"] == 2, "restored refund not delivered")
    if rollback:
        for s in stack.ports:
            stack.stop(s)
        stack.start_both("_restored", rollback)
        assert call("DRIVER", F + "/wallet")["balanceFen"] == 1700
        assert call("PASSENGER", f"{P}/orders/{order}/bill")["amountFen"] == 2000
        for s in stack.ports:
            stack.stop(s)
        stack.start_both("_restored")
        assert not call("ADMIN", F + "/reconciliation")
        record("Previous service binaries read restored data; current binaries resumed")
    quote_perf, quotes = measure(range(16), quote)
    orders = [ready_order(stack, q) for q in quotes]
    payment_perf, payments = measure(orders, pay)
    assert len({p["id"] for p in payments}) == len(orders)
    assert call("DRIVER", F + "/wallet")["balanceFen"] == 1700 + 2000 * len(orders)
    assert not call("ADMIN", F + "/reconciliation")
    assert not call("ADMIN", F + "/reconciliation/items")
    record("Concurrent pricing and payment sample completed with zero balance differences")
    artifacts = {s: digest(stack.root / (s + "-active.jar")) for s in stack.ports}
    previous = {s: digest(rollback / (s + "-service.jar")) for s in stack.ports} if rollback else {}
    return dict(
        databaseVersion=db_version,
        quotedFen=1500,
        billedFen=2000,
        refundFen=300,
        restoredBalanceFen=1700,
        backupSha256=digests,
        restoreSeconds=restore_seconds,
        rollbackTested=bool(rollback),
        artifactsSha256=artifacts,
        previousArtifactsSha256=previous,
        quote=quote_perf,
        payment=payment_perf,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous-jars", type=Path, help="directory containing BOTH previous packaged jars")
    parser.add_argument("--jars", type=Path, help="directory containing both current release jars")
    parser.add_argument("--evidence", type=Path, help="new directory for report.json and terminal replay")
    args = parser.parse_args()
    if args.previous_jars:
        args.previous_jars = args.previous_jars.resolve()
    started = time.perf_counter()
    events = []

    def record(line):
        events.append([round(time.perf_counter() - started, 3), "o", line + "\r\n"])
        print(line, flush=True)

    with tempfile.TemporaryDirectory(prefix="ride-d-verify-") as directory:
        stack = Stack(directory, mysql=True)
        stack.jar_dir = args.jars.resolve() if args.jars else None
        try:
            report = verify(stack, args.previous_jars, record)
        finally:
            stack.close()
    print(json.dumps(report, indent=2))
    if args.evidence:
        args.evidence.mkdir(parents=True, exist_ok=False)
        (args.evidence / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        lines = [dict(version=2, width=110, height=24, title="D module fault and recovery")] + events
        (args.evidence / "recovery.cast").write_text(
            "".join(json.dumps(line) + "\n" for line in lines), encoding="utf-8"
        )


if __name__ == "__main__":
    main()
