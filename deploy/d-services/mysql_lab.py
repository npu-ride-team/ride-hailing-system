"""Disposable real MySQL 8 server for D acceptance. No access to the host's running instance."""

import hashlib
import os
import secrets
import shutil
import socket
import subprocess
import time
from pathlib import Path

HIDDEN = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class MysqlLab:
    def __init__(self, directory):
        self.root = Path(directory)
        self.port = port()
        self.credentials = {service: secrets.token_hex(20) for service in ("pricing", "payment")}
        self.password = secrets.token_hex(24)
        self.process = None
        self.log = None

    def start(self):
        for binary in ("mysqld", "mysql", "mysqldump"):
            if not shutil.which(binary):
                raise RuntimeError(f"MySQL 8 utility missing from PATH: {binary}")
        directory = self.root / "mysqldata"
        directory.mkdir()
        # The first listener is opened only after init-file assigns a random root password.
        init = self.root / "init.sql"
        init.write_text(f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{self.password}';\n", encoding="ascii")
        args = ["mysqld", "--no-defaults", f"--datadir={directory}"]
        self.log = (self.root / "mysqld.log").open("wb")
        subprocess.run(
            [*args, "--initialize-insecure"],
            check=True,
            stdout=self.log,
            stderr=self.log,
            creationflags=HIDDEN,
            timeout=150,
        )
        self.process = subprocess.Popen(
            [
                *args,
                "--bind-address=127.0.0.1",
                f"--port={self.port}",
                "--mysqlx=0",
                "--skip-log-bin",
                "--max-connections=55",
                "--innodb-buffer-pool-size=64M",
                "--default-time-zone=+00:00",
                "--console",
                f"--init-file={init}",
            ],
            stdout=self.log,
            stderr=self.log,
            creationflags=HIDDEN,
        )
        for _ in range(160):
            if self.process.poll() is not None:
                raise RuntimeError(
                    "Isolated MySQL startup failed: " + (self.root / "mysqld.log").read_text(errors="replace")[-1600:]
                )
            if self.cli("SELECT 1", check=False).returncode == 0:
                break
            time.sleep(0.25)
        else:
            raise RuntimeError("Isolated MySQL did not become ready")
        init.unlink()
        for service, secret in self.credentials.items():
            self.cli(f"CREATE USER '{service}'@'127.0.0.1' IDENTIFIED BY '{secret}'")
        self.allocate("")

    def cli(self, sql, check=True, database=None):
        args = [
            "mysql",
            "--no-defaults",
            "--protocol=TCP",
            "-h127.0.0.1",
            f"-P{self.port}",
            "-uroot",
            "--batch",
            "--skip-column-names",
        ]
        if database:
            args += [database]
        return subprocess.run(
            args,
            input=sql.encode() if isinstance(sql, str) else sql,
            env=dict(os.environ, MYSQL_PWD=self.password),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            check=check,
            creationflags=HIDDEN,
            timeout=60,
        )

    def allocate(self, suffix):
        for service in self.credentials:
            database = service + suffix
            self.cli(f"CREATE DATABASE {database}; GRANT ALL ON {database}.* TO '{service}'@'127.0.0.1'")

    def env(self, service, suffix=""):
        return dict(
            DB_URL=f"jdbc:mysql://127.0.0.1:{self.port}/{service}{suffix}?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true",
            DB_USER=service,
            DB_PASSWORD=self.credentials[service],
        )

    def backup_restore(self):
        self.allocate("_restored")
        hashes = {}
        for service in self.credentials:
            result = subprocess.run(
                [
                    "mysqldump",
                    "--no-defaults",
                    "--protocol=TCP",
                    "-h127.0.0.1",
                    f"-P{self.port}",
                    "-uroot",
                    "--single-transaction",
                    "--no-tablespaces",
                    "--set-gtid-purged=OFF",
                    service,
                ],
                env=dict(os.environ, MYSQL_PWD=self.password),
                check=True,
                capture_output=True,
                creationflags=HIDDEN,
                timeout=60,
            )
            path = self.root / (service + ".dump")
            with path.open("xb") as stream:
                stream.write(result.stdout)
            digest = hashlib.sha256(result.stdout).hexdigest()
            data = path.read_bytes()
            if hashlib.sha256(data).hexdigest() != digest:
                raise RuntimeError("Backup digest mismatch")
            self.cli(data, database=service + "_restored")
            hashes[service] = digest
        return hashes

    def close(self):
        if self.process and self.process.poll() is None:
            self.cli("SHUTDOWN", check=False)
            try:
                self.process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                self.process.terminate()
                self.process.wait(timeout=15)
        if self.log:
            self.log.close()
