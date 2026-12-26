"""Format repository scripts after verifying that their semantics are preserved."""

import argparse
import ast
import codecs
import hashlib
import importlib.metadata
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
VERSIONS = {"ruff": "0.11.13", "sqlparse": "0.5.5"}


def configure_dependencies():
    """Prefer the repository-local pinned tools without modifying global installs."""
    for relative in (".style-tools/python", "tmp/style-python"):
        target = ROOT / relative
        if target.is_dir():
            sys.path.insert(0, str(target))
            os.environ["PYTHONPATH"] = os.pathsep.join((str(target), os.environ.get("PYTHONPATH", "")))
            break
    for package, version in VERSIONS.items():
        try:
            actual = importlib.metadata.version(package)
        except importlib.metadata.PackageNotFoundError as error:
            raise RuntimeError(
                "Install tools with: python -m pip install --target .style-tools/python -r tools/style/requirements.txt"
            ) from error
        if actual != version:
            raise RuntimeError(f"Expected {package}=={version}; found {actual}")


def repository_files():
    result = subprocess.run(
        ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
        cwd=ROOT,
        check=True,
        capture_output=True,
    )
    return sorted(
        {
            ROOT / name.decode("utf-8")
            for name in result.stdout.split(b"\0")
            if name and (ROOT / name.decode("utf-8")).is_file()
        }
    )


def read_source(path):
    raw = path.read_bytes()
    return raw, raw.decode("utf-8-sig")


def encode_source(text, original):
    prefix = codecs.BOM_UTF8 if original.startswith(codecs.BOM_UTF8) else b""
    return prefix + text.encode("utf-8")


def python_tree(text, path):
    return ast.dump(ast.parse(text, filename=str(path), type_comments=True), include_attributes=False)


def format_python(path):
    raw, original = read_source(path)
    result = subprocess.run(
        [
            sys.executable,
            "-m",
            "ruff",
            "format",
            "--config",
            str(ROOT / "ruff.toml"),
            "--stdin-filename",
            str(path),
            "-",
        ],
        cwd=ROOT,
        input=original.encode("utf-8"),
        capture_output=True,
        check=True,
    )
    formatted = result.stdout.decode("utf-8")
    if python_tree(original, path) != python_tree(formatted, path):
        raise RuntimeError(f"Python AST changed: {path.relative_to(ROOT)}")
    return raw, encode_source(formatted, raw)


def sql_tokens(text):
    """Retain statement boundaries, token types, literals, identifiers and comments."""
    import sqlparse
    from sqlparse import tokens

    statements = []
    for statement in sqlparse.parse(text):
        values = []
        for token in statement.flatten():
            if token.is_whitespace:
                continue
            value = token.value
            if token.ttype in tokens.Comment:
                value = value.rstrip("\r\n")
            elif token.ttype in tokens.Keyword:
                value = " ".join(value.split())
            # sqlparse classifies KEY(...) as a name and KEY (...) as a keyword.
            # Keep their exact spelling while allowing whitespace-only reclassification.
            kind = "Word" if token.ttype in tokens.Name or token.ttype in tokens.Keyword else str(token.ttype)
            values.append((kind, value))
        if values:
            statements.append(values)
    return statements


def format_sql(path):
    raw, original = read_source(path)
    node = shutil.which("node")
    if node is None:
        raise RuntimeError("Node.js is required for SQL formatting")
    result = subprocess.run(
        [node, str(ROOT / "tools/style/scripts-format.mjs")],
        cwd=ROOT,
        input=original.encode("utf-8"),
        capture_output=True,
        check=True,
    )
    formatted = result.stdout.decode("utf-8")
    if sql_tokens(original) != sql_tokens(formatted):
        raise RuntimeError(f"SQL token stream changed: {path.relative_to(ROOT)}")
    return raw, encode_source(formatted, raw)


def verify_frozen_migrations(config):
    for relative, expected in config["frozenMigrations"].items():
        path = ROOT / relative
        if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise RuntimeError(f"Published migration bytes changed: {relative}")


def format_powershell(write):
    executable = shutil.which("pwsh") or shutil.which("powershell")
    if executable is None:
        raise RuntimeError("PowerShell 7 or Windows PowerShell 5.1 is required")
    result = subprocess.run(
        [
            executable,
            "-NoProfile",
            "-NonInteractive",
            "-File",
            str(ROOT / "tools/style/scripts-format.ps1"),
            "-Mode",
            "write" if write else "check",
        ],
        cwd=ROOT,
        check=False,
    )
    return result.returncode


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument("--check", action="store_true")
    modes.add_argument("--write", action="store_true")
    parser.add_argument("--language", choices=("all", "python", "powershell", "sql"), default="all")
    args = parser.parse_args()
    configure_dependencies()
    config = json.loads((ROOT / "config/style/sql.json").read_text(encoding="utf-8"))
    verify_frozen_migrations(config)
    changed = []
    checked = 0
    for path in repository_files():
        relative = path.relative_to(ROOT).as_posix()
        if path.suffix == ".py" and args.language in ("all", "python"):
            original, formatted = format_python(path)
        elif path.suffix == ".sql" and args.language in ("all", "sql"):
            if relative in config["frozenMigrations"]:
                continue
            original, formatted = format_sql(path)
        else:
            continue
        checked += 1
        if original != formatted:
            changed.append(relative)
            if args.write:
                path.write_bytes(formatted)
            print(f"{'Formatted' if args.write else 'Would format'} {relative}")
    ps_status = format_powershell(args.write) if args.language in ("all", "powershell") else 0
    print(
        f"Checked {checked} Python/SQL files; {len(changed)} required formatting; "
        f"{len(config['frozenMigrations'])} published migrations unchanged."
    )
    return ps_status or (1 if changed and args.check else 0)


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (RuntimeError, subprocess.CalledProcessError) as error:
        print(str(error), file=sys.stderr)
        if isinstance(error, subprocess.CalledProcessError) and error.stderr:
            print(error.stderr, file=sys.stderr)
        raise SystemExit(2) from error
