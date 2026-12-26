"""Local D-only quality report. No project source, SBOM or application data is uploaded."""

import argparse
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]


def scan(service, args):
    target = ROOT / "services" / service / "target/quality"
    bom = target / "bom.json"
    count = len(json.loads(bom.read_text(encoding="utf-8"))["components"])
    line = ET.parse(target / "site/jacoco/jacoco.xml").find("./counter[@type='LINE']")
    hits, misses = int(line.get("covered")), int(line.get("missed"))
    print(
        f"{service}: {hits}/{hits + misses} lines ({hits / (hits + misses):.1%}), {count} components",
        flush=True,
    )
    detail = target / "dependency-review.json"
    command = [
        args.trivy,
        "sbom",
        "--scanners",
        "vuln",
        "--offline-scan",
        "--format",
        "json",
        "--output",
        str(detail),
    ]
    if args.cache:
        command += ["--cache-dir", str(args.cache), "--skip-db-update"]
    subprocess.run([*command, str(bom)], check=True)
    findings = json.loads(detail.read_text(encoding="utf-8"))["Results"]
    distinct = {
        (v["PkgName"], v["InstalledVersion"], v["VulnerabilityID"], v["Severity"])
        for r in findings
        for v in r.get("Vulnerabilities", [])
    }
    for level in ("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN"):
        print(level, sum(item[-1] == level for item in distinct))
    return sum(item[-1] in ("CRITICAL", "HIGH") for item in distinct)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--trivy", default="trivy")
    parser.add_argument("--cache", type=Path, help="existing database; prohibit database updates")
    parser.add_argument("--fail-on-high", action="store_true")
    args = parser.parse_args()
    high = sum(scan(module, args) for module in ("pricing", "payment"))
    if high and args.fail_on_high:
        raise SystemExit("High-priority dependency findings require review")
