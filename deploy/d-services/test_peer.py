"""Contract receiver examples for delayed, repeated and conflicting financial facts."""

from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

from channel_book import ChannelBook, ChannelConflict
from demo_peer import DemoState


class ChannelTest(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.path = Path(root.name) / "channel.sqlite"
        self.book = ChannelBook(self.path)
        self.request = dict(withdrawalId="w", ownerId=2, amountFen=500, accountLabel="private-fixture")

    def test_payout_survives_process_exit_and_rejects_changed_request(self):
        subprocess.run(
            [
                sys.executable,
                "-c",
                "from channel_book import ChannelBook; import sys; "
                "ChannelBook(sys.argv[1]).payout(dict(withdrawalId='w',ownerId=2,amountFen=500,"
                "accountLabel='private-fixture'),'SUCCESS')",
                str(self.path),
            ],
            cwd=Path(__file__).parent,
            check=True,
        )
        self.assertEqual(self.book.payout(self.request, "FAILED"), "SUCCESS")
        for changed in (dict(ownerId=1), dict(amountFen=10), dict(accountLabel="different")):
            with self.assertRaises(ChannelConflict):
                self.book.payout(dict(self.request, **changed), "SUCCESS")
        self.assertNotIn(b"private-fixture", self.path.read_bytes())

    def test_concurrent_retries_commit_one_result(self):
        self.assertEqual(self.book.payout(self.request, "UNKNOWN"), "UNKNOWN")
        with ThreadPoolExecutor(max_workers=6) as pool:
            replies = list(
                pool.map(
                    lambda outcome: ChannelBook(self.path).payout(self.request, outcome),
                    ["SUCCESS", "FAILED"] * 8,
                )
            )
        self.assertEqual(len(set(replies)), 1)
        self.assertIn(replies[0], ("SUCCESS", "FAILED"))
        db = sqlite3.connect(self.path)
        self.addCleanup(db.close)
        self.assertEqual(db.execute("SELECT status FROM receipts").fetchall(), [(replies[0],)])

    def test_payment_and_refund_are_distinct_immutable_facts(self):
        fact = dict(
            kind="PAYMENT",
            referenceId="r",
            orderId=41,
            channel="ALIPAY",
            amountFen=2000,
            status="SUCCESS",
        )
        self.assertEqual(self.book.lookup("PAYMENT", "r"), {"status": "UNKNOWN"})
        self.book.record(**fact)
        refund = dict(fact, kind="REFUND", amountFen=300)
        self.book.record(**refund)
        reopened = ChannelBook(self.path)
        self.assertEqual(reopened.lookup("PAYMENT", "r"), fact)
        self.assertEqual(reopened.lookup("REFUND", "r"), refund)
        with self.assertRaises(ChannelConflict):
            reopened.record(**dict(fact, status="FAILED"))
        for change in (dict(channel="BALANCE"), dict(amountFen=1.5), dict(orderId=True)):
            with self.assertRaises(ValueError):
                reopened.record(**dict(fact, **change))


class ReceiverTest(unittest.TestCase):
    def test_late_payment_preserves_partial_refund(self):
        state = DemoState()
        order = state.add_order("test-quote")
        payment = dict(
            orderId=order,
            eventId="p-event",
            eventType="PAYMENT_SUCCEEDED",
            amountFen=2000,
            paymentId="payment-1",
        )
        refund = dict(
            orderId=order,
            eventId="r-event",
            eventType="REFUND_SUCCEEDED",
            amountFen=300,
            paymentId="payment-1",
            refundId="refund-1",
        )
        for event in (refund, payment, refund, payment):
            self.assertEqual(state.accept_event(event)[0], 200)
        self.assertEqual(len(state.events), 2)
        self.assertEqual(state.orders[order]["refunds"], {"refund-1": 300})
        self.assertEqual(state.orders[order]["status"], "PAID")
        self.assertEqual(state.accept_event(dict(refund, amountFen=700))[0], 409)
        self.assertEqual(state.orders[order]["refunds"], {"refund-1": 300})


if __name__ == "__main__":
    unittest.main()
