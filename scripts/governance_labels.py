#!/usr/bin/env python3
"""Create or update the repository's governance labels (stdlib only).

Default is a dry run. ``--apply`` is the only path that calls ``gh``.

Usage:
    python3 scripts/governance_labels.py                 # print the plan
    python3 scripts/governance_labels.py --apply --repo sovoyf999/antigem
"""
from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys

LABELS = [
    {"name": "human:architecture", "color": "B60205", "description": "架构或高风险决策；Agent 不得自动认领"},
    {"name": "agent:ready", "color": "0E8A16", "description": "规格已锁死、可验证；允许 Agent 自主执行"},
    {"name": "lane:agent-1", "color": "1D76DB", "description": "并发车道 1（独占）"},
    {"name": "lane:agent-2", "color": "5319E7", "description": "并发车道 2（独占）"},
    {"name": "lane:agent-3", "color": "0052CC", "description": "并发车道 3（独占）"},
    {"name": "lane:agent-4", "color": "006B75", "description": "并发车道 4（独占）"},
    {"name": "status:in-progress", "color": "FBCA04", "description": "正在推进"},
    {"name": "status:blocked", "color": "D93F0B", "description": "被依赖或审批阻塞"},
    {"name": "track:docs-tests", "color": "C5DEF5", "description": "纯文档、单测与脚本；不触碰核心源码与冻结配置"},
    {"name": "track:no-seed", "color": "C5DEF5", "description": "与历史遗留代码解耦、优先认领"},
    {"name": "allow-gate-edit", "color": "F9D0C4", "description": "允许修改门禁、工作流等治理文件"},
    {"name": "stage0-break-glass", "color": "D93F0B", "description": "冻结核心路径的紧急破窗标签，仅人工可加"},
    {"name": "review:security", "color": "B60205", "description": "涉及信任边界、桥接暴露面或权限，需安全评审"},
    {"name": "review:ci", "color": "1D76DB", "description": "涉及 CI、门禁或路由，需治理评审"},
    {"name": "impact:breaking", "color": "D93F0B", "description": "破坏兼容性的改动（包名、数据格式、协议）"},
]


def build_commands(repo: str) -> list[list[str]]:
    cmds: list[list[str]] = []
    for label in LABELS:
        cmds.append([
            "gh", "label", "create", label["name"],
            "--color", label["color"],
            "--description", label["description"],
            "--force",
            "--repo", repo,
        ])
    return cmds


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Create the governance labels (dry run by default).")
    parser.add_argument("--apply", action="store_true", help="actually call gh (default: print the plan)")
    parser.add_argument("--repo", default="", help="owner/name (default: the current repository)")
    args = parser.parse_args(argv)

    repo = args.repo
    if not repo and args.apply:
        out = subprocess.run(["gh", "repo", "view", "--json", "nameWithOwner", "-q", ".nameWithOwner"],
                             capture_output=True, text=True)
        if out.returncode != 0:
            print(f"governance_labels: cannot resolve the repository: {out.stderr.strip()}", file=sys.stderr)
            return 2
        repo = out.stdout.strip()

    cmds = build_commands(repo or "<owner>/<repo>")

    if not args.apply:
        print(json.dumps({"labels": LABELS}, ensure_ascii=False, indent=2))
        print(f"\n{len(cmds)} label(s). Re-run with --apply to create them.", file=sys.stderr)
        return 0

    if not shutil.which("gh"):
        print("governance_labels: gh is not installed", file=sys.stderr)
        return 2

    failures = 0
    for cmd in cmds:
        result = subprocess.run(cmd, capture_output=True, text=True)
        if result.returncode != 0:
            failures += 1
            print(f"FAILED: {' '.join(cmd)}\n  {result.stderr.strip()}", file=sys.stderr)
    if failures:
        print(f"governance_labels: {failures} label(s) failed", file=sys.stderr)
        return 1
    print(f"governance_labels: {len(cmds)} label(s) applied to {repo}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
