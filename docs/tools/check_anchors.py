#!/usr/bin/env python3
"""Verify code anchors used in docs against the extracted source tree.

Checks:
  1. `Class#method` -> a Class.java exists and contains `method(`.
  2. Backticked repo paths (src/, config/, deploy/, frontend/, evals/, pom.xml) exist.

Exit code 1 when any anchor is unresolved.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DOCS = ROOT / "docs"
ENGINE = Path("/data/shared/agent-engine-docs/agent-engine/src/main/java")
JAVA = list((ROOT / "src").rglob("*.java"))
if ENGINE.exists():
    JAVA += list(ENGINE.rglob("*.java"))
CLASS_INDEX = {}
for p in JAVA:
    CLASS_INDEX.setdefault(p.stem, []).append(p)

RUNTIME_PATHS = {"deploy/.env"}

TOKEN = re.compile(r"`([^`\n]+)`")
ANCHOR = re.compile(r"^([A-Z][A-Za-z0-9_]*(?:\.[A-Z][A-Za-z0-9_]*)?)#([A-Za-z_][A-Za-z0-9_]*)")
PATHY = re.compile(r"^(src|config|deploy|frontend|evals|docs)/[A-Za-z0-9_./-]+$")


def main() -> int:
    files = sorted(p for p in DOCS.glob("*.md"))
    if len(sys.argv) > 1:
        files = [Path(a) for a in sys.argv[1:]]
    bad = 0
    total = 0
    for md in files:
        for no, line in enumerate(md.read_text(encoding="utf-8").splitlines(), 1):
            for tok in TOKEN.findall(line):
                tok = tok.strip()
                m = ANCHOR.match(tok)
                if m:
                    total += 1
                    cls, method = m.group(1), m.group(2)
                    simple = cls.split(".")[-1]
                    paths = CLASS_INDEX.get(simple, [])
                    if not paths:
                        print(f"{md.name}:{no}: class not found: {tok}")
                        bad += 1
                        continue
                    if not any(re.search(r"\b" + re.escape(method) + r"\s*\(", p.read_text(encoding="utf-8"))
                               for p in paths):
                        print(f"{md.name}:{no}: method not found: {tok} -> {[str(p) for p in paths]}")
                        bad += 1
                    continue
                if PATHY.match(tok):
                    total += 1
                    if not (ROOT / tok).exists() and tok not in RUNTIME_PATHS:
                        print(f"{md.name}:{no}: path not found: {tok}")
                        bad += 1
    print(f"checked {total} anchors, mismatches={bad}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
