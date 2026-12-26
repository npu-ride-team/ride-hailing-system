"""Verify the real Alloy -> Loki pipeline on disposable logs. No Docker socket required."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.parse
import urllib.request

from test_monitor import HERE, HIDDEN, poll, port


def verify(root, tools):
    def binary(name):
        if tools:
            return str(next(tools.rglob(name + "-windows-amd64.exe" if os.name == "nt" else name)))
        return shutil.which(name) or name

    loki, grpc, alloy = (port() for _ in range(3))
    address = f"http://127.0.0.1:{loki}"
    config = f"""auth_enabled: false
server:
  http_listen_address: 127.0.0.1
  http_listen_port: {loki}
  grpc_listen_address: 127.0.0.1
  grpc_listen_port: {grpc}
common:
  path_prefix: ./store
  storage:
    filesystem:
      chunks_directory: ./store/chunks
      rules_directory: ./store/rules
  replication_factor: 1
  instance_addr: 127.0.0.1
  ring:
    kvstore:
      store: inmemory
schema_config:
  configs:
    - from: "2024-01-01"
      store: tsdb
      object_store: filesystem
      schema: v13
      index:
        prefix: ride_
        period: 24h
analytics:
  reporting_enabled: false
"""
    (root / "loki.yml").write_text(config)
    # Keep the production pipeline unchanged except for loopback and test file paths.
    pipeline = (HERE / "config.alloy").read_text().replace("http://loki:3100", address)
    pipeline = pipeline.replace("/logs/", root.as_posix() + "/")
    (root / "config.alloy").write_text(pipeline, encoding="utf8")
    sample = {
        "pricing": "service=pricing requestId=private method=POST route=/api/pricing/quotes status=200 elapsedMicros=730",
        "payment": "payment_request id=private method=GET route=/api/finance/wallet status=200 elapsedMs=5",
    }
    for service, line in sample.items():
        (root / service).mkdir()
        (root / service / "requests.log").write_text("startup ignored private\n" + line + "\n")
    procs = []
    try:
        for name, args in [
            ("loki", ["-config.file=loki.yml"]),
            (
                "alloy",
                [
                    "run",
                    "--disable-reporting",
                    "--server.http.listen-addr=127.0.0.1:" + str(alloy),
                    "--storage.path=./alloy-data",
                    "config.alloy",
                ],
            ),
        ]:
            with (root / (name + ".log")).open("w") as out:
                procs.append(
                    subprocess.Popen(
                        [binary(name), *args],
                        cwd=root,
                        stdout=out,
                        stderr=out,
                        creationflags=HIDDEN,
                    )
                )
            if name == "loki":
                poll(
                    lambda: procs[0].poll() is not None
                    or urllib.request.urlopen(address + "/ready", timeout=3).status == 200,
                    "Loki readiness",
                )
                assert procs[0].poll() is None, "Loki exited"

        def received():
            query = urllib.parse.urlencode({"query": '{service=~"pricing|payment"}', "since": "10m"})
            with urllib.request.urlopen(address + "/loki/api/v1/query_range?" + query, timeout=5) as reply:
                rows = json.load(reply)["data"]["result"]
            if len(rows) < 2:
                return False
            expected = {name: line.split("method=")[1] for name, line in sample.items()}
            for row in rows:
                labels = set(row["stream"])
                assert labels <= {"service", "service_name", "job", "detected_level"}, labels
            assert {row["stream"]["service"]: row["values"][0][1] for row in rows} == expected
            assert "private" not in json.dumps(rows) and sum(len(row["values"]) for row in rows) == 2
            return True

        poll(received, "Loki did not receive both sanitized records", 70)
        print("Alloy + Loki verified: two service labels, no unrelated lines or request IDs.")
    except Exception:
        for name in ("loki", "alloy"):
            path = root / (name + ".log")
            if path.exists():
                print(path.read_text(errors="replace")[-1100:])
        raise
    finally:
        for proc in reversed(procs):
            proc.terminate()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--tools", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="ride-logs-") as directory:
        verify(Path(directory), args.tools.resolve() if args.tools else None)
