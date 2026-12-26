"""Run isolated D services, local dependency fixtures and a real browser."""

import argparse
import json
from pathlib import Path
import subprocess
import sys
import tempfile

UI = Path(__file__).resolve().parents[1]
ROOT = UI.parents[1]
sys.path.insert(0, str(ROOT / "deploy/d-services"))
from run import Stack


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="directory for redacted screenshots")
    parser.add_argument("--pricing-jar", type=Path)
    parser.add_argument("--payment-jar", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="ride-ui-run-") as tmp:
        stack = Stack(tmp)
        try:
            print("Starting pricing and payment", flush=True)
            stack.start("pricing", jar=args.pricing_jar)
            stack.start("payment", jar=args.payment_jar)
            stack.seed()
            print("Services ready for browser", flush=True)
            stack.gateway.create_orders = True
            session = Path(tmp) / "session.json"
            session.write_text(
                json.dumps(dict(url=stack.base, tokens=stack.state.tokens, password=stack.state.password)),
                encoding="utf-8",
            )
            subprocess.run(
                ["node", "tests/browser-demo.mjs", str(session), str(args.output.resolve())],
                cwd=UI,
                check=True,
                timeout=240,
            )
        finally:
            stack.close()


if __name__ == "__main__":
    main()
