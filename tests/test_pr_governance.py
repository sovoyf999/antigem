#!/usr/bin/env python3
"""Unit tests for scripts/pr_governance.py (stdlib only).

Run: python3 tests/test_pr_governance.py
"""
from __future__ import annotations

import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "scripts"))

import pr_governance as g  # noqa: E402

GOOD_BODY = """<details>
<summary>简体中文</summary>

### 摘要
- 修复了交互式应用的 viewport。

</details>

## Summary

- Add the missing viewport to whole-document html_app pages.

## Tracking

Tracking: none

## Verification

- [ ] Unit tests and gates were run and their real output recorded
"""


class TitleTest(unittest.TestCase):
    def test_accepts_conventional_commits(self):
        for t in ["feat(ui): add viewport", "fix: keep layout", "ci: route docs prs", "docs: update agents"]:
            self.assertEqual(g.check(t, GOOD_BODY), [], t)

    def test_rejects_chinese_title(self):
        # Isolate the CJK rule: the title is otherwise a valid Conventional Commit,
        # so only the Chinese-character check can make it fail.
        problems = g.check("feat(ui): 修复了 viewport", GOOD_BODY)
        self.assertTrue(problems, "a Chinese title must fail")
        self.assertTrue(
            any("English" in p for p in problems),
            f"the failure must name the English-only rule, got: {problems}",
        )

    def test_rejects_non_conventional_title(self):
        self.assertTrue(g.check("Update stuff", GOOD_BODY))
        self.assertTrue(g.check("wip", GOOD_BODY))

    def test_rejects_empty_title(self):
        self.assertTrue(g.check("", GOOD_BODY))


class BodyTest(unittest.TestCase):
    def test_good_body_passes(self):
        self.assertEqual(g.check("feat(ui): x", GOOD_BODY), [])

    def test_missing_chinese_block_fails(self):
        body = GOOD_BODY.replace("<details>\n<summary>简体中文</summary>", "<details>\n<summary>中文</summary>")
        self.assertTrue(g.check("feat(ui): x", body))

    def test_missing_sections_fail(self):
        for heading in ("## Summary", "## Tracking", "## Verification"):
            body = GOOD_BODY.replace(heading, "## SomethingElse")
            self.assertTrue(g.check("feat(ui): x", body), heading)

    def test_chinese_in_english_summary_fails(self):
        body = GOOD_BODY.replace("- Add the missing viewport", "- 添加了缺失的 viewport")
        problems = g.check("feat(ui): x", body)
        self.assertTrue(problems, "Chinese text in `## Summary` must fail")
        self.assertTrue(
            any("Summary" in p for p in problems),
            f"the failure must name the Summary section, got: {problems}",
        )

    def test_tracking_must_be_one_known_line(self):
        for bad in ("Tracking: #12", "Closes #1\nRefs: #2", "Closes", "None"):
            body = GOOD_BODY.replace("Tracking: none", bad)
            self.assertTrue(g.check("feat(ui): x", body), bad)

    def test_tracking_accepts_issue_references(self):
        for good in ("Closes #12", "Refs: #3, #4", "Tracking: none"):
            body = GOOD_BODY.replace("Tracking: none", good)
            self.assertEqual(g.check("feat(ui): x", body), [], good)

    def test_verification_needs_a_checklist(self):
        body = GOOD_BODY.replace("- [ ] Unit tests and gates were run and their real output recorded", "ran them")
        self.assertTrue(g.check("feat(ui): x", body))


class SectionParseTest(unittest.TestCase):
    def test_section_stops_at_the_next_heading(self):
        sec = g._section(GOOD_BODY, "Tracking")
        self.assertIn("Tracking: none", sec)
        self.assertNotIn("Verification", sec)

    def test_missing_section_is_none(self):
        self.assertIsNone(g._section(GOOD_BODY, "Nope"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
