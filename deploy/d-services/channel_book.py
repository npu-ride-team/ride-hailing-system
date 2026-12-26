"""Durable channel simulator. No user tokens, passwords or account labels on disk."""

from contextlib import closing
import hashlib
import json
from pathlib import Path
import re
import sqlite3


class ChannelConflict(ValueError):
    """A reference identifies exactly one request and at most one terminal result."""


class ChannelBook:
    def __init__(self, path):
        self.path = Path(path)
        with closing(self._connect()) as db:
            db.execute("""CREATE TABLE IF NOT EXISTS receipts (
                kind TEXT NOT NULL CHECK (kind IN ('PAYMENT','REFUND','WITHDRAWAL')),
                reference TEXT NOT NULL, fingerprint TEXT NOT NULL,
                metadata TEXT NOT NULL, status TEXT NOT NULL CHECK (status IN ('UNKNOWN','SUCCESS','FAILED')),
                PRIMARY KEY(kind,reference))""")

    def _connect(self):
        return sqlite3.connect(self.path, timeout=10, isolation_level=None)

    def _record(self, kind, reference, fields, status, *, payout=False):
        if (
            not isinstance(reference, str)
            or not re.fullmatch(r"[A-Za-z0-9_-]{1,36}", reference)
            or status not in ("UNKNOWN", "SUCCESS", "FAILED")
            or type(fields["amountFen"]) is not int
            or fields["amountFen"] <= 0
        ):
            raise ValueError("invalid channel request")
        fingerprint = hashlib.sha256(json.dumps(fields, sort_keys=True).encode()).hexdigest()
        metadata = json.dumps({k: v for k, v in fields.items() if k != "accountLabel"})
        with closing(self._connect()) as db, db:
            # Serialize check and effect even across distinct peer processes.
            db.execute("BEGIN IMMEDIATE")
            row = db.execute(
                "SELECT fingerprint,status FROM receipts WHERE kind=? AND reference=?",
                (kind, reference),
            ).fetchone()
            if row is None:
                db.execute(
                    "INSERT INTO receipts(kind,reference,fingerprint,metadata,status) VALUES (?,?,?,?,?)",
                    (kind, reference, fingerprint, metadata, status),
                )
            elif row[0] != fingerprint:
                raise ChannelConflict("reference reused with different parameters")
            elif row[1] == "UNKNOWN":
                db.execute(
                    "UPDATE receipts SET status=? WHERE kind=? AND reference=?",
                    (status, kind, reference),
                )
            elif not payout and status != row[1]:
                raise ChannelConflict("terminal channel fact cannot change")
            else:
                # A retry replays the original transfer, even if the simulator's default changed.
                return row[1]
            return status

    def payout(self, request, outcome):
        if (
            set(request) != {"ownerId", "withdrawalId", "accountLabel", "amountFen"}
            or type(request["ownerId"]) is not int
            or request["ownerId"] <= 0
            or not isinstance(request["accountLabel"], str)
            or not request["accountLabel"].strip()
        ):
            raise ValueError("invalid payout")
        return self._record("WITHDRAWAL", request["withdrawalId"], request, outcome, payout=True)

    def record(self, *, kind, referenceId, orderId, channel, amountFen, status):
        # Only the test harness supplies independent channel facts. No HTTP write API.
        if (
            kind not in ("PAYMENT", "REFUND")
            or channel not in ("ALIPAY", "WECHAT")
            or type(orderId) is not int
            or orderId <= 0
        ):
            raise ValueError("invalid channel fact")
        fields = dict(
            kind=kind,
            referenceId=referenceId,
            orderId=orderId,
            channel=channel,
            amountFen=amountFen,
        )
        return self._record(kind, referenceId, fields, status)

    def lookup(self, kind, reference):
        with closing(self._connect()) as db:
            row = db.execute(
                "SELECT metadata,status FROM receipts WHERE kind=? AND reference=?",
                (kind, reference),
            ).fetchone()
        return dict(json.loads(row[0]), status=row[1]) if row else {"status": "UNKNOWN"}
