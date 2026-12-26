"""Exercise the real external scheduler boundary on two payment JVMs sharing disposable MySQL 8."""

import concurrent.futures
import json
import os
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from mysql_lab import HIDDEN
from run import Stack


def invoke(worker, job, expected=200):
    url = "http://127.0.0.1:{}/internal/jobs/{}".format(worker.ports["payment"], job)
    req = Request(url, b"{}", {"Content-Type": "application/json", "X-Internal-Token": worker.state.secret})
    try:
        with build_opener(ProxyHandler({})).open(req, timeout=80) as response:
            assert response.status == expected, response.status
            return json.load(response)["executed"]
    except HTTPError as exc:
        if exc.code != expected:
            raise
        return None


def lock_owner(lab, name):
    result = lab.cli(f"SELECT COALESCE(IS_USED_LOCK('{name}'),0)")
    return int(result.stdout)


def await_owner(lab, name, pending):
    for _ in range(60):
        owner = lock_owner(lab, name)
        if owner:
            return owner
        if pending is not None and pending.done():
            raise AssertionError(f"Job finished outside the expected lock: {pending.result()}")
        time.sleep(0.1)
    raise AssertionError("Could not observe named lock " + name)


@contextmanager
def pause_delivery(lab):
    # A separate, private SQL session blocks the first worker's SELECT after it acquires the job lock.
    # A second lock signals readiness so this test does not depend on a sleep or a tight network race.
    args = [
        "mysql",
        "--no-defaults",
        "--protocol=TCP",
        "-h127.0.0.1",
        f"-P{lab.port}",
        "-uroot",
        "--batch",
        "--unbuffered",
        "payment",
    ]
    with subprocess.Popen(
        args,
        env=dict(os.environ, MYSQL_PWD=lab.password),
        stdin=subprocess.PIPE,
        stdout=subprocess.DEVNULL,
        creationflags=HIDDEN,
    ) as barrier:
        try:
            barrier.stdin.write(b"LOCK TABLES fund_events WRITE; SELECT GET_LOCK('d-lock-barrier',0);\n")
            barrier.stdin.flush()
            await_owner(lab, "d-lock-barrier", None)
            yield
        finally:
            # Closing the client session releases both table and marker locks.
            barrier.stdin.close()
            try:
                barrier.wait(timeout=10)
            except subprocess.TimeoutExpired:
                barrier.terminate()
                barrier.wait(timeout=5)
            assert barrier.returncode == 0, "The test barrier did not shut down normally"


def verify(directory):
    workers = []
    try:
        for name in ("first", "second"):
            root = Path(directory) / name
            root.mkdir()
            worker = Stack(root, mysql=name == "first")
            worker.state.add_order("quote", 42)
            workers.append(worker)
        first, second = workers
        lab = first.lab
        lab.start()
        second.lab = lab
        with patch.dict(
            os.environ,
            FUNDS_EXTERNAL_JOBS="true",
            FUNDS_CHANNEL_POLL="true",
            JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC",
        ):
            for worker in workers:
                worker.start("payment")

        # Match LabJobs' unsigned Java String.hashCode for the disposable schema.
        schema_hash = 0
        for c in "payment":
            schema_hash = (31 * schema_hash + ord(c)) & 0xFFFFFFFF
        name = f"ride-d-{schema_hash}-retry"
        lab.cli(
            """INSERT INTO fund_events
                (event_id,event_type,order_id,payment_id,amount_fen,created_at,state,next_attempt)
                VALUES ('lock-probe','PAYMENT_SUCCEEDED',42,'lab-payment',2000,
                        CURRENT_TIMESTAMP(3),'READY',CURRENT_TIMESTAMP(3))""",
            database="payment",
        )

        with concurrent.futures.ThreadPoolExecutor(1) as pool:
            with pause_delivery(lab):
                running = pool.submit(invoke, first, "retry")
                owner = await_owner(lab, name, running)
                assert invoke(second, "retry") is False
                assert lock_owner(lab, name) == owner and not running.done()
                assert invoke(second, "followup") is True  # Different task remains available.
            assert running.result(timeout=30) is True
        assert lock_owner(lab, name) == 0
        assert first.state.deliveries == {"lock-probe": 1} and not second.state.deliveries
        assert invoke(second, "retry") is True

        # Fault injection on this test server only. Unhide the table even if the endpoint misbehaves.
        lab.cli("RENAME TABLE fund_events TO hidden_events", database="payment")
        try:
            invoke(first, "retry", expected=500)
            assert lock_owner(lab, name) == 0
        finally:
            lab.cli("RENAME TABLE hidden_events TO fund_events", database="payment")
        assert invoke(second, "retry") is True
        assert invoke(second, "reconcile") is True
        assert first.state.deliveries == {"lock-probe": 1} and not second.state.deliveries
        assert (
            lab.cli("SELECT state FROM fund_events WHERE event_id='lock-probe'", database="payment").stdout.strip()
            == b"SENT"
        )
        version = lab.cli("SELECT VERSION()").stdout.decode().strip()
        print(
            f"MySQL {version}, two JVMs: one delivery, competing retry skipped, separate followup allowed, "
            "job lock released after success and injected SQL failure, second replica recovered."
        )
    finally:
        for worker in reversed(workers):
            if worker is not workers[0]:
                worker.lab = None
            worker.close()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="d-job-lock-") as directory:
        verify(directory)
