"""Exercise the packaged legacy importer and application rollback on isolated H2 files."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
from urllib.request import Request, urlopen
from urllib.error import URLError
from zipfile import ZipFile


def java(*args, env=None):
    result = subprocess.run(["java", *map(str, args)], env=env, capture_output=True, timeout=120)
    if result.returncode:
        raise RuntimeError((result.stdout + result.stderr).decode(errors="replace")[-4000:])


def url(path):
    return "jdbc:h2:file:" + path.as_posix() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE"


def check_binary(jar, env, work):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    env = dict(env, SERVER_PORT=str(port))
    with (work / "service.log").open("wb") as log:
        proc = subprocess.Popen(
            ["java", "-jar", str(jar), "--server.address=127.0.0.1"],
            env=env,
            stdout=log,
            stderr=log,
        )
        try:
            deadline = time.monotonic() + 120
            while proc.poll() is None and time.monotonic() < deadline:
                try:
                    with urlopen(f"http://127.0.0.1:{port}/health", timeout=2) as response:
                        if json.load(response)["status"] == "UP":
                            break
                except (URLError, TimeoutError):
                    time.sleep(0.3)
            else:
                raise RuntimeError("Pricing process failed to become ready: " + str(jar))
            request = Request(
                f"http://127.0.0.1:{port}/internal/bills/43",
                headers={"X-Internal-Token": env["D_INTERNAL_TOKEN"]},
            )
            with urlopen(request, timeout=5) as response:
                bill = json.load(response)
            assert (bill["id"], bill["quoteId"], bill["passengerId"], bill["amountFen"]) == (
                "b",
                "q",
                2,
                2000,
            ), bill
            print(
                f"{jar.name} {hashlib.sha256(jar.read_bytes()).hexdigest()} verified bill b = 2000 fen",
                flush=True,
            )
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=12)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("current", type=Path)
    parser.add_argument("previous", type=Path)
    args = parser.parse_args()
    current, previous = args.current.resolve(), args.previous.resolve()
    if current.read_bytes() == previous.read_bytes():
        parser.error("Two different built artifacts are required")
    with tempfile.TemporaryDirectory(prefix="pricing-upgrade-") as folder:
        work = Path(folder)
        src, dst = url(work / "legacy"), url(work / "pricing")
        # Reuse the same H2 engine as the application.
        with ZipFile(current) as app:
            h2 = next(n for n in app.namelist() if n.startswith("BOOT-INF/lib/h2-"))
            driver = work / "driver.jar"
            driver.write_bytes(app.read(h2))
        sql = work / "sample.sql"
        sql.write_text(
            """
CREATE TABLE fare_cities(code VARCHAR(20),name VARCHAR(40),enabled BOOLEAN);
CREATE TABLE fare_rules(id BIGINT,city_code VARCHAR(20),vehicle_type VARCHAR(20),version INT,base_amount DECIMAL(12,2),
 included_km DECIMAL(10,2),per_km DECIMAL(12,2),per_minute DECIMAL(12,2));
CREATE TABLE fare_quotes(id VARCHAR(36),owner_id BIGINT,route_id VARCHAR(120),rule_id BIGINT,distance_km DECIMAL(10,2),
 duration_minutes DECIMAL(10,2),amount DECIMAL(16,2),expires_at TIMESTAMP,created_at TIMESTAMP);
CREATE TABLE fare_bills(id VARCHAR(36),order_id BIGINT,quote_id VARCHAR(36),rule_id BIGINT,distance_km DECIMAL(10,2),
 duration_minutes DECIMAL(10,2),amount DECIMAL(16,2),created_at TIMESTAMP);
INSERT INTO fare_cities VALUES ('XIAN','Xian',TRUE);
INSERT INTO fare_rules VALUES (1,'XIAN','STANDARD',1,10,3,2,0.10);
INSERT INTO fare_quotes VALUES ('q',2,'r',1,5,10,15,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP);
INSERT INTO fare_bills VALUES ('b',43,'q',1,7,20.01,20,CURRENT_TIMESTAMP);
""",
            encoding="utf-8",
        )
        java("-cp", driver, "org.h2.tools.RunScript", "-url", src, "-user", "sa", "-script", sql)
        env = dict(
            os.environ,
            LEGACY_DB_URL=src,
            LEGACY_DB_USER="sa",
            LEGACY_DB_PASSWORD="",
            DB_URL=dst,
            DB_USER="sa",
            DB_PASSWORD="",
            D_INTERNAL_TOKEN=secrets.token_urlsafe(32),
        )
        java("-jar", current, "--import-legacy", env=env)
        for jar in (current, previous, current):
            check_binary(jar, env, work)


if __name__ == "__main__":
    main()
