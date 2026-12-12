"""Contract receiver examples for delayed, repeated and conflicting financial facts."""
import unittest

from demo_peer import DemoState


class ReceiverTest(unittest.TestCase):
    def test_late_payment_preserves_partial_refund(self):
        state = DemoState()
        order = state.add_order("test-quote")
        payment = dict(orderId=order,eventId="p-event",eventType="PAYMENT_SUCCEEDED",
                       amountFen=2000,paymentId="payment-1")
        refund = dict(orderId=order,eventId="r-event",eventType="REFUND_SUCCEEDED",
                      amountFen=300,paymentId="payment-1",refundId="refund-1")
        for event in (refund, payment, refund, payment):
            self.assertEqual(state.accept_event(event)[0],200)
        self.assertEqual(len(state.events),2)
        self.assertEqual(state.orders[order]["refunds"], {"refund-1":300})
        self.assertEqual(state.orders[order]["status"], "PAID")
        self.assertEqual(state.accept_event(dict(refund, amountFen=700))[0],409)
        self.assertEqual(state.orders[order]["refunds"], {"refund-1":300})


if __name__ == "__main__":
    unittest.main()
