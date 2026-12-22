#!/usr/bin/env python3
"""Extract release notes for a given version/tag from CHANGELOG.md.

Usage:
    python3 tools/extract_changelog.py v1.0.0
    python3 tools/extract_changelog.py 1.0.0
"""
import re
import sys
from pathlib import Path


def extract(changelog_text: str, version: str) -> str:
    ver = version.lstrip("vV").strip()
    if not ver:
        raise ValueError("Empty version")
    # Match headers like:
    #   ## MewDroid DS 1.0.0 — 2026-12-22
    #   ## [1.0.0] - 2026-12-22
    #   ## 1.0.0
    hdr_re = re.compile(
        r"^##\s+(?:MewDroid\s+(?:DS|Duo)\s+)?\[?" + re.escape(ver) + r"\]?(?:\s|$|—|-)",
        re.IGNORECASE,
    )
    lines = changelog_text.splitlines()
    start = None
    for i, line in enumerate(lines):
        if hdr_re.match(line):
            start = i + 1
            break
    if start is None:
        return ""
    body = []
    for line in lines[start:]:
        if line.startswith("## "):
            break
        body.append(line)
    return "\n".join(body).strip()


def main() -> int:
    if len(sys.argv) < 2:
        sys.stderr.write("usage: extract_changelog.py <version-or-tag> [changelog-path]\n")
        return 2
    ver = sys.argv[1]
    path = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(__file__).resolve().parent.parent / "CHANGELOG.md"
    notes = extract(path.read_text(encoding="utf-8"), ver)
    if not notes:
        sys.stderr.write(f"warning: no CHANGELOG.md section found for version '{ver}'\n")
        return 1
    sys.stdout.write(notes + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
