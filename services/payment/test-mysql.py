"""Run payment tests against a throwaway native MySQL server."""

import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

SERVICE = Path(__file__).resolve().parent
ROOT = SERVICE.parents[1]
sys.path.insert(0, str(ROOT / "deploy" / "d-services"))
from mysql_lab import MysqlLab


def main():
    maven = os.environ.get("MAVEN_COMMAND") or shutil.which("mvn")
    if not maven:
        raise SystemExit("Set MAVEN_COMMAND to the Maven executable, or add mvn to PATH.")
    args = [maven, "-B", "-f", str(SERVICE / "pom.xml"), *sys.argv[1:], "test"]
    with tempfile.TemporaryDirectory() as directory:
        lab = MysqlLab(directory)
        try:
            lab.start()
            lab.allocate("_test")
            env = os.environ.copy()
            for key, value in lab.env("payment", "_test").items():
                env["TEST_PAYMENT_" + key] = value
            subprocess.run(args, cwd=ROOT, env=env, check=True)
        finally:
            lab.close()


if __name__ == "__main__":
    main()
