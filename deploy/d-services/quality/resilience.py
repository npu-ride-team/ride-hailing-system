"""Local-only D lab. Empty private databases per run, no real orders or payment channels."""

import argparse
from contextlib import ExitStack, closing
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time
from unittest.mock import patch
from urllib.error import HTTPError

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from demo_peer import Fixture
from run import Stack
from verify import F, P, ready_order, wait_until


class Containers:
    """One ephemeral MySQL per JVM. Never use an existing application schema."""

    def __init__(self):
        self.resources = ExitStack()
        self.databases = {}

    @staticmethod
    def container(name, password):
        from testcontainers.community.mysql import MySqlContainer

        container = MySqlContainer(
            "mysql:8.0.44",
            username=name,
            password=password,
            root_password=secrets.token_hex(24),
            dbname=name,
        )
        # Testcontainers' with_bind_ports accepts port numbers only. Use Docker SDK's
        # (host_ip, auto_assign_port) form to avoid publishing the database on the LAN.
        container.ports[str(container.port)] = ("127.0.0.1", None)
        return container

    def start(self):
        for name in ("pricing", "payment"):
            password = secrets.token_hex(24)
            container = self.container(name, password)
            self.resources.enter_context(container)
            if container.get_container_host_ip() not in ("127.0.0.1", "localhost"):
                raise RuntimeError("Use a local Docker Engine")
            self.databases[name] = dict(
                host="127.0.0.1",
                port=int(container.get_exposed_port(3306)),
                user=name,
                password=password,
                database=name,
            )

    def env(self, service, suffix=""):
        if suffix:
            raise ValueError("This lab uses new databases")
        config = self.databases[service]
        url = f"jdbc:mysql://127.0.0.1:{config['port']}/{service}"
        return dict(
            DB_URL=url + "?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true",
            DB_USER=service,
            DB_PASSWORD=config["password"],
        )

    def sql(self, service, statement):
        import pymysql

        with (
            pymysql.connect(**self.databases[service], autocommit=True) as db,
            db.cursor() as cursor,
        ):
            cursor.execute(statement)
            return str(cursor.fetchone()[0]) if cursor.description else ""

    def close(self):
        self.resources.close()


def sql(stack, service, statement):
    if isinstance(stack.lab, Containers):
        return stack.lab.sql(service, statement)
    return stack.lab.cli(statement, database=service).stdout.decode().strip()


class SlowRoute(Fixture):
    def do_GET(self):
        if self.path == "/internal/routes/delay":
            # Route read timeout is 2.5 seconds. The order and identity paths remain healthy.
            time.sleep(3.5)
            try:
                self.send_json(
                    200,
                    dict(routeId="delay", cityCode="XIAN", distanceMeters=5000, durationSeconds=600),
                )
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                pass
        else:
            super().do_GET()


def quote(stack, route="demo-route"):
    return stack.call("PASSENGER", P + "/quotes", dict(cityCode="XIAN", vehicleType="STANDARD", routeId=route))


def expect_failure(status, action):
    try:
        action()
    except ValueError as exc:
        if isinstance(exc.__cause__, HTTPError) and exc.__cause__.code == status:
            return
        raise
    raise AssertionError(f"Expected HTTP {status}")


def check_books(stack):
    assert not stack.call("ADMIN", F + "/reconciliation")
    assert not stack.call("ADMIN", F + "/reconciliation/items")


def faults(stack):
    # Only mutate the disposable schemas before any other scenario.
    assert sql(stack, "pricing", "SELECT COUNT(*) FROM pricing_quote") == "0"
    expect_failure(503, lambda: quote(stack, "delay"))
    assert sql(stack, "pricing", "SELECT COUNT(*) FROM pricing_quote") == "0"
    order = ready_order(stack, quote(stack))
    print("Route delay: 503, zero persisted quotes, normal route recovered.", flush=True)

    def pay():
        return stack.call(
            "PASSENGER",
            f"{F}/orders/{order}/payments",
            dict(channel="ALIPAY", outcome="SUCCESS", requestKey="recovered-payment"),
        )

    # Fail inside the real income transaction, after earlier writes, then remove the test constraint.
    sql(
        stack,
        "payment",
        "ALTER TABLE fund_journal ADD CONSTRAINT test_reject_income CHECK (kind <> 'INCOME')",
    )
    try:
        expect_failure(500, pay)
        for table in ("entries", "payments", "fund_journal", "fund_events", "fund_audit"):
            assert sql(stack, "payment", f"SELECT COUNT(*) FROM {table}") == "0", table
        assert stack.call("DRIVER", F + "/wallet")["balanceFen"] == 0
    finally:
        sql(stack, "payment", "ALTER TABLE fund_journal DROP CHECK test_reject_income")
    print(
        "MySQL rejected a posting: payment, wallet, journal, audit and outbox rolled back.",
        flush=True,
    )

    stack.state.offline = True
    payment = pay()
    assert payment["amountFen"] == 2000 and payment["status"] == "SUCCESS"
    assert stack.state.orders[order]["status"] != "PAID"
    process = stack.processes["payment"]
    process.kill()
    process.wait(timeout=15)
    stack.stop("payment")
    expect_failure(503, lambda: stack.call("DRIVER", F + "/wallet"))
    stack.state.offline = False
    stack.start("payment")
    wait_until(lambda: stack.state.orders[order]["status"] == "PAID", "Outbox did not resume")
    assert pay()["id"] == payment["id"]
    assert len(stack.state.events) == 1
    assert stack.call("DRIVER", F + "/wallet")["balanceFen"] == 2000
    assert sql(stack, "payment", "SELECT COUNT(*) FROM fund_journal WHERE kind='INCOME'") == "1"
    check_books(stack)
    print(
        "JVM killed before acknowledgement: recovered 1 event, 1 income, 2000 fen, no differences.",
        flush=True,
    )


def load(stack, exe, vus, count):
    # Prepare unique, billable orders so the three API measurements exclude fixture preparation.
    orders = [ready_order(stack, quote(stack)) for _ in range(count)]
    before = stack.call("DRIVER", F + "/wallet")
    stack.call(
        "DRIVER",
        F + "/account",
        dict(accountLabel="demo", password=stack.state.password),
        method="PUT",
    )
    session = dict(
        url=stack.base,
        orders=orders,
        vus=vus,
        passenger=stack.state.tokens["PASSENGER"],
        driver=stack.state.tokens["DRIVER"],
        password=stack.state.password,
    )
    allowed = {"SYSTEMROOT", "TEMP", "TMP", "TMPDIR", "HOME", "PATH", "USERPROFILE"}
    env = {key: value for key, value in os.environ.items() if key.upper() in allowed}
    subprocess.run(
        [
            exe,
            "run",
            "--quiet",
            "--no-usage-report",
            "--include-system-env-vars",
            "--address",
            "",
            str(HERE / "load.js"),
        ],
        env=dict(env, D_PERF_SESSION=json.dumps(session)),
        check=True,
        timeout=210,
    )
    wait_until(lambda: all(stack.state.orders[o]["status"] == "PAID" for o in orders), "Unsent results")
    balance = stack.call("DRIVER", F + "/wallet")
    assert balance["balanceFen"] == before["balanceFen"] + 1500 * count
    assert balance["withdrawalFrozenFen"] == before["withdrawalFrozenFen"] + 500 * count
    assert sql(stack, "payment", "SELECT COUNT(*) FROM withdrawals") == str(count)
    check_books(stack)
    print(f"k6 verified {count} orders, +{1500 * count} fen available, +{500 * count} fen frozen, no differences.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", choices=["containers", "native"], default="containers")
    parser.add_argument("--scenario", choices=["all", "faults", "load"], default="all")
    parser.add_argument("--k6", default="k6")
    parser.add_argument("--vus", type=int, default=4)
    parser.add_argument("--iterations", type=int, default=24)
    args = parser.parse_args()
    if not 1 <= args.vus <= min(args.iterations, 32) or args.iterations > 500:
        parser.error("Use 1–32 VUs and at least one iteration per VU (500 max)")
    if not __debug__:
        parser.error("Assertions are required")
    with tempfile.TemporaryDirectory(prefix="ride-d-resilience-") as folder:
        # Both Python loopback servers otherwise inherit a backlog of five on Python 3.12.
        # Accept the entire VU burst plus internal calls without changing the service limits.
        with patch.object(ThreadingHTTPServer, "request_queue_size", max(64, args.vus * 4)):
            fixture = Stack(folder, mysql=args.database == "native")
        with closing(fixture) as stack:
            if args.database == "containers":
                stack.lab = Containers()
            stack.peer.RequestHandlerClass = SlowRoute
            stack.lab.start()
            for service in ("pricing", "payment"):
                print(
                    args.database,
                    service,
                    "MySQL",
                    sql(stack, service, "SELECT VERSION()"),
                    flush=True,
                )
            stack.start_both()
            stack.seed()
            if args.scenario in ("all", "faults"):
                faults(stack)
            if args.scenario in ("all", "load"):
                load(stack, args.k6, args.vus, args.iterations)


if __name__ == "__main__":
    main()
