"""Run two independently packaged D services with local fixtures and a browser gateway."""
import argparse
import concurrent.futures
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, build_opener, ProxyHandler

from demo_peer import DemoState, Fixture, serve
from gateway import Gateway
from mysql_lab import HIDDEN, MysqlLab, port

ROOT = Path(__file__).resolve().parents[2]
REQUEST = build_opener(ProxyHandler({}))


def request(base, path, token=None, body=None, method=None, *, traceparent=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if traceparent:
        headers["traceparent"] = traceparent
    req = Request(base + path, headers=headers, method=method,
                  data=None if body is None else json.dumps(body).encode())
    try:
        with REQUEST.open(req, timeout=15) as reply:
            raw = reply.read()
            return json.loads(raw) if raw else None
    except HTTPError as err:
        raise ValueError(f"{req.method if method else req.get_method()} {path}: {err.code} {err.read(400).decode(errors='replace')}") from err


class Stack:
    def __init__(self, root, mysql=False, gateway_port=0):
        self.root = Path(root)
        self.state = DemoState()
        self.lab = MysqlLab(root) if mysql else None
        self.ports = {s: port() for s in ("pricing", "payment")}
        self.processes = {}
        self.jar_dir = None
        self.logs = {}
        self.peer = serve(Fixture)
        self.peer.state = self.state
        self.gateway = serve(Gateway, gateway_port)
        self.gateway.ports = self.ports
        self.gateway.web = ROOT / "frontend/d/dist"
        self.gateway.state = self.state
        self.gateway.create_orders = False
        self.base = f"http://127.0.0.1:{self.gateway.server_port}"

    def start(self, service, suffix="", jar=None):
        jar = jar or ((self.jar_dir or (ROOT / "services" / service / "target")) / (service+"-service.jar"))
        if not jar.is_file():
            raise FileNotFoundError(f"Build {service} first: {jar}")
        launch_jar = self.root / (service + "-active.jar")
        shutil.copyfile(jar, launch_jar)
        db = self.lab.env(service, suffix) if self.lab else dict(
            DB_URL=f"jdbc:h2:file:{(self.root / (service + suffix)).as_posix()};MODE=MySQL;DATABASE_TO_LOWER=TRUE",
            DB_USER="sa", DB_PASSWORD=self.state.secret)
        env = dict(os.environ, **db)
        env.update(SERVER_PORT=str(self.ports[service]), SERVER_ADDRESS="127.0.0.1",
                   D_PEER_URL=f"http://127.0.0.1:{self.peer.server_port}", D_INTERNAL_TOKEN=self.state.secret,
                   D_OUTBOX_DELAY_MS="400", D_PRICING_URL=f"http://127.0.0.1:{self.ports['pricing']}")
        log_path = self.root / (service + ".log")
        log = self.logs[service] = log_path.open("ab")
        proc = self.processes[service] = subprocess.Popen(["java", "-Xmx224m", "-jar", str(launch_jar)],
                     env=env, cwd=self.root, stdout=log, stderr=log, creationflags=HIDDEN)
        for _ in range(260):
            if proc.poll() is not None:
                # SQL exceptions include useful table/DDL diagnostics here; credentials are environment-only.
                raise RuntimeError(f"{service} exited: " + log_path.read_text(errors="replace")[-5500:])
            try:
                if request(f"http://127.0.0.1:{self.ports[service]}", "/health")["status"] == "UP":
                    return
            except (OSError, ValueError, URLError):
                pass
            time.sleep(.25)
        raise RuntimeError(f"{service} readiness timed out")

    def start_both(self, suffix="", jar_dir=None):
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            jobs = [pool.submit(self.start, s, suffix, jar_dir / (s+"-service.jar") if jar_dir else None)
                    for s in self.ports]
            for job in jobs:
                job.result()

    def stop(self, service):
        proc = self.processes.pop(service, None)
        if proc:
            proc.terminate()
            try:
                proc.wait(timeout=18)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
            self.logs.pop(service).close()

    def close(self):
        for service in list(self.processes):
            self.stop(service)
        for server in (self.gateway, self.peer):
            server.shutdown()
            server.server_close()
        if self.lab:
            self.lab.close()

    def call(self, role, path, body=None, method=None):
        return request(self.base, path, self.state.tokens[role], body, method)

    def seed(self):
        self.call("ADMIN", "/pricing/api/pricing/cities", {"code":"XIAN", "name":"西安", "enabled":True})
        self.call("ADMIN", "/pricing/api/pricing/rules", dict(cityCode="XIAN", vehicleType="STANDARD",
                  baseFen=1000, includedMeters=3000, perKmFen=200, perMinuteFen=10))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--mysql", action="store_true", help="start a disposable native MySQL 8 instance")
    parser.add_argument("--session-file", type=Path, help="new temporary file for browser automation")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="ride-d-demo-") as directory:
        stack = Stack(directory, args.mysql, args.port)
        session_written = False
        try:
            if stack.lab:
                stack.lab.start()
            stack.start_both()
            stack.seed()
            stack.gateway.create_orders = True
            session = dict(url=stack.base, tokens=stack.state.tokens, password=stack.state.password)
            if args.session_file:
                with args.session_file.open("x", encoding="utf-8") as file:
                    json.dump(session, file)
                session_written = True
                print("Demo session ready", flush=True)
            else:
                print(json.dumps(session, indent=2), flush=True)
            print("本地演示：路线 demo-route，城市 XIAN，车型 STANDARD。每次报价后终端显示演示订单号。", flush=True)
            while True:
                if args.session_file and not args.session_file.exists():
                    break
                time.sleep(1)
        except KeyboardInterrupt:
            pass
        finally:
            if session_written:
                args.session_file.unlink(missing_ok=True)
            stack.close()


if __name__ == "__main__":
    main()
