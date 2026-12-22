#!/usr/bin/env python3
"""CI path router for AntiGem (Python 3.11+ standard library, zero dependencies).

Decides whether a pull request needs the heavy lane (Android build, Go build,
unit tests) or only the light lane, and fails closed whenever the answer is not
provably safe:

  * docs-only   -> light lane (fast path); the heavy jobs are skipped with a reason
  * code/unknown-> full lane
  * ``main`` push / ``merge_group`` / manual dispatch -> full lane, always
  * router / workflow / build-script changes -> full lane (the router cannot
    vouch for its own inputs)

A path that is not provably documentation is ``unknown`` and therefore routes to
the full lane. There is no "probably harmless" allowlist.
"""
from __future__ import annotations

import json
import os
import re
import sys
from typing import Iterable

# Documentation-only paths. Everything else is code/unknown -> full lane.
DOC_PATTERNS = [
    re.compile(r"^docs/"),
    re.compile(r"^README(\.en)?\.md$"),
    re.compile(r"^CHANGELOG\.md$"),
    re.compile(r"^SECURITY\.md$"),
    re.compile(r"^NOTICE\.md$"),
    re.compile(r"^AGENTS\.md$"),
    re.compile(r"^LICENSE$"),
    re.compile(r"^notes\.md$"),
    re.compile(r"^oops\.md$"),
    re.compile(r"^user_docs/"),
    re.compile(r"^mini_app_docs/"),
    re.compile(r"^extension_docs/"),
    re.compile(r"^\.github/ISSUE_TEMPLATE/"),
    re.compile(r"^\.github/PULL_REQUEST_TEMPLATE\.md$"),
    re.compile(r"^\.github/tavern-experts\.md$"),
]

# Paths that always require the full lane even though they may look like docs or
# config: the router's own inputs and the governance/CI control plane.
FORCE_FULL_PATTERNS = [
    re.compile(r"^\.github/workflows/"),
    re.compile(r"^\.github/CODEOWNERS$"),
    re.compile(r"^\.github/dependabot\.yml$"),
    re.compile(r"^scripts/"),
    re.compile(r"^tests/"),
    re.compile(r"^tools/"),
    re.compile(r"^gradle/"),
    re.compile(r"^gradlew(\.bat)?$"),
    re.compile(r"^(build|settings)\.gradle\.kts$"),
    re.compile(r"^gradle\.properties$"),
    re.compile(r"^buildSrc/"),
    re.compile(r"^version\.json$"),
    re.compile(r"^local\.properties$"),
    re.compile(r"^app/release\.jks$"),
]

FULL_EVENTS = {"push", "merge_group", "workflow_dispatch", "schedule"}


def classify(path: str) -> str:
    """Return 'doc' | 'full' for a single changed path."""
    p = path.strip()
    while p.startswith("./"):
        p = p[2:]
    if not p:
        return "full"
    if any(rx.search(p) for rx in FORCE_FULL_PATTERNS):
        return "full"
    if any(rx.search(p) for rx in DOC_PATTERNS):
        return "doc"
    return "full"


def route(changed: Iterable[str], event_name: str = "pull_request", ref: str = "") -> dict:
    files = [f for f in (str(x).strip() for x in changed) if f]
    reasons: list[str] = []
    if event_name in FULL_EVENTS:
        reasons.append(f"event={event_name} always runs the full lane")
    if event_name == "push" and ref and ref != "refs/heads/main":
        reasons.append(f"non-main push ({ref}) runs the full lane")
    if not files:
        reasons.append("no changed files detected: fail-closed to the full lane")

    heavy: list[str] = []
    docs: list[str] = []
    for f in files:
        (docs if classify(f) == "doc" else heavy).append(f)

    if heavy:
        reasons.append(
            f"{len(heavy)} code/unknown path(s) require the full lane "
            f"(e.g. {', '.join(heavy[:3])})"
        )

    mode = "full" if (heavy or reasons) else "docs"
    if mode == "docs":
        reasons.append("every changed path is documentation")
    return {
        "mode": mode,
        "event": event_name,
        "changed": len(files),
        "docs": docs,
        "full_paths": heavy,
        "reasons": reasons,
        "run_heavy": mode == "full",
    }


def changed_from_git(base: str) -> list[str]:
    import subprocess

    out = subprocess.run(
        ["git", "diff", "--name-only", f"{base}...HEAD"],
        capture_output=True, text=True, check=True,
    )
    return [line for line in out.stdout.splitlines() if line.strip()]


def main(argv: list[str] | None = None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    event = os.environ.get("GITHUB_EVENT_NAME", "pull_request")
    ref = os.environ.get("GITHUB_REF", "")

    files: list[str] = []
    base = os.environ.get("GITHUB_BASE_SHA", "")
    if "--files" in argv:
        idx = argv.index("--files")
        files = argv[idx + 1:]
    elif base:
        try:
            files = changed_from_git(base)
        except Exception as exc:  # fail closed: no diff, no fast path
            print(f"ci_router: git diff failed ({exc}); routing to full lane", file=sys.stderr)
            files = []
    else:
        # No explicit input: read stdin, one path per line.
        files = [line for line in sys.stdin.read().splitlines() if line.strip()]

    result = route(files, event, ref)
    if "--github-output" in argv:
        path = os.environ.get("GITHUB_OUTPUT", "")
        if path:
            with open(path, "a", encoding="utf-8") as fh:
                fh.write(f"mode={result['mode']}\n")
                fh.write(f"run_heavy={'true' if result['run_heavy'] else 'false'}\n")
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
