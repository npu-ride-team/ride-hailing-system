"""Backup stopped D writers, or restore both dumps to a fresh isolated Compose project."""

import argparse
import datetime
import hashlib
import json
from pathlib import Path
import subprocess

CONFIG = Path(__file__).with_name("compose.yml")
DOMAINS = ("pricing", "payment")


def compose(project, *args, **kwargs):
    return subprocess.run(["docker", "compose", "-p", project, "-f", str(CONFIG), *args], check=True, **kwargs)


def database(project, domain, command, **kwargs):
    # Credentials remain inside the DB container; only approved commands are constructed below.
    return compose(
        project,
        "exec",
        "-T",
        domain + "-db",
        "sh",
        "-ec",
        'export MYSQL_PWD="$MYSQL_PASSWORD"; exec ' + command,
        **kwargs,
    )


def digest(path):
    checksum = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            checksum.update(block)
    return checksum.hexdigest()


def backup(project, directory, revision):
    directory.mkdir(parents=True, exist_ok=False)
    hashes = {}
    for domain in DOMAINS:
        path = directory / (domain + ".sql")
        with path.open("xb") as target:
            database(
                project,
                domain,
                'mysqldump --protocol=TCP -h 127.0.0.1 -u "$MYSQL_USER" --single-transaction --no-tablespaces '
                '--set-gtid-purged=OFF --skip-add-drop-table "$MYSQL_DATABASE"',
                stdout=target,
            )
        hashes[domain] = digest(path)
    manifest = dict(
        project=project,
        revision=revision,
        hashes=hashes,
        created=datetime.datetime.now(datetime.timezone.utc).isoformat(),
    )
    # A complete manifest is only published after both dumps succeed.
    (directory / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")


def restore(project, directory):
    manifest = json.loads((directory / "manifest.json").read_text(encoding="utf-8"))
    if project == manifest["project"]:
        raise RuntimeError("Choose a different isolated Compose project for recovery")
    for domain in DOMAINS:
        if digest(directory / (domain + ".sql")) != manifest["hashes"][domain]:
            raise RuntimeError("Checksum mismatch: " + domain)
        result = database(
            project,
            domain,
            'mysql --protocol=TCP -h 127.0.0.1 -u "$MYSQL_USER" -N "$MYSQL_DATABASE" -e '
            '"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()"',
            capture_output=True,
        )
        if result.stdout.strip() != b"0":
            raise RuntimeError("Restore needs a fresh empty database: " + domain)
    for domain in DOMAINS:
        with (directory / (domain + ".sql")).open("rb") as data:
            database(
                project,
                domain,
                'mysql --protocol=TCP -h 127.0.0.1 -u "$MYSQL_USER" "$MYSQL_DATABASE"',
                stdin=data,
            )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=["backup", "restore"])
    parser.add_argument("--project", required=True)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--revision", help="Source Git SHA or release manifest")
    args = parser.parse_args()
    running = compose(args.project, "ps", "--services", "--status", "running", capture_output=True, text=True)
    services = set(running.stdout.splitlines())
    if any(s in services for s in DOMAINS) or not {"pricing-db", "payment-db"} <= services:
        parser.error("Both database containers must be running with both D writer services stopped")
    if args.operation == "backup":
        if not args.revision:
            parser.error("--revision is required for a backup")
        backup(args.project, args.directory, args.revision)
    else:
        restore(args.project, args.directory)
