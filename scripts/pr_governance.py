#!/usr/bin/env python3
"""PR governance gate for AntiGem (Python 3.11+, stdlib only).

Checks a pull request's title and body against the repository contract:

  * title: English Conventional Commits, ``<type>(scope): <description>``
  * body:  a collapsed Chinese summary at the top
           (``<details><summary>简体中文</summary> … </details>``),
           then English ``## Summary``, ``## Tracking`` and ``## Verification``
  * tracking: exactly one of ``Closes #N`` / ``Refs: #N`` / ``Tracking: none``
  * no Chinese characters in the English sections (the earlier rule that the
    ``## Summary`` paragraph must stay English)

Usage:
    python3 scripts/pr_governance.py --title "feat(ui): x" --body-file body.md
    python3 scripts/pr_governance.py --event-file "$GITHUB_EVENT_PATH"

Exit 0 = pass, 1 = fail (the reasons are printed), 2 = bad invocation.
"""
from __future__ import annotations

import json
import os
import re
import sys
from typing import Iterable

TITLE_RE = re.compile(
    r"^(feat|fix|ci|docs|refactor|test|chore|build|perf|style|revert)"
    r"(\([a-z0-9_.-]+\))?: .+$"
)

CJK_RE = re.compile(r"[㐀-䶿一-鿿豈-﫿]")

TRACKING_LINE_RE = re.compile(
    r"^(Closes\s+#\d+(\s*,\s*#\d+)*|Refs:\s*#\d+(\s*,\s*#\d+)*|Tracking:\s*none)$",
    re.IGNORECASE,
)

CN_BLOCK_RE = re.compile(
    r"<details>\s*<summary>\s*简体中文\s*</summary>(.*?)</details>",
    re.DOTALL,
)


def _section(body: str, heading: str) -> str | None:
    """The text under a ``## heading`` up to the next ``## `` heading."""
    m = re.search(rf"^##\s+{re.escape(heading)}\s*$", body, re.MULTILINE)
    if not m:
        return None
    start = m.end()
    nxt = re.search(r"^##\s+", body[start:], re.MULTILINE)
    end = start + nxt.start() if nxt else len(body)
    return body[start:end]


def check(title: str, body: str) -> list[str]:
    problems: list[str] = []
    title = (title or "").strip()
    body = body or ""

    # --- title -----------------------------------------------------------
    if not title:
        problems.append("PR title is empty")
    elif not TITLE_RE.match(title):
        problems.append(
            "PR title must be an English Conventional Commit: "
            "`<type>(scope): <description>` (type: feat|fix|ci|docs|refactor|test|chore|build|perf|style|revert)"
        )
    elif CJK_RE.search(title):
        problems.append("PR title must be English (no Chinese characters)")

    # --- Chinese summary at the top -------------------------------------
    if not CN_BLOCK_RE.search(body):
        problems.append(
            "body must open with a collapsed Chinese summary: "
            "`<details><summary>简体中文</summary> … </details>`"
        )

    # --- English sections ------------------------------------------------
    for heading in ("Summary", "Tracking", "Verification"):
        if _section(body, heading) is None:
            problems.append(f"body is missing the `## {heading}` section")

    summary = _section(body, "Summary")
    if summary is not None:
        text = summary.strip()
        if not text:
            problems.append("`## Summary` is empty")
        elif CJK_RE.search(text):
            problems.append("`## Summary` must be English (no Chinese characters or punctuation)")

    tracking = _section(body, "Tracking")
    if tracking is not None:
        lines = [ln.strip() for ln in tracking.splitlines() if ln.strip() and not ln.strip().startswith("<!--")]
        if len(lines) != 1:
            problems.append(
                "`## Tracking` must contain exactly one line: "
                "`Closes #N`, `Refs: #N`, or `Tracking: none`"
            )
        elif not TRACKING_LINE_RE.match(lines[0]):
            problems.append(
                f"`## Tracking` line is not valid: {lines[0]!r} "
                "(use `Closes #N`, `Refs: #N`, or `Tracking: none`)"
            )
        elif lines[0].lower().startswith("tracking:") and not lines[0].lower().startswith("tracking: none"):
            problems.append("`Tracking:` only accepts `none`; reference issues with `Closes #N` or `Refs: #N`")

    verification = _section(body, "Verification")
    if verification is not None and not re.search(r"^\s*-\s*\[[ xX]\]", verification, re.MULTILINE):
        problems.append("`## Verification` must contain a checklist (`- [ ] …`)")

    return problems


def _read_event(path: str) -> tuple[str, str]:
    with open(path, encoding="utf-8") as fh:
        event = json.load(fh)
    pr = event.get("pull_request") or {}
    title = pr.get("title", "")
    body = pr.get("body") or ""
    return title, body


def main(argv: Iterable[str] | None = None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    title = ""
    body = ""

    if "--event-file" in argv:
        path = argv[argv.index("--event-file") + 1]
        title, body = _read_event(path)
    else:
        if "--title" in argv:
            title = argv[argv.index("--title") + 1]
        if "--body-file" in argv:
            with open(argv[argv.index("--body-file") + 1], encoding="utf-8") as fh:
                body = fh.read()
        elif "--body" in argv:
            body = argv[argv.index("--body") + 1]
        else:
            return 2

    problems = check(title, body)
    if problems:
        print("PR governance: FAIL")
        for p in problems:
            print(f"  - {p}")
        return 1
    print("PR governance: PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
