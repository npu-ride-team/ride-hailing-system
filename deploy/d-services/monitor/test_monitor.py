"""Smoke-test authenticated metrics, real Prometheus and Alertmanager on loopback.
Pass --tools pointing to a directory with extracted binaries, or put them on PATH.
"""

import argparse
import http.server
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from run import HIDDEN, Stack, port
from verify import P, F, ready_order
from receiver import Receiver


def poll(predicate, task, seconds=60):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            if predicate():
                return
        except (OSError, ValueError):
            pass
        time.sleep(0.5)
    raise AssertionError(task)


def check(stack, root, tools):
    token = secrets.token_hex(24)
    with patch.dict(os.environ, D_MONITOR_TOKEN=token, FUNDS_RECONCILE_DELAY_MS="3000"):
        stack.start_both()
    stack.seed()
    for name, number in stack.ports.items():
        url = f"http://127.0.0.1:{number}/internal/prometheus"
        try:
            urllib.request.urlopen(url, timeout=5)
            raise AssertionError("bearer required")
        except urllib.error.HTTPError as err:
            assert err.code == 401
        with urllib.request.urlopen(
            urllib.request.Request(url, headers={"Authorization": "Bearer " + token}), timeout=5
        ) as r:
            body = r.read().decode()
            assert "d_http_server_errors_total" in body and token not in body
            assert ("d_payments_window" if name == "payment" else "d_quote_requests_total") in body

    def binary(name):
        if tools:
            return str(next(tools.rglob(name + (".exe" if os.name == "nt" else ""))))
        return shutil.which(name) or name

    prom, alert, webhook = [f"127.0.0.1:{port()}" for _ in range(3)]
    received = threading.Event()

    class Probe(Receiver):
        def send_response(self, code, *args):
            if code == 204:
                received.set()
            return super().send_response(code, *args)

    server = http.server.ThreadingHTTPServer(("127.0.0.1", int(webhook.split(":")[1])), Probe)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    jobs = []
    try:
        conf = (HERE / "prometheus.yml").read_text().replace("10s", "2s").replace("alerts:9093", alert)
        conf = conf.replace("/run/secrets/monitor_token", "monitor_token")
        for name in stack.ports:
            conf = conf.replace(
                name + (":8091" if name == "pricing" else ":8092"),
                "127.0.0.1:" + str(stack.ports[name]),
            )
        (root / "monitor_token").write_text(token)
        (root / "prometheus.yml").write_text(conf)
        shutil.copy(HERE / "alerts.yml", root)
        am = (HERE / "alertmanager.yml").read_text().replace("receiver:9080", webhook).replace("10s", "1s")
        (root / "alertmanager.yml").write_text(am)
        for name, args in [
            ("alertmanager", ["--cluster.listen-address=", "--web.listen-address=" + alert]),
            ("prometheus", ["--web.listen-address=" + prom]),
        ]:
            with (root / (name + ".log")).open("w") as output:
                jobs.append(
                    subprocess.Popen(
                        [binary(name), "--config.file=" + name + ".yml", *args],
                        cwd=root,
                        stdout=output,
                        stderr=output,
                        creationflags=HIDDEN,
                    )
                )

        def query(expr):
            url = "http://" + prom + "/api/v1/query?" + urllib.parse.urlencode({"query": expr})
            with urllib.request.urlopen(url, timeout=5) as r:
                data = json.load(r)["data"]["result"]
                return [float(x["value"][1]) for x in data]

        poll(lambda: query('up{job="ride-d"}') == [1, 1], "two scrape targets required")
        dashboard = json.loads((HERE / "ride.json").read_text(encoding="utf-8"))
        panels = [p for p in dashboard["panels"] if p["datasource"]["uid"] == "ride-prom"]
        assert len(panels) == 5
        for panel in panels:
            query(panel["targets"][0]["expr"])
        for i in range(3):
            quote = stack.call(
                "PASSENGER",
                P + "/quotes",
                dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route"),
            )
            order = ready_order(stack, quote)
            stack.call(
                "PASSENGER",
                f"{F}/orders/{order}/payments",
                dict(channel="WECHAT", outcome="FAILURE", requestKey="failed-" + str(i)),
            )
        poll(
            lambda: query('d_payments_window{state="FAILED"}') == [3] and query("d_quote_requests_total") == [3],
            "business series",
        )
        poll(
            lambda: query('ALERTS{alertname="DPaymentProblems",alertstate="firing"}') == [1] and received.is_set(),
            "alert delivery",
            100,
        )
        print(
            "Two protected targets, five dashboard queries, three quotes and failed payments, local alert delivery confirmed."
        )
    finally:
        for proc in jobs:
            proc.terminate()
            try:
                proc.wait(timeout=12)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
        server.shutdown()
        server.server_close()
        for name in ("alertmanager", "prometheus"):
            path = root / (name + ".log")
            if path.exists() and sys.exc_info()[0]:
                print(path.read_text(errors="replace")[-1200:].replace(token, "[redacted]"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--tools", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="ride-monitor-") as directory:
        services = Stack(directory)
        try:
            check(services, Path(directory), args.tools.resolve() if args.tools else None)
        finally:
            services.close()
