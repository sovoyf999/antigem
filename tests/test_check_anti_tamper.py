#!/usr/bin/env python3
"""Self-test for scripts/check_anti_tamper.py (stdlib only).

A gate that quietly stops working is worse than no gate: it gives the illusion
of having checked. So this does not read the script's source — it builds a
throwaway fake repo, really edits a file, really runs the script, and checks
that it turns red.

Run: python3 tests/test_check_anti_tamper.py
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REAL_SCRIPT = os.path.join(HERE, "..", "scripts", "check_anti_tamper.py")

# Files the fake repo protects. Kept small; the real list lives in the script.
FAKE_FILES = {
    "scripts/ci_router.py": "# router\n",
    "scripts/pr_governance.py": "# pr gate\n",
    "AGENTS.md": "# agents\n",
    ".github/workflows/ci.yml": "name: CI\n",
}


def make_repo() -> str:
    d = tempfile.mkdtemp(prefix="at-test-")
    for rel, body in FAKE_FILES.items():
        p = os.path.join(d, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "w", encoding="utf-8") as fh:
            fh.write(body)
    os.makedirs(os.path.join(d, "scripts"), exist_ok=True)
    shutil.copyfile(REAL_SCRIPT, os.path.join(d, "scripts", "check_anti_tamper.py"))
    return d


def run(repo: str, *args: str, env_extra: dict | None = None) -> subprocess.CompletedProcess:
    env = dict(os.environ)
    env.pop("GITHUB_EVENT_PATH", None)
    env.pop("GITHUB_BASE_SHA", None)
    if env_extra:
        env.update(env_extra)
    return subprocess.run(
        [sys.executable, os.path.join(repo, "scripts", "check_anti_tamper.py"), *args],
        cwd=repo, capture_output=True, text=True, env=env,
    )


def event_with_labels(repo: str, labels: list[str], base: str = "") -> str:
    path = os.path.join(repo, "event.json")
    payload = {"pull_request": {"labels": [{"name": l} for l in labels], "base": {"sha": base}}}
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh)
    return path


class AntiTamperTest(unittest.TestCase):
    def setUp(self):
        self.repo = make_repo()
        self.addCleanup(shutil.rmtree, self.repo, True)

    def test_missing_manifest_fails(self):
        r = run(self.repo)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("frozen-manifest.json", r.stderr + r.stdout)

    def test_write_then_check_passes(self):
        self.assertEqual(run(self.repo, "--write").returncode, 0)
        r = run(self.repo)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_modifying_a_protected_file_fails_without_label(self):
        run(self.repo, "--write")
        with open(os.path.join(self.repo, "AGENTS.md"), "a", encoding="utf-8") as fh:
            fh.write("tampered\n")
        r = run(self.repo)
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("AGENTS.md", r.stdout)

    def test_label_releases_the_change(self):
        run(self.repo, "--write")
        with open(os.path.join(self.repo, "AGENTS.md"), "a", encoding="utf-8") as fh:
            fh.write("tampered\n")
        ev = event_with_labels(self.repo, ["allow-gate-edit"])
        r = run(self.repo, env_extra={"GITHUB_EVENT_PATH": ev})
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_rewrite_needs_the_label_in_a_pr(self):
        ev = event_with_labels(self.repo, [])
        r = run(self.repo, "--write", env_extra={"GITHUB_EVENT_PATH": ev})
        self.assertEqual(r.returncode, 1, "a PR without the label must not rewrite the baseline")

    def test_editing_file_and_manifest_together_is_caught_by_the_diff_layer(self):
        run(self.repo, "--write")
        subprocess.run(["git", "init", "-q"], cwd=self.repo, capture_output=True)
        subprocess.run(["git", "add", "-A"], cwd=self.repo, capture_output=True)
        subprocess.run(["git", "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-qm", "base"],
                       cwd=self.repo, capture_output=True, text=True)
        base = subprocess.run(["git", "rev-parse", "HEAD"], cwd=self.repo, capture_output=True, text=True).stdout.strip()
        # An attacker edits a gate AND rewrites the manifest so the hashes agree again...
        with open(os.path.join(self.repo, "scripts", "ci_router.py"), "a", encoding="utf-8") as fh:
            fh.write("# loosened\n")
        run(self.repo, "--write")
        subprocess.run(["git", "add", "-A"], cwd=self.repo, capture_output=True)
        subprocess.run(["git", "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-qm", "loosen"],
                       cwd=self.repo, capture_output=True, text=True)
        # ...then opens a PR without the label. The hash layer is satisfied; the diff layer must not be.
        ev = event_with_labels(self.repo, [], base=base)
        r = run(self.repo, env_extra={"GITHUB_EVENT_PATH": ev})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("ci_router.py", r.stdout)
        self.assertIn("frozen-manifest.json", r.stdout)

    def test_changed_file_vs_base_fails_without_label(self):
        run(self.repo, "--write")
        subprocess.run(["git", "init", "-q"], cwd=self.repo, capture_output=True)
        subprocess.run(["git", "add", "-A"], cwd=self.repo, capture_output=True)
        subprocess.run(["git", "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-qm", "base"],
                       cwd=self.repo, capture_output=True, text=True)
        base = subprocess.run(["git", "rev-parse", "HEAD"], cwd=self.repo, capture_output=True, text=True).stdout.strip()
        with open(os.path.join(self.repo, "scripts", "ci_router.py"), "a", encoding="utf-8") as fh:
            fh.write("# changed\n")
        subprocess.run(["git", "add", "-A"], cwd=self.repo, capture_output=True)
        subprocess.run(["git", "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-qm", "change"],
                       cwd=self.repo, capture_output=True, text=True)
        ev = event_with_labels(self.repo, [], base=base)
        r = run(self.repo, env_extra={"GITHUB_EVENT_PATH": ev})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("ci_router.py", r.stdout)

    def test_list_shows_state(self):
        run(self.repo, "--write")
        r = run(self.repo, "--list")
        self.assertEqual(r.returncode, 0)
        self.assertIn("ok", r.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
