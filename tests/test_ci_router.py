#!/usr/bin/env python3
"""Unit tests for scripts/ci_router.py (stdlib only; run by CI and locally).

Run: python3 tests/test_ci_router.py
"""
from __future__ import annotations

import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "scripts"))

import ci_router  # noqa: E402


class ClassifyTest(unittest.TestCase):
    def test_documentation_paths_are_docs(self):
        for p in ["docs/adr/0001-x.md", "README.md", "CHANGELOG.md", "notes.md",
                  "user_docs/faq.md", "mini_app_docs/a.md", "LICENSE",
                  ".github/ISSUE_TEMPLATE/1-bug_report.yml"]:
            self.assertEqual(ci_router.classify(p), "doc", p)

    def test_code_paths_are_full(self):
        for p in ["app/src/main/java/ai/antigem/MainActivity.kt",
                  "agy_ide_bridge/main.go", "chat-engine/src/main/kotlin/X.kt",
                  "app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts",
                  "gradle/libs.versions.toml", "version.json", "buildSrc/src/main/kotlin/X.kt"]:
            self.assertEqual(ci_router.classify(p), "full", p)

    def test_control_plane_is_always_full_even_if_it_looks_like_docs(self):
        # The router cannot vouch for its own inputs or the CI that runs it.
        for p in [".github/workflows/ci.yml", "scripts/ci_router.py", "tests/test_ci_router.py",
                  "tools/x.mjs", "gradlew", "gradle.properties"]:
            self.assertEqual(ci_router.classify(p), "full", p)

    def test_unknown_path_fails_closed(self):
        for p in ["random.txt", "a/b/c", "", "./"]:
            self.assertEqual(ci_router.classify(p), "full", repr(p))

    def test_leading_dot_slash_is_stripped(self):
        self.assertEqual(ci_router.classify("./README.md"), "doc")
        self.assertEqual(ci_router.classify("./app/x.kt"), "full")


class RouteTest(unittest.TestCase):
    def test_docs_only_pr_uses_light_lane(self):
        r = ci_router.route(["README.md", "docs/a.md"], "pull_request", "refs/pull/1/head")
        self.assertEqual(r["mode"], "docs")
        self.assertFalse(r["run_heavy"])
        self.assertEqual(r["docs"], ["README.md", "docs/a.md"])

    def test_any_code_path_forces_the_full_lane(self):
        r = ci_router.route(["README.md", "app/src/main/java/ai/antigem/A.kt"], "pull_request")
        self.assertEqual(r["mode"], "full")
        self.assertTrue(r["run_heavy"])
        self.assertEqual(r["full_paths"], ["app/src/main/java/ai/antigem/A.kt"])

    def test_main_push_is_always_full(self):
        r = ci_router.route(["README.md"], "push", "refs/heads/main")
        self.assertEqual(r["mode"], "full")

    def test_manual_dispatch_is_always_full(self):
        r = ci_router.route(["README.md"], "workflow_dispatch", "refs/heads/main")
        self.assertEqual(r["mode"], "full")

    def test_empty_change_set_fails_closed(self):
        r = ci_router.route([], "pull_request")
        self.assertEqual(r["mode"], "full", "an unknown diff must never take the fast path")

    def test_reasons_are_always_present(self):
        for files, event in [(["README.md"], "pull_request"), (["a.kt"], "pull_request"), ([], "push")]:
            r = ci_router.route(files, event)
            self.assertTrue(r["reasons"], (files, event))


if __name__ == "__main__":
    unittest.main(verbosity=2)
