"""Alternative to quality-scan.py when the local vulnerability DB is unavailable.
Opt-in: only public third-party Maven package coordinates are looked up via OSV.
No files, workspace paths, project metadata, private packages or application data.
"""

import argparse
import json
from pathlib import Path
import urllib.request
import xml.etree.ElementTree as ET

PUBLIC = {
    "ch.qos.logback",
    "com.fasterxml",
    "com.fasterxml.jackson.core",
    "com.fasterxml.jackson.datatype",
    "com.fasterxml.jackson.module",
    "com.h2database",
    "com.mysql",
    "com.zaxxer",
    "io.github.resilience4j",
    "commons-logging",
    "org.jspecify",
    "tools.jackson.core",
    "io.micrometer",
    "jakarta.annotation",
    "jakarta.validation",
    "org.apache.logging.log4j",
    "org.apache.tomcat.embed",
    "org.hibernate.validator",
    "org.jboss.logging",
    "org.jetbrains",
    "org.jetbrains.kotlin",
    "org.slf4j",
    "org.springframework",
    "org.springframework.boot",
    "org.yaml",
}


def lookup(coordinates):
    queries = [{"package": {"ecosystem": "Maven", "name": name}, "version": version} for name, version in coordinates]
    request = urllib.request.Request(
        "https://api.osv.dev/v1/querybatch",
        data=json.dumps({"queries": queries}).encode(),
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=45) as response:
        results = json.load(response)["results"]
    if len(results) != len(queries) or any("next_page_token" in r for r in results):
        raise RuntimeError("Incomplete results, run local Trivy scan")
    return {pkg: sorted(item["id"] for item in r.get("vulns", [])) for pkg, r in zip(coordinates, results)}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--public-packages",
        required=True,
        action="store_true",
        help="Look up allowlisted third-party package names and versions on api.osv.dev",
    )
    parser.parse_args()
    base = Path(__file__).resolve().parents[2] / "services"
    modules = {}
    for name in ("pricing", "payment"):
        pom = base / name / "pom.xml"
        bom = base / name / "target/quality/bom.json"
        data = json.loads(bom.read_text(encoding="utf8"))
        version = ET.parse(pom).findtext("{*}parent/{*}version")
        if (
            bom.stat().st_mtime_ns < pom.stat().st_mtime_ns
            or data["metadata"]["component"]["name"] != name + "-service"
            or not any(
                c["group"] == "org.springframework.boot" and c["name"] == "spring-boot" and c["version"] == version
                for c in data["components"]
            )
        ):
            raise SystemExit(f"{name}: stale or mismatched BOM. Run Maven -Pquality verify online first.")
        if any(c.get("group") not in PUBLIC for c in data["components"]):
            raise SystemExit("Unreviewed component group. Use the offline scan.")
        modules[name] = {(c["group"] + ":" + c["name"], c["version"]) for c in data["components"]}
    results = lookup(sorted(set.union(*modules.values())))
    for name, packages in modules.items():
        findings = {pkg + "@" + ver: results[(pkg, ver)] for pkg, ver in sorted(packages) if results[(pkg, ver)]}
        (base / name / "target/quality/osv.json").write_text(json.dumps(findings, indent=2), encoding="utf8")
        print(
            name,
            len(packages),
            "checked,",
            len(findings),
            "packages with advisories (review required)",
        )


if __name__ == "__main__":
    main()
