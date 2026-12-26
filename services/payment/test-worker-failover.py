"""Kill the JVM after its receiver commits but before ACK. A second JVM must redeliver the same event."""

import concurrent.futures
import os
import sys
import tempfile
import threading
import time
from pathlib import Path
from unittest.mock import patch

SERVICE = Path(__file__).resolve().parent
sys.path.insert(0, str(SERVICE.parents[1] / "deploy/d-services"))
from demo_peer import DemoState, Fixture
from run import Stack


class FailoverFixture(Fixture):
    def send_json(self, status, value):
        try:
            super().send_json(status, value)
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            if self.path != "/internal/events":
                raise
            # The just-killed worker has closed the socket before this ACK.


def verify(directory):
    stacks = []
    receiver = DemoState()
    receiver.add_order("test-quote", 42)
    received = []
    first_committed = threading.Event()
    victim = []

    def accept(worker, event):
        with receiver.lock:
            status, response = receiver.accept_event(event)
            if status == 200:
                received.append(worker)
                if len(received) == 1:
                    # The receiver has recorded the fact. Kill only the disposable child JVM
                    # that issued this call, while its HTTP handler is still waiting for ACK.
                    victim.append(worker.processes["payment"].pid)
                    worker.processes["payment"].kill()
                    worker.processes["payment"].wait(timeout=10)
                    first_committed.set()
            return status, response

    try:
        for name in ("first", "second"):
            worker_dir = Path(directory) / name
            worker_dir.mkdir()
            worker = Stack(worker_dir, mysql=(name == "first"))
            stacks.append(worker)
            worker.peer.RequestHandlerClass = FailoverFixture
            worker.state.accept_event = lambda event, owner=worker: accept(owner, event)

        first, second = stacks
        lab = first.lab
        lab.start()
        second.lab = lab
        # Both replicas migrate and poll the same real MySQL schema.
        with (
            patch.dict(os.environ, D_OUTBOX_LEASE_SECONDS="3"),
            concurrent.futures.ThreadPoolExecutor(2) as pool,
        ):
            for future in [pool.submit(worker.start, "payment") for worker in stacks]:
                future.result()
        # Legacy READY row: no lease column supplied. No business or account data is involved.
        lab.cli(
            """INSERT INTO fund_events
            (event_id,event_type,order_id,payment_id,amount_fen,created_at,state,next_attempt)
            VALUES ('queue-probe','PAYMENT_SUCCEEDED',42,'test-payment',2000,
                    CURRENT_TIMESTAMP(3),'READY',CURRENT_TIMESTAMP(3))""",
            database="payment",
        )
        if not first_committed.wait(12):
            raise AssertionError("The first worker did not reach its delivery boundary")
        for _ in range(75):
            status = (
                lab.cli("SELECT state FROM fund_events WHERE event_id='queue-probe'", database="payment")
                .stdout.decode()
                .strip()
            )
            if status == "SENT":
                break
            time.sleep(0.2)
        else:
            raise AssertionError("The surviving worker did not acknowledge the recovered lease")
        # More than one redelivery is legal if the receiver also times out under load.
        assert set(received) == set(stacks), (
            f"Receiver saw {len(received)} deliveries from {len(set(received))} workers"
        )
        assert receiver.deliveries == {"queue-probe": len(received)} and len(receiver.events) == 1
        assert receiver.orders[42]["status"] == "PAID"
        print(
            f"MySQL {lab.cli('SELECT VERSION()').stdout.decode().strip()}: "
            f"two payment JVMs, killed PID {victim[0]}, deliveries={len(received)}, distinct event IDs=1, final state=SENT."
        )
    finally:
        # The first Stack owns the shared lab and shuts it down last.
        for worker in reversed(stacks):
            if worker is not stacks[0]:
                worker.lab = None
            worker.close()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="d-worker-failover-") as directory:
        verify(directory)
