"""Exercise the signed mock channel and withdrawal compensation through the local gateway."""

import hmac
import json
import os
from pathlib import Path
import secrets
import sys
import tempfile
import time
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "deploy/d-services"))
from channel_book import ChannelBook
from demo_peer import Fixture, serve
from run import Stack
from verify import F, P, ready_order, wait_until


def callback(stack, secret, event, notice, *, tamper=False, age=0):
    body = json.dumps(notice, separators=(",", ":")).encode()
    timestamp = str(int(time.time()) - age)
    signature = hmac.digest(secret.encode(), f"{timestamp}.{event}.".encode() + body, "sha256").hex()
    request = Request(
        stack.base + F + "/channel/callback",
        data=body + (b" " if tamper else b""),
        headers={
            "Content-Type": "application/json",
            "X-Callback-Id": event,
            "X-Callback-Timestamp": timestamp,
            "X-Callback-Signature": signature,
        },
    )
    try:
        with build_opener(ProxyHandler({})).open(request, timeout=10) as response:
            return response.status, json.load(response)["duplicate"]
    except HTTPError as error:
        return error.code, None


def verify(stack, secret):
    stack.lab.start()
    stack.start_both()
    stack.seed()
    call = stack.call
    password = stack.state.password
    fare = call(
        "PASSENGER",
        P + "/quotes",
        dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route"),
    )
    order = ready_order(stack, fare)
    payment = call(
        "PASSENGER",
        f"{F}/orders/{order}/payments",
        dict(channel="ALIPAY", requestKey="pay", outcome="UNKNOWN"),
    )
    notice = dict(
        kind="PAYMENT",
        referenceId=payment["id"],
        orderId=order,
        amountFen=2000,
        channel="ALIPAY",
        status="SUCCESS",
    )
    assert callback(stack, secret, "pay", notice, tamper=True)[0] == 401
    assert callback(stack, secret, "pay", notice, age=600)[0] == 401
    assert callback(stack, secret, "pay", dict(notice, amountFen=2010))[0] == 409
    assert callback(stack, secret, "pay", notice) == (200, False)
    assert callback(stack, secret, "pay", notice) == (200, True)
    assert callback(stack, secret, "pay", dict(notice, status="FAILED"))[0] == 409
    history = call("ADMIN", F + "/audit?referenceId=" + payment["id"])
    assert [row["source"] for row in history] == ["CALLBACK", "PASSENGER"]
    print(
        "Gateway: forged, expired and conflicting notices rejected; one income after redelivery.",
        flush=True,
    )

    def balances(available, held, withdrawing=0):
        wallet = call("DRIVER", F + "/wallet")
        assert (
            wallet["balanceFen"],
            wallet["frozenFen"],
            wallet["withdrawalFrozenFen"],
            wallet["totalFen"],
        ) == (available, held, withdrawing, available + held)

    refund = call(
        "ADMIN",
        f"{F}/orders/{order}/refunds",
        dict(requestKey="refund", amountFen=300, reason="demo", password=password),
    )
    balances(1700, 300)
    result = dict(notice, kind="REFUND", referenceId=refund["id"], amountFen=300)
    assert callback(stack, secret, "refund", result) == (200, False)
    balances(1700, 0)
    call("DRIVER", F + "/account", dict(accountLabel="demo", password=password), method="PUT")

    def withdraw(key):
        item = call(
            "DRIVER",
            F + "/withdrawals",
            dict(requestKey=key, amountFen=500, accountLabel="demo", password=password),
        )
        balances(1200, 500, 500)
        approval = call("ADMIN", f"{F}/withdrawals/{item['id']}/review", dict(approved=True, password=password))
        assert approval["status"] == "PROCESSING"
        return item["id"]

    def has_status(reference, status):
        return any(w["id"] == reference and w["status"] == status for w in call("DRIVER", F + "/withdrawals"))

    stack.state.payout_result = "FAILED"
    failed = withdraw("rejected-by-channel")
    wait_until(lambda: has_status(failed, "FAILED"), "failed payout was not compensated")
    balances(1700, 0)
    stack.state.payout_result = "SUCCESS"
    stack.state.drop_payout_ack = True
    paid = withdraw("lost-ack")

    def payout_status(ref):
        return stack.state.channel.lookup("WITHDRAWAL", ref)["status"]

    wait_until(lambda: payout_status(paid) == "SUCCESS", "channel did not receive the payout")
    assert has_status(paid, "PROCESSING")
    balances(1200, 500, 500)
    stack.stop("payment")
    # Recreate both the HTTP listener and the channel. A fresh payout would now fail.
    port = stack.peer.server_port
    stack.peer.shutdown()
    stack.peer.server_close()
    stack.state.channel = ChannelBook(stack.root / "channel.sqlite")
    stack.state.payout_result = "FAILED"
    stack.peer = serve(Fixture, port)
    stack.peer.state = stack.state
    stack.start("payment")
    wait_until(lambda: has_status(paid, "PAID"), "withdrawal did not recover after restart")
    balances(1200, 0)
    assert (payout_status(failed), payout_status(paid)) == ("FAILED", "SUCCESS")
    assert callback(stack, secret, "pay", notice) == (200, True)
    for reference, expected in [(failed, "WITHDRAW_RELEASE"), (paid, "WITHDRAW_CAPTURE")]:
        journal = call("ADMIN", F + "/journal?referenceId=" + reference)
        assert sorted(item["kind"] for item in journal) == sorted(["WITHDRAW_HOLD", expected])
        assert all(item["amountFen"] == 500 for item in journal)
    assert not call("ADMIN", F + "/reconciliation")
    assert not call("ADMIN", F + "/reconciliation/items")
    print(
        "MySQL: refund 300, failed payout released 500, lost ACK recovered, available 1200, frozen 0, no differences."
    )

    fare = call(
        "PASSENGER",
        P + "/quotes",
        dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route"),
    )
    order = ready_order(stack, fare)
    payment = call(
        "PASSENGER",
        f"{F}/orders/{order}/payments",
        dict(channel="WECHAT", requestKey="lookup", outcome="UNKNOWN"),
    )

    def resolved(ref):
        return any(item["source"] == "POLL" for item in call("ADMIN", F + "/audit?referenceId=" + ref))

    stack.state.channel.record(
        kind="PAYMENT",
        referenceId=payment["id"],
        orderId=order,
        amountFen=2000,
        channel="WECHAT",
        status="SUCCESS",
    )
    wait_until(lambda: resolved(payment["id"]), "payment not confirmed by query")
    balances(3200, 0)
    refund = call(
        "ADMIN",
        f"{F}/orders/{order}/refunds",
        dict(requestKey="poll-refund", amountFen=200, reason="demo", password=password),
    )
    balances(3000, 200)
    stack.state.channel.record(
        kind="REFUND",
        referenceId=refund["id"],
        orderId=order,
        amountFen=200,
        channel="WECHAT",
        status="FAILED",
    )
    wait_until(lambda: resolved(refund["id"]), "refund not resolved by query")
    balances(3200, 0)
    assert not call("ADMIN", F + "/reconciliation/items")
    print("MySQL: full channel facts confirmed a second payment and released the rejected refund.")


if __name__ == "__main__":
    key = secrets.token_hex(32)
    with (
        tempfile.TemporaryDirectory(prefix="ride-funds-") as folder,
        patch.dict(
            os.environ,
            D_CALLBACK_SECRET=key,
            D_PAYOUT_ENABLED="true",
            FUNDS_CHANNEL_POLL="true",
            FUNDS_POLL_DELAY_MS="500",
        ),
    ):
        stack = Stack(folder, mysql=True)
        try:
            verify(stack, key)
        finally:
            stack.close()
