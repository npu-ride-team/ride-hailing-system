"""Isolated HTTP + restart + backup/restore acceptance check. No production DB access.
Usage: python deploy/verify-demo.py backend/target/ride-backend-d-full.jar
Requires Java 17 and PowerShell. Uses stdlib only; never prints credentials or tokens.
"""

import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
import urllib.error

jar = Path(sys.argv[1]).resolve()
root = Path(__file__).resolve().parent.parent
shell = os.environ.get("D_VERIFY_POWERSHELL") or shutil.which("pwsh") or shutil.which("powershell")
assert shell, "PowerShell is required for backup/restore verification"
password = secrets.token_urlsafe(24)
flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

with tempfile.TemporaryDirectory(prefix="ride-d-acceptance-") as folder:
    temporary = Path(folder)
    process = None
    log = (temporary / "backend.log").open("w", encoding="utf-8")

    def stop():
        global process
        if process:
            process.terminate()
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
            process = None

    def start(db):
        global process, base
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            port = s.getsockname()[1]
        base = f"http://127.0.0.1:{port}"
        env = dict(
            os.environ,
            SERVER_PORT=str(port),
            SERVER_ADDRESS="127.0.0.1",
            DB_URL=f"jdbc:h2:file:{db.as_posix()};MODE=MySQL;DATABASE_TO_LOWER=TRUE",
            DB_USER="sa",
            DB_PASSWORD="",
            RIDE_ADMIN_USERNAME="acceptance_admin",
            RIDE_ADMIN_PASSWORD=password,
        )
        process = subprocess.Popen(
            ["java", "-jar", str(jar)],
            cwd=root / "backend",
            env=env,
            stdout=log,
            stderr=subprocess.STDOUT,
            creationflags=flags,
        )
        for _ in range(120):
            if process.poll() is not None:
                raise RuntimeError("Acceptance backend exited unexpectedly")
            try:
                if call("/health")["status"] == "UP":
                    return
            except (OSError, urllib.error.URLError):
                pass
            time.sleep(0.25)
        log.flush()
        raise RuntimeError(
            "Acceptance backend did not become healthy: "
            + (temporary / "backend.log").read_text(encoding="utf-8", errors="replace")[-2500:]
        )

    def call(path, method="GET", body=None, token=None):
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
        req = urllib.request.Request(
            base + "/api" + path,
            data=json.dumps(body).encode() if body is not None else None,
            method=method,
            headers=headers,
        )
        with opener.open(req, timeout=10) as response:
            data = response.read()
            return json.loads(data) if data else None

    def login(name):
        return call("/auth/login", "POST", {"username": name, "password": password})["token"]

    def ps(script, *args):
        return subprocess.run(
            [shell, "-NoProfile", "-File", str(root / "deploy" / script), *map(str, args)],
            capture_output=True,
            creationflags=flags,
            timeout=30,
        )

    try:
        database = temporary / "original"
        start(database)
        a = login("acceptance_admin")
        for name, role in [("acceptance_passenger", "PASSENGER"), ("acceptance_driver", "DRIVER")]:
            call("/auth/register", "POST", {"username": name, "password": password, "role": role})
        p = login("acceptance_passenger")
        d = login("acceptance_driver")
        driver = call("/auth/me", token=d)
        call(f"/admin/drivers/{driver['id']}/approve", "POST", token=a)
        call("/driver/online", "PUT", {"online": True}, d)
        call("/pricing/cities", "POST", {"code": "XIAN", "name": "西安", "enabled": True}, a)
        call(
            "/pricing/rules",
            "POST",
            {
                "cityCode": "XIAN",
                "vehicleType": "STANDARD",
                "baseAmount": 10,
                "includedKm": 3,
                "perKm": 2,
                "perMinute": 0.1,
            },
            a,
        )
        q = call(
            "/pricing/quotes",
            "POST",
            {
                "cityCode": "XIAN",
                "vehicleType": "STANDARD",
                "routeId": "acceptance-route",
                "distanceKm": 5,
                "durationMinutes": 10,
            },
            p,
        )
        assert q["amount"] == 15
        order = call(
            "/quoted-orders",
            "POST",
            {"quoteId": q["id"], "origin": "学校", "destination": "车站"},
            p,
        )
        oid = order["id"]
        for action in ["accept", "arrive", "start", "finish"]:
            call(f"/orders/{oid}/{action}", "POST", token=d)
        bill = call(
            f"/pricing/orders/{oid}/bill",
            "POST",
            {"quoteId": q["id"], "distanceKm": 7, "durationMinutes": 20},
            d,
        )
        assert bill["amount"] == 20
        call(f"/orders/{oid}/request-payment", "POST", token=d)
        payment = call(
            f"/finance/orders/{oid}/payments",
            "POST",
            {"requestKey": "http-payment", "channel": "ALIPAY", "outcome": "UNKNOWN"},
            p,
        )
        assert payment["status"] == "UNKNOWN"
        call(
            f"/finance/payments/{payment['id']}/resolve",
            "POST",
            {"approved": True, "password": password},
            a,
        )
        assert call(f"/orders/{oid}", token=p)["status"] == "PAID"
        assert call("/finance/wallet", token=d)["balance"] == 20
        w = call(
            "/finance/withdrawals",
            "POST",
            {
                "amount": 5,
                "accountLabel": "DEMO-ONLY",
                "requestKey": "withdraw",
                "password": password,
            },
            d,
        )
        call(
            f"/finance/withdrawals/{w['id']}/review",
            "POST",
            {"approved": False, "password": password},
            a,
        )
        call(
            f"/finance/orders/{oid}/refunds",
            "POST",
            {"amount": 3, "reason": "验收退款", "requestKey": "refund", "password": password},
            a,
        )
        assert call("/finance/wallet", token=d)["balance"] == 17
        failed = ps(
            "backup-h2.ps1",
            "-DatabaseFile",
            str(database) + ".mv.db",
            "-BackupDirectory",
            temporary / "live-backup",
        )
        assert failed.returncode != 0, "Live H2 backup must be refused"
        stop()
        offline = ps(
            "backup-h2.ps1",
            "-DatabaseFile",
            str(database) + ".mv.db",
            "-BackupDirectory",
            temporary / "backups",
        )
        assert offline.returncode == 0, "Offline backup failed"
        backup = next((temporary / "backups").glob("h2-*"))
        restored = temporary / "restored.mv.db"
        result = ps("restore-h2.ps1", "-BackupDirectory", backup, "-DestinationFile", restored)
        assert result.returncode == 0, "Restore failed"
        overwrite = ps("restore-h2.ps1", "-BackupDirectory", backup, "-DestinationFile", restored)
        assert overwrite.returncode != 0, "Restore must refuse overwriting existing data"
        start(temporary / "restored")
        d = login("acceptance_driver")
        p = login("acceptance_passenger")
        assert call("/finance/wallet", token=d)["balance"] == 17
        assert call(f"/orders/{oid}", token=p)["status"] == "PAID"
        assert len(call(f"/finance/orders/{oid}/refunds", token=p)) == 1
        smoke = ps("verify-finance.ps1", "-BaseUrl", base, "-Token", d)
        assert smoke.returncode == 0, "Restored database smoke check failed"
        print(
            "PASS: HTTP quote/order/bill/payment/withdrawal/refund; live backup refused; offline backup and restore; restart persistence; smoke checks."
        )
    finally:
        stop()
        log.close()
