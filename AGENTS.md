
## For every AI agent (all models)
- For work in the [multiplatform and Device Link roadmap](docs/multiplatform_guide/README.md#verification-permissions), the user grants standing permission to compile Kotlin and run automated tests that require no installation. The user handles installs.
- Outside that exception, do not run compile checks, builds, tests, lint, Gradle tasks, installs or other verification commands unless the user explicitly requests that specific action in the current prompt. Such permission applies only to that prompt.
- Never use emulator in the system for testing(only if user said you in prompt to start and run inside)
- Project notes & deferred fixes live in `notes.md`; check it for known follow-up items and add future deferred-fix notes there when asked.

### Keep the built-in /antigem guide current
- The Android build packages `skills/antigem/SKILL.md` and its references from `generateSettingsIndex`. Settings labels, hints, keywords and paths come from the existing search tags and page enums. Keep those accurate. Never edit generated assets.
- When adding or changing a user-facing workflow, shortcut, prerequisite or troubleshooting step that the settings index cannot describe, update `app/src/main/guide/app.md` in the same change. Use a short topic heading and concrete steps with the labels users see. Leave out credentials, account data, project paths and personal settings.
- When changing how Settings pages or parents are declared, keep `buildSrc/src/main/kotlin/ai/antigem/guide/GuideWriter.kt` aligned with the search breadcrumbs.

### Eta chat UI reference
- For Eta visual or interaction work, read `docs/eta_ui_guide/PROGRESS.md` and the relevant phase. Compare against the actual [pinned Eta source](https://github.com/Mangi-11/Eta/tree/0fbbd4b0b1a3559815bbc3f2cb830db529775e95) in `.references/Eta/` before choosing measurements, materials, icons or motion. This local checkout is ignored by Git and is for reference only.
- Under `.references/Eta/app/src/main/kotlin/io/github/mangi/eta/ui/`, start with `app/AgentAppShell.kt`, `components/TopBarBackdrop.kt` and `components/AgentModelPicker.kt` for the header. See `components/GlassBackdrop.kt`, `components/chat/AgentChatBody.kt` and `components/chat/AgentChatInputBar.kt` for the empty and populated chat backdrops, footer gradient and input glass.
- Keep AntiGem's project and agent controls and its taller editor as specified in the guide. Record adaptations and source attribution in the phase log.

### Settings design for every page and subpage
- Read [Settings design rules](docs/eta_ui_guide/08-settings/design.md) before changing Settings UI. Follow [8.alpha](docs/eta_ui_guide/08-settings/alpha.md) for Appearance and Chat & navigation. These rules supersede the earlier nested tile and summary designs.
- Match `SettingsHome` at every depth. Use shared card colors, spacing, plain 24 dp outline icons with no tile or colored background, and title-only links with a mirrored chevron. No subtitle, description, value or badge on a link. Keep search context in search.
- Put every option, checkbox, switch, choice, slider, reorder item, action and subsection in a grouped card, including single rows. Use theme roles for controls and actions. Keep previews small, clearly labeled, local to the choice and free of real side effects. Preserve necessary warnings, accessibility, search targets and caller history.

### Settings search: tag every new Settings row
Settings has a search (`app/src/main/java/ai/antigem/ui/settings/search/`). Pages are found automatically (the
`SettingsSection` enum and the agents' sub-page enums); a single row is found only when it is tagged.
When you add a row to any Settings page (switch, slider, choice, text field, action button, card title), tag it where
it is written, with the same `L.…` title text the row shows:

```kotlin
SearchableSetting(SettingsSection.TERMINAL, L.a.b.title, hint = L.a.b.description, keywords = "other words") {
    MyRow(title = L.a.b.title, …)
}
// or, when the row takes a modifier:
modifier = Modifier.searchableSetting(SettingsSection.TERMINAL, L.a.b.title)
```

- Arguments must be plain: `SettingsSection.X` (the page that shows the row), `L.a.b.c` texts (no L functions with
  `{placeholders}`, no templates, no variables), string literals for `keywords` / `page` / `jarvis`.
- Claude Code / OpenCode / Codex / DeepSeek Harness sub-pages: section `CLAUDE_PAGE` (`OPENCODE_PAGE`, `CODEX_PAGE`,
  `DSH_PAGE`) plus `page = "ENUM_NAME"`. `jarvis = "key"` only for a key of JarvisMcp's `settings` list (search then
  shows its value, a switch for true/false ones).
- No separate search file and no extra en.json text: the `generateSettingsIndex` build task writes the index from these
  tags and stops the build on a wrong argument (it names the file and line).
- Don't tag rows of user data (each server, theme, plugin) or rows that only open another page. Full notes:
  `ui/settings/search/SettingsSearchApi.kt`.

### Known upstream test failures (not ours to hide)

Two suites fail on a clean checkout of `main`, before any change in this repository:

- `CodexTranscriptTest` — its fixtures under `app/src/test/resources/codex/` are not
  committed, so `classLoader.getResource(…)!!` throws an NPE at line 26.
- `TermuxRelocationTest.generatedScriptsAreValidShell` — it shells out to `sh -n` and
  `bash -n`, which the CI runner's minimal environment does not provide for these
  generated scripts.

CI runs the whole suite and fails on them. **Do not** silence them with `|| true`,
`@Ignore`, or a filter that hides other failures: the fix is to commit the fixtures and
make the shell check hermetic. Until then the Android job's unit-test step is red for a
reason that predates this repository's governance work, and `ci-gate` reports it as such
rather than pretending the suite passed.

## Repository governance (mechanical gates, not promises)

The rules below are enforced by scripts under `scripts/` and their unit tests under `tests/`. Run them before a PR;
CI runs the same ones, and a red gate blocks the merge. A gate that is not covered by a test is not a gate.

### Gates and where they live

| Gate | Script | Its tests |
| --- | --- | --- |
| CI path routing (docs fast path, fail-closed) | `scripts/ci_router.py` | `tests/test_ci_router.py` |
| PR title and body contract | `scripts/pr_governance.py` | `tests/test_pr_governance.py` |
| Repository invariants (workflow SHA pins, permissions, docs drift) | — | `tests/test_repo_invariants.py` |
| Anti-tamper (frozen manifest + PR diff vs base, label `allow-gate-edit`) | `scripts/check_anti_tamper.py` | `tests/test_check_anti_tamper.py` |

Run every gate locally with:

```sh
python3 tests/test_ci_router.py
python3 tests/test_pr_governance.py
python3 tests/test_repo_invariants.py
python3 tests/test_check_anti_tamper.py
python3 scripts/check_anti_tamper.py
```

**Changing a gate or the workflow needs the `allow-gate-edit` label.** The protected files and their
SHA-256 live in `scripts/frozen-manifest.json`. After you edit any of them, run
`python3 scripts/check_anti_tamper.py --write` and commit the refreshed manifest in the same PR — a PR
with the label that forgets this turns `main` red after merge (the plan with the label is only a pass
for that PR).

### Workflows

Every workflow in `.github/workflows/` is listed here; the invariant test fails if one is missing or unlisted.

- `ci.yml` — the main gate. `route` classifies the changed paths, `governance` runs the gate tests, `go` builds and
  tests the Go bridge and the network interceptor, `android` runs the JVM unit tests and assembles the debug APK, and
  `ci-gate` aggregates them. **`ci-gate` is the only required status check.**
- `release.yml` — builds and publishes a tagged release when `version.json` changes on `main`.
- `website.yml` — builds and deploys the website.
- `downloads.yml` — refreshes the README download chart.
- `issue-needs-info.yml` — closes issues that asked for details and got none.

### The rules a change must follow

1. **Mechanical gates over promises.** Run every available lint / test / build / gate before delivering, and paste the
   real output. Separate what actually ran from what was blocked by the environment.
2. **Zero silent bypass.** No `.skip`, `|| true`, weakened assertions or downgraded semantics to hide a failure. A new
   gate ships with its own test **and a negative test**: revert the fix, confirm the gate goes red.
3. **Test the symptom, not a proxy.** Assert what the user sees or the contract promises, not an intermediate value
   that happens to be correct while the bug is present.
4. **SSOT anti-drift.** Code, docs, registries and the scripts that check them change in the same PR. A large change
   lands an ADR first (`docs/adr/` or `docs/DECISIONS.md`).
5. **Separate branches.** Branch from the latest `origin/main`; never push to `main` directly. Split soft PRs (docs,
   templates) from hard PRs (code, CI, scripts, security).
6. **English Conventional Commits.** `feat:` / `fix:` / `ci:` / `docs:` / `refactor:`. A CI speed-up is `ci:`, not
   `perf:`.
7. **Supply chain pinned.** Every third-party action is pinned to a 40-character commit SHA with least-privilege
   `permissions:` (default `contents: read`). `pull_request_target` never runs untrusted code.
8. **PR body is bilingual and folded.** A `<details><summary>简体中文</summary> … </details>` block at the top, then
   English `## Summary`, `## Tracking` and `## Verification`. The English sections contain no Chinese characters.

### Failure modes this repository has already hit

- **A gate that asserts a proxy passes while the bug ships.** Adding a viewport check that only counts `<meta>` tags
  would pass even if the tag were outside `<head>`. Assert the rendered result or the contract, and prove the gate
  fails when the fix is reverted.
- **A negative test that never goes red because the injection missed.** When verifying a gate, confirm the mutation
  actually applied (diff the file), then confirm the test turns red. An unchanged file after an "injection" is a false
  green.
- **A gate whose test passes for the wrong reason.** A title test that rejects Chinese text because the title is also
  not a Conventional Commit proves nothing about the Chinese rule; isolate one rule per assertion and check the failure
  message names that rule.

### Known upstream test failures (not ours to hide)

Two suites fail on a clean checkout of `main`, before any change in this repository:

- `CodexTranscriptTest` — its fixtures under `app/src/test/resources/codex/` are not
  committed, so `classLoader.getResource(…)!!` throws an NPE at line 26.
- `TermuxRelocationTest.generatedScriptsAreValidShell` — it shells out to `sh -n` and
  `bash -n`, which the CI runner's minimal environment does not provide for these
  generated scripts.

CI runs the whole suite and fails on them. **Do not** silence them with `|| true`,
`@Ignore`, or a filter that hides other failures: the fix is to commit the fixtures and
make the shell check hermetic. Until then the Android job's unit-test step is red for a
reason that predates this repository's governance work, and `ci-gate` reports it as such
rather than pretending the suite passed.
