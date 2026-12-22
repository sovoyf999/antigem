#!/usr/bin/env python3
"""Anti-tamper gate for AntiGem's governance files (Python 3.11+, stdlib only).

The problem: the gates live in the same tree they judge. Any PR could loosen a
gate, delete a required check from the workflow, or edit this manifest to match
its own change, and then pass "all green". A rule in AGENTS.md is not a check.

Two layers:

  1. ``scripts/frozen-manifest.json`` holds the SHA-256 of every protected file.
     A protected file that differs from its hash is a failure unless the PR carries
     the group's release label (``allow-gate-edit``).
  2. In a PR (GITHUB_EVENT_PATH has the pull_request payload) the changed files are
     read from git and compared with the base: any protected path in the diff needs
     the label, whatever the manifest says. Without this, changing a file *and* the
     manifest together would stay self-consistent.

Locally (no PR context) only the hash manifest is checked; in CI the labels decide.

Usage:
    python3 scripts/check_anti_tamper.py              # check
    python3 scripts/check_anti_tamper.py --write      # rewrite the manifest (needs the label in a PR)
    python3 scripts/check_anti_tamper.py --list       # list protected files and their state

Exit 0 = pass, 1 = fail.
"""
from __future__ import annotations

import hashlib
import json
import os
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
MANIFEST = "scripts/frozen-manifest.json"

# Protected files, grouped by the label that releases a change to them.
# Editing this list is itself editing the gate (this script is in the gate group),
# so widening the scope needs the label too.
GROUPS: dict[str, dict[str, object]] = {
    "gate": {
        "label": "allow-gate-edit",
        "why": "governance gates, CI workflow, CODEOWNERS — changing the referee",
        "paths": [
            "scripts/ci_router.py",
            "scripts/pr_governance.py",
            "scripts/governance_labels.py",
            "scripts/check_anti_tamper.py",
            "scripts/frozen-manifest.json",
            "tests/test_ci_router.py",
            "tests/test_pr_governance.py",
            "tests/test_repo_invariants.py",
            "tests/test_check_anti_tamper.py",
            ".github/workflows/ci.yml",
            ".github/PULL_REQUEST_TEMPLATE.md",
            ".github/CODEOWNERS",
            ".github/tavern-experts.md",
            ".gitattributes",
            "AGENTS.md",
        ],
    },
}


def sha256(root: str, rel: str) -> str | None:
    try:
        with open(os.path.join(root, rel), "rb") as fh:
            return hashlib.sha256(fh.read()).hexdigest()
    except OSError:
        return None


def read_manifest(root: str) -> dict | None:
    try:
        with open(os.path.join(root, MANIFEST), encoding="utf-8") as fh:
            return json.load(fh)
    except (OSError, ValueError):
        return None


def build_manifest(root: str, groups: dict = GROUPS) -> dict:
    out = {"version": 1,
           "note": "SHA-256 of protected files. A change needs the group's label; checked by scripts/check_anti_tamper.py.",
           "groups": {}}
    for name, g in groups.items():
        files = {}
        for rel in g["paths"]:
            if rel == MANIFEST:
                continue
            h = sha256(root, rel)
            if h is not None:
                files[rel] = h
        out["groups"][name] = {"label": g["label"], "why": g["why"], "files": files}
    return out


def pr_labels() -> list[str] | None:
    """PR labels from the GitHub event payload; None when there is no PR context."""
    path = os.environ.get("GITHUB_EVENT_PATH")
    if not path or not os.path.exists(path):
        return None
    try:
        with open(path, encoding="utf-8") as fh:
            ev = json.load(fh)
        labels = (ev.get("pull_request") or {}).get("labels") or []
        return [l if isinstance(l, str) else l.get("name") for l in labels if l]
    except (OSError, ValueError):
        return None


def base_sha() -> str:
    path = os.environ.get("GITHUB_EVENT_PATH")
    if path and os.path.exists(path):
        try:
            with open(path, encoding="utf-8") as fh:
                ev = json.load(fh)
            base = ((ev.get("pull_request") or {}).get("base") or {}).get("sha")
            if base:
                return base
        except (OSError, ValueError):
            pass
    return os.environ.get("GITHUB_BASE_SHA") or os.environ.get("BASE_SHA") or ""


def changed_since(root: str, base: str) -> list[str] | None:
    try:
        out = subprocess.run(
            ["git", "diff", "--name-only", f"{base}...HEAD"],
            cwd=root, capture_output=True, text=True, check=True,
        )
        return [line for line in out.stdout.splitlines() if line.strip()]
    except Exception:
        return None


def check(root: str, group_defs: dict = GROUPS, labels: list[str] | None = None,
          changed: list[str] | None = None) -> tuple[list[str], list[str]]:
    """Return (failures, notes)."""
    manifest = read_manifest(root)
    failures: list[str] = []
    notes: list[str] = []

    if manifest is None:
        return [f"missing {MANIFEST}; run scripts/check_anti_tamper.py --write"], notes

    # Layer 1: diff against the base, when the PR context gives us both.
    if labels is not None and changed is not None:
        for name, g in group_defs.items():
            allowed = g["label"] in labels
            for rel in g["paths"]:
                if rel not in changed or rel == MANIFEST:
                    continue
                if allowed:
                    notes.append(f"{rel} changed vs base; PR carries {g['label']}")
                    continue
                failures.append(f"{rel} changed vs base ({g['why']}); needs label \"{g['label']}\"")
        if MANIFEST in changed and "allow-gate-edit" not in labels:
            failures.append(f"{MANIFEST} changed (frozen baseline); needs label \"allow-gate-edit\"")

    # Layer 2: the hash manifest.
    for name, g in group_defs.items():
        rec = (manifest.get("groups") or {}).get(name)
        if not rec:
            failures.append(f"manifest has no group \"{name}\" ({MANIFEST} edited?)")
            continue
        allowed = labels is not None and g["label"] in labels
        for rel in g["paths"]:
            if rel == MANIFEST:
                continue
            want = rec["files"].get(rel)
            have = sha256(root, rel)
            if want is None:
                if have is None:
                    notes.append(f"{rel} not created yet (protected; re-run --write once it exists)")
                else:
                    failures.append(f"{rel} is protected but missing from the manifest (unregistered)")
                continue
            if have is None:
                failures.append(f"{rel} is protected but the file is gone")
                continue
            if want == have:
                continue
            if allowed:
                notes.append(f"{rel} modified; PR carries {g['label']}")
                continue
            failures.append(f"{rel} modified ({g['why']}); needs label \"{g['label']}\"")
    return failures, notes


def main(argv: list[str] | None = None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    write = "--write" in argv
    listing = "--list" in argv
    labels = pr_labels()

    if write:
        if labels is not None:
            needed = {g["label"] for g in GROUPS.values()}
            missing = sorted(needed - set(labels))
            if missing:
                print(f"refusing to rewrite the frozen manifest: this PR lacks {', '.join(missing)}", file=sys.stderr)
                return 1
        nxt = build_manifest(ROOT)
        with open(os.path.join(ROOT, MANIFEST), "w", encoding="utf-8") as fh:
            json.dump(nxt, fh, ensure_ascii=False, indent=2)
            fh.write("\n")
        n = sum(len(g["files"]) for g in nxt["groups"].values())
        print(f"frozen manifest rewritten: {n} files")
        return 0

    if listing:
        manifest = read_manifest(ROOT) or {}
        for name, g in GROUPS.items():
            files = ((manifest.get("groups") or {}).get(name) or {}).get("files") or {}
            for rel in g["paths"]:
                if rel == MANIFEST:
                    continue
                want, have = files.get(rel), sha256(ROOT, rel)
                state = "missing" if have is None else ("new" if want is None else ("ok" if want == have else "modified"))
                print(f"[{name}] {state:<9} {rel}")
        return 0

    changed = None
    base = base_sha()
    if labels is not None and base:
        changed = changed_since(ROOT, base)
        if changed is None:
            print("  ~ could not diff against base; hash check still runs")

    failures, notes = check(ROOT, GROUPS, labels, changed)
    for n in notes:
        print("  ~ " + n)
    if failures:
        print("ANTI-TAMPER FAILED:")
        for f in failures:
            print("  - " + f)
        print("\nIf you really mean to change these files (upgrading a gate, fixing a security bug),")
        print("a maintainer adds the label to the PR:")
        for name, g in GROUPS.items():
            print(f"  {g['label']:<18} -> {name} group ({g['why']})")
        return 1
    print(f"anti-tamper gate OK: {sum(len(g['paths']) for g in GROUPS.values())} protected files")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
