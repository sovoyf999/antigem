<!--
PR 标题必须是英文 Conventional Commits：
  <type>(scope): <English description>
  例：fix(ui): add the missing viewport to whole-document html_app pages

正文结构：顶部折叠的中文摘要（<details><summary>简体中文</summary>）+ 英文正文
+ Tracking（Closes #N / Refs: #N / Tracking: none）+ Verification 勾选清单。
旧的 `## 简体中文` 标题已废弃，scripts/pr_governance.py 会拒绝。
-->

<details>
<summary>简体中文</summary>

### 摘要
- 说明本 PR 解决的问题、核心改动及影响范围。

### 验证
- 列出实际执行的本地门禁命令与结果。

</details>

## Summary

- What changed and why.

## Tracking

<!-- Use exactly one of: Closes #N / Refs: #N / Tracking: none -->
Tracking: none

## Verification

- [ ] 已运行相关单元测试与门禁并记录真实结果
- [ ] 改动涉及工作流时已核对 permissions / timeout-minutes / Action SHA pin / persist-credentials: false
- [ ] 未提交密钥、APK、keystore 或构建产物
- [ ] 新增门禁自带单测，并已用负例验证（回退修复后门禁变红）
