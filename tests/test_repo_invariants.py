#!/usr/bin/env python3
"""Repository invariants that must hold on every commit (stdlib only).

These are the cheap, mechanical checks that keep the repository from drifting:
they read files, never build. A failure names the file and the rule.

Run: python3 tests/test_repo_invariants.py
"""
from __future__ import annotations

import os
import re
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))


def read(rel: str) -> str:
    with open(os.path.join(ROOT, rel), encoding="utf-8") as fh:
        return fh.read()


def exists(rel: str) -> bool:
    return os.path.exists(os.path.join(ROOT, rel))


class WorkflowInvariants(unittest.TestCase):
    """Supply-chain rules from the governance contract."""

    def workflows(self) -> dict[str, str]:
        d = os.path.join(ROOT, ".github", "workflows")
        return {f: read(os.path.join(".github", "workflows", f))
                for f in sorted(os.listdir(d)) if f.endswith((".yml", ".yaml"))}

    def test_every_workflow_declares_permissions(self):
        for name, text in self.workflows().items():
            self.assertRegex(
                text, r"(?m)^permissions:",
                f"{name} must declare `permissions:` (least privilege)",
            )

    def test_third_party_actions_are_pinned_to_a_commit_sha(self):
        # `uses: owner/repo@v1` is mutable; a 40-hex SHA is not.
        for name, text in self.workflows().items():
            for m in re.finditer(r"(?m)^\s*-?\s*uses:\s*([^\s#]+)", text):
                ref = m.group(1)
                if ref.startswith("./") or ref.startswith("docker://"):
                    continue
                self.assertRegex(
                    ref, r"@[0-9a-f]{40}$",
                    f"{name}: action `{ref}` must be pinned to a 40-character commit SHA",
                )

    def test_no_pull_request_target_running_untrusted_code(self):
        for name, text in self.workflows().items():
            self.assertNotIn(
                "pull_request_target", text,
                f"{name} must not use pull_request_target to run untrusted code",
            )


class GovernanceFileInvariants(unittest.TestCase):
    def test_required_governance_files_exist(self):
        for rel in [
            "AGENTS.md",
            ".gitattributes",
            ".github/PULL_REQUEST_TEMPLATE.md",
            ".github/CODEOWNERS",
            "scripts/ci_router.py",
            "scripts/pr_governance.py",
            "scripts/check_anti_tamper.py",
            "scripts/frozen-manifest.json",
            "tests/test_ci_router.py",
            "tests/test_pr_governance.py",
        ]:
            self.assertTrue(exists(rel), f"missing governance file: {rel}")

    def test_gitattributes_pins_line_endings(self):
        text = read(".gitattributes")
        self.assertIn("text=auto", text)
        self.assertIn("eol=lf", text)

    def test_pr_template_matches_the_gate(self):
        """The template must already satisfy scripts/pr_governance.py, or every PR fails."""
        sys.path.insert(0, os.path.join(ROOT, "scripts"))
        import pr_governance

        template = read(".github/PULL_REQUEST_TEMPLATE.md")
        problems = pr_governance.check("feat(scope): template self-check", template)
        self.assertEqual(problems, [], f"the PR template fails its own gate: {problems}")


class DocumentedGateInvariants(unittest.TestCase):
    """Every gate that runs must be mentioned in AGENTS.md (docs cannot drift)."""

    def test_agents_md_mentions_every_gate_script(self):
        agents = read("AGENTS.md")
        for script in ["ci_router.py", "pr_governance.py", "check_anti_tamper.py", "test_repo_invariants.py"]:
            self.assertIn(script, agents, f"AGENTS.md must mention {script}")

    def test_every_workflow_is_listed_in_agents_md(self):
        agents = read("AGENTS.md")
        d = os.path.join(ROOT, ".github", "workflows")
        for f in sorted(os.listdir(d)):
            if f.endswith((".yml", ".yaml")):
                self.assertIn(f, agents, f"AGENTS.md must list the workflow {f}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
