"""Install the verified official PowerShell module without touching user module directories."""

import base64
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import sys
from urllib.request import urlopen
import zipfile

ROOT = Path(__file__).resolve().parents[2]


def package_digest(content):
    return base64.b64encode(hashlib.sha512(content).digest()).decode("ascii")


def main():
    config = json.loads((ROOT / "config/style/powershell-package.json").read_text(encoding="utf-8"))
    if config["module"] != "PSScriptAnalyzer" or config["version"] != "1.24.0":
        raise RuntimeError("Unexpected PowerShell formatter package")
    cache = ROOT / ".style-tools/cache/PSScriptAnalyzer.1.24.0.nupkg"
    package = cache.read_bytes() if cache.is_file() else b""
    if package_digest(package) != config["sha512"]:
        with urlopen(config["packageUrl"], timeout=60) as response:
            package = response.read()
        if package_digest(package) != config["sha512"]:
            raise RuntimeError("PowerShell Gallery package SHA-512 does not match the pinned official package")
        cache.parent.mkdir(parents=True, exist_ok=True)
        cache.write_bytes(package)

    target = ROOT / ".style-tools/powershell/PSScriptAnalyzer/1.24.0"
    changed = 0
    with zipfile.ZipFile(io.BytesIO(package)) as archive:
        for entry in archive.infolist():
            relative = PurePosixPath(entry.filename)
            destination = target.joinpath(*relative.parts)
            is_symlink = (entry.external_attr >> 16) & 0o170000 == 0o120000
            if (
                relative.is_absolute()
                or ".." in relative.parts
                or "\\" in entry.filename
                or is_symlink
                or not destination.resolve().is_relative_to(target.resolve())
            ):
                raise RuntimeError(f"Unsafe package entry: {entry.filename}")
            if entry.is_dir():
                destination.mkdir(parents=True, exist_ok=True)
                continue
            content = archive.read(entry)
            if not destination.is_file() or destination.read_bytes() != content:
                destination.parent.mkdir(parents=True, exist_ok=True)
                destination.write_bytes(content)
                changed += 1
    print(f"Verified PSScriptAnalyzer 1.24.0; installed or repaired {changed} package files locally.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, zipfile.BadZipFile) as error:
        print(str(error), file=sys.stderr)
        raise SystemExit(1) from error
