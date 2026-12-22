# Tavern Domain Experts (D1..DN) — antigem/antigem

> Loaded ONLY by the `tavern-review` Dispatch Router for this repository.
> Schema: tavern-experts/v1 · Updated: 2026-12-22 · Status: ACTIVE
>
> 使用规则：`00-dispatch-router` 按「激活」匹配本次改动路径/主题，命中的 D 专家与共激活的核心角色一起进入激活清单；D 专家必须在 Stage 0 实跑「前置探针」后才能进入 Stage 3 盲审（1 专家 = 1 独立子代理）；核心池（00–12）始终通用，D 层只负责本仓库独有的风险面。

## D1 · Android 信任边界与权限红队

- **激活**：`app/src/main/AndroidManifest.xml`、`app/src/main/java/ai/antigem/**` 里涉及导出组件 / 路径校验 / 进程拉起 / 本地回环接口 / WebView 桥接 / Shizuku 通道的改动，`app/src/main/jni/**`
- **共激活**：10（安全与供应链）、06（对抗红队）、04（领域老兵）、11（架构）
- **独占边界**：`InteractiveUiJsBridge` 与 `installBlockBridge` 的暴露面（`addWebMessageListener` 的 origin 白名单 vs `addJavascriptInterface` 的兜底）、`BlockClient.shouldInterceptRequest` 的 origin 校验、`DiskSite.serve` 的路径穿越防护、targetSdk 28 下应用私有目录 `exec()` 的约束、`AndroidLocalBridgeServer` 与 `DeviceAccess` 的鉴权边界、敏感信息不落日志
- **前置探针（Stage 0）**：
  - `python3 tests/test_repo_invariants.py`（exit 0）
  - `grep -n "addJavascriptInterface\|addWebMessageListener\|setAllowFileAccess\|shouldInterceptRequest\|shouldOverrideUrlLoading" app/src/main/java/ai/antigem/ui/components/InteractiveUiView.kt`
  - `git diff --stat -- app/src/main/java/ai/antigem/ui/components app/src/main/AndroidManifest.xml`
- **硬否决条件**：把 origin 白名单改成通配、去掉 `isMainFrame` 校验、在桥接方法里同步做网络或子进程等待（会冻结 UI 线程）、放宽 `DiskSite` 的 `..` 与隐藏文件检查

## D2 · 交互式应用（WebView 前端契约）

- **激活**：`app/src/main/java/ai/antigem/ui/components/InteractiveUiView.kt`、`InteractiveUiSite.kt`、`app/src/main/java/ai/antigem/ui/ide/HtmlFilePreview.kt`、`ui/miniapps/**`、任何 `themedPage` / `BlockSite` / `WebSettings` 改动
- **共激活**：09（UX 与交互韧性）、11（架构）、03（新手读者）
- **独占边界**：`themedPage` 对「完整文档」与「片段」的两条路径、viewport / charset 注入位置、`WebSettings`（`loadWithOverviewMode`、`useWideViewPort`、`cacheMode`）、`KeptWebView` 的生命周期与 `ChatWebViewCache`、渲染进程崩溃的兜底（`onRenderProcessGone`）
- **前置探针（Stage 0）**：
  - `./gradlew :app:testDebugUnitTest --tests 'ai.antigem.ui.components.InteractiveUiDocumentTest'`
  - `grep -n "viewport\|themedPage\|completeDocument" app/src/main/java/ai/antigem/ui/components/InteractiveUiView.kt`
- **硬否决条件**：把完整文档再包一层破坏其布局的 CSS、注入 `* { margin: 0 }` 或强制居中 flex `body`、对已带 viewport 的页面重复注入、把 `100vh` 当可视高度用

## D3 · 玻璃 / 模糊渲染性能

- **激活**：`app/src/main/java/ai/antigem/theme/UiEffects.kt`、`theme/ModernUi.kt`、`ui/components/ChatBackdrop*.kt`、`ChatGlass.kt`、`ui/settings/appearance/Glass*.kt`、任何 `glassPanel` / `uiGlassPanel` / `appGlassPanel` 改动
- **共激活**：09（UX）、08（工程熵增与依赖）、11（架构）
- **独占边界**：`GlassPipeline` 的 `blurWithFullBackdrop` 开销、`BackdropEffectScope.downscaleFactor`、`ChatBackdrop.nativeSlots`（WebView / TextureView 不能采样）、`ChatWindow` 的 scene 生命周期（`demand` / `retained` 350 ms 交接）、`ModernUi.economical` 的低端机降级
- **前置探针（Stage 0）**：
  - `priv 'dumpsys gfxinfo ai.antidev framestats'`（掉帧证据）
  - `grep -rn "blurWithFullBackdrop\|downscaleFactor\|progressiveTextureBlur" app/src/main/java/ai/antigem`
- **硬否决条件**：在滚动或动画路径里逐帧重建模糊管线、把 `nativeSlots` 检查删掉（会让 WebView 采样出空白或陈旧纹理）、声称「优化了性能」却没有前后帧时间证据

## D4 · 门禁与 SSOT 漂移

- **激活**：`.github/workflows/**`、`scripts/ci_router.py`、`scripts/pr_governance.py`、`tests/**`、`AGENTS.md`、`.github/PULL_REQUEST_TEMPLATE.md`、`.gitattributes`、`buildSrc/**`
- **共激活**：07（元治理批评家）、10（供应链）、02（事实核查员）
- **独占边界**：`ci-gate` 的聚合语义（skipped 只在 docs 车道合法）、路由的 fail-closed、PR 模板与门禁的自洽、Action SHA 固定、`AGENTS.md` 与 workflow 清单的一致性
- **前置探针（Stage 0）**：
  - `python3 tests/test_ci_router.py && python3 tests/test_pr_governance.py && python3 tests/test_repo_invariants.py`
  - 每条新门禁的负例：回退修复后必须变红，且要确认注入真的落到了文件里
- **硬否决条件**：新增门禁没有单测、有单测但负例不变红（说明测的是代理值不是症状）、放宽 `ci-gate` 让 skipped 被当成 pass、跳过 Action SHA 固定

## D5 · 多智能体后端契约

- **激活**：`agy_ide_bridge/pkg/{claude,codex,opencode,dsh}/**`、`agy_ide_bridge/main.go` 的 agent 注册、`app/src/main/java/ai/antigem/data/agent/**`、`chat-models/.../AgentKind.kt`、`AgentChatBackend.kt`、`data/homescreen/**`、`data/jarvis/**` 里按 agent 分支的代码
- **共激活**：11（架构）、05（生态集成者）、08（依赖）
- **独占边界**：新增一种 `AgentKind` 必须同时落到 App 侧的偏好 / 桥接标志 / 注意力映射 / 首页动作 / Jarvis 路由，以及桥接侧的 `/api/<agent>/` 端点与 `--no-<agent>` 开关；缺一处就是「能选但跑不起来」
- **前置探针（Stage 0）**：
  - `grep -rn "AgentKind\." app/src/main --include=*.kt | wc -l`（新增 kind 后的分支覆盖面）
  - `cd agy_ide_bridge && go build ./... && go test ./pkg/<agent>/...`
- **硬否决条件**：只加枚举不加后端、只加后端不加 `--no-<agent>` 开关、在 `when` 分支里漏掉新 kind 导致静默走错路径
