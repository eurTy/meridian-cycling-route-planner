# Meridian · 研发过程性思维链与过渡包归档记录

> 整理日期：2026-12-31 · 覆盖周期：2026-12-26 至 2026-12-31（`v1.2.0-beta.1` → `v1.3.0-beta.1` / Android `0.5.0-beta.1`）  
> 目的：在清理本地冗余构建目录与过渡安装包前，集中保留研发演进脉络、决策取舍、包体去重证据与产物 SHA-256，供后续回溯复盘。

---

## 一、研发演进主线（关键节点与思维链）

```mermaid
flowchart LR
  A["v1.2.0-beta.1 (11c7d05)<br/>M1-M4 双端闭环"] --> B["1.3.0-beta.1 初版 (14ce6f3)<br/>契约护栏 + 换乘/接道修复 + CI"]
  B --> C["v5 接力修订 (9af037b / 9a37ec6)<br/>分段来源保留 + 编号导航课程"]
  C --> D["术语与布局统一 (0e36af6 / 40dde7c)<br/>全局用词 + 固定顶栏底栏"]
  D --> E["Strava 初接与修复 (ec8a3a7 → 07aa1d0)<br/>独立授权 / 上传批次 / 限流恢复"]
  E --> F["Android Strava 直唤三连 (597c96c → 0ced7c6)<br/>直唤授权 → 路线页 → 历史活动上传"]
  F --> G["工程收口与 CI 转绿 (2026-12-31)<br/>工作区清理 + 2m 接缝修复 + 文档统一"]
```

### 1. 基线重构与跨端契约护栏（`11c7d05` → `14ce6f3`，2026-12-29）
- **遇到的问题**：桌面与 Android 并行演进后，出现实验布局分叉、高德候选轨迹被自动补线掩盖断点、换乘路书往返丢信息、以及 CI 缺乏跨端契约校验。
- **决策与做法**：
  - 将共享 BRouter 瓦片网格计算下沉到共享模块（`0ec88a1`），隐藏双端实验布局入口锁定经典布局（`d69fbf1`）。
  - 补齐 `LICENSE`、`.env.example` 与强制源码校验（`c19cd02`、`4f586bb`）。
  - 先写修复前回归固定 G01–G12 共享路线契约（`4b71589`、`2d55d48`、`8ad72f4`、`ff7cda2`），搭建双端 CI（`cb84312`、`0338bbf`）。
  - 逐项修复换乘有损写入（`33cc04f`）、GPX 分段/补水提示（`03170f7`）、高德原始轨迹与未验证接道拦截（`ddd8097`）及 Android 断网导入 RD5 回调（`bf9a3bb`）。
  - **已知遗留**：`ddd8097` 提交说明中已记录 G06/G08 共 5 项 2 m 接缝累积里程回归待后续处理（已于 2026-12-31 收口修复）。
  - 升版至桌面 `1.3.0-beta.1` / Android `0.5.0-beta.1`（`versionCode 5`，`14ce6f3`）。

### 2. 定向配对、分段接力与路线库修订（`9f7d7c4` → `9a37ec6`，2026-12-29 晚）
- **遇到的问题**：多设备场景下缺乏明确目标手机定向回执，Android 保存路线时丢失各段算路来源，按途经点分段分享码表后顶部里程/爬升未同步反映当前选中段。
- **决策与做法**：
  - 定向手机配对与持久化落库回执（`fa6385c`），按原生瓦片覆盖分组离线缓存并强制手动确认下一批（`8027560`）。
  - 显式换乘组与编号导航课程接力（`a7cfd3d`），保存路线时保留每段算路来源（`9af037b`）。
  - 短冒烟发现切段后顶部读数未更新，最小热修补齐选中接力段里程和爬升（`9a37ec6`）。

### 3. 全局 UI 术语去口语化与方案 A 工作台固定布局（`0e36af6` → `13181c4`，2026-12-29 深夜 ~ 12-30 凌晨）
- **遇到的问题**：界面残留“发到手机”“发给码表”“其他 App”“路书/草稿”等讨论口语，且规划面板长途经点列表滚动时会把顶部操作和底部主按钮卷走。
- **决策与做法**：
  - 双端全局统一正式术语：「发送至手机」「发送至码表」「发送下一段」「重新发送」「其他应用」「路线」「路线库」「当前规划」，并展示核验后回执详情（`0e36af6`）。
  - 固定规划操作栏与双按钮底栏，仅滚动途经点列表（`40dde7c`、`13181c4`）。
  - **遗留小债**：`13181c4` 调整按钮文案后未同步更新 `workspace-layout.test.ts` 中对旧词「连接手机」「路线与副本」的断言（已于 2026-12-31 修复）。

### 4. Strava 独立授权闭环、批次安全与手绘段保真（`ec8a3a7` → `07aa1d0`，2026-12-30 凌晨）
- **遇到的问题**：骑行历史同步与规划路线导出缺乏端到端 Strava 自动化闭环，同时 GPX 手绘段编辑/反转会丢失中间轨迹与断段，限流后存在跳过未发出骑行的风险。
- **决策与做法**：
  - 桌面与 Android 接入独立 Strava 回环授权、加密续期、定向配置领取、原始 FIT/GPX 批量及自动同步（`ec8a3a7`、`cb72a09`、`435ec17`、`9703352`、`3fe705c`、`62fe270`）。
  - 修正编辑/反转 GPX 手动段时保留中间轨迹、断段与沿途提示，站点互换和搜索替换起点复用同一编辑逻辑（`195dff4`、`b724e59`、`b23b6cd`）。
  - 热修（`a112661`、`07aa1d0`）：修复 Android 续期限流后跳过未发出骑行的问题，并将桌面上传批次绑定到当前授权、共享在途提交并在限流后停止。

### 5. Android Strava 本地应用直唤三步迭代（`597c96c` → `0ced7c6`，2026-12-30 晚 ~ 12-31 凌晨）
- **迭代路径**：
  1. `597c96c`（`strava-app`）：Strava 授权优先直唤本地应用，并支持已同步骑行直开查看。
  2. `945d978`（`strava-local`）：「发送至码表 → Strava」改为直唤本地应用路线页。
  3. `0ced7c6`（`strava-activity`）：支持将规划路线作为过去骑行活动上传至 Strava 并在应用内直开查看。

### 6. 工作区治理、CI 转绿与版本统一（2026-12-31）
- **发现的问题**：本地根目录堆积 `dist/` 51.1 GB 历史验证副本、`C:\Work\Meridian*` 15 个散落目录（5.37 GB）、重复嵌套克隆、`MeridianAndroid/` 旧包及锁定的 Orca 残留 worktree；GitHub 远端缺少 `v1.3.0-beta.1` / `android-v0.5.0-beta.1` 标签与 Release；推送后双端 CI 全部红灯。
- **根因修复**：
  - Desktop CI（7 项失败）：修复 `src/main/io/route-exporter.ts` 中未接通 2 m 间隙被错误并入同一 `<trkseg>` / 累计里程的真实 bug（5 项 G06/G08），同步更新 `src/tests/workspace-layout.test.ts` 旧文案断言（2 项）。
  - Android CI：在 `.github/workflows/android.yml` 为 `android-actions/setup-android@v3` 显式指定 `packages: 'platform-tools'`，规避新版 SDK 仓库已移除的废弃 `tools` 包。
  - 文档统一：`README.md`、`release-notes.zh-CN.md`、`docs/interop/android-changelog.md`、`docs/releases/v1.3.0-beta.1.md`、`process/RESUME.md`、`process/PROJECT_HANDOVER.md` 统一对齐到 `1.3.0-beta.1` / Android `0.5.0-beta.1`（`versionCode 5`），并将 `docs/` 中文文件全部转为全小写短横线 `*.zh-CN.md`。

---

## 二、过渡包、重复产物与 SHA-256 完整台账（清理前留证）

| 归档路径（原 `C:\Work\*`） | 文件 | 大小（字节） | 时间 | SHA-256 | 对应节点与处置 |
| --- | --- | ---: | --- | --- | --- |
| `dist/release-1.2.0-m4/` | `Meridian-Android-0.4.0-arm64-release.apk`（目录 709.3 MB） | — | 2026-12-25 | — | 旧 M4 交付中间目录，已被 `1.3.0-beta.1` 替代 → **清理** |
| `dist/releases/1.3.0-beta.1/` | `Meridian-1.3.0-beta.1-Windows-x64.zip` | 213,586,693 | 2026-12-29 20:09 | `4257541533bd6b866627d5c8b59e7f3e4283d0e87519548b5788103d6ae15618` | `14ce6f3` 初版桌面过渡包 → **清理**（源码留 Git 标签） |
| `dist/releases/1.3.0-beta.1/` | `Meridian-Android-0.5.0-beta.1-arm64-v8a-debug.apk` | 24,992,788 | 2026-12-29 17:57 | `a6e60a619e815b57065bb311476b2de0fa6a8237873f37959d8a95e9fb0a36c0` | `14ce6f3` 初版 Android 过渡包 → **清理** |
| `dist/releases/2026-12-29-v5/` | `Meridian-v5-arm64-debug.apk` | 26,657,736 | 2026-12-29 22:21 | `1c5f253b51270a3e6cdcefa857a60d8c58a06ecde6f499b5dfddf6d5117c2242` | `9af037b` 分段来源保留包（含 `win-unpacked`）→ **清理** |
| `dist/test-runs/2026-12-29-smoke/` | `Meridian-v5-9a37ec6-arm64-debug.apk` | 25,041,964 | 2026-12-29 22:35 | `12e51ed9ffa263413691db015a365238d4d335187a3df782b685dd176c998974` | `9a37ec6` 短冒烟验证 APK（隔离模拟器已验证 4 张截图）→ **清理** |
| `dist/releases/2026-12-29-copy-check/` | `Meridian-Android-arm64-debug.apk` | 25,041,964 | 2026-12-29 22:59 | `f79beb71a54b50a94baae2f798926323b37d0f14fd285446d52375c4a2866cd1` | `0e36af6` 术语统一包 → **清理** |
| `dist/test-runs/2026-12-29-copy-check/` | `check.apk`（及 `build/node_modules` 共 946.2 MB） | 25,041,964 | 2026-12-29 23:05 | `f79beb71a54b50a94baae2f798926323b37d0f14fd285446d52375c4a2866cd1` | **与上一行完全同哈希重复副本** → **清理** |
| `dist/lan-delivery/2026-12-30-lan/` | `Meridian-Windows-x64-Portable.zip` | 200,397,124 | 2026-12-30 00:22 | `39a9fdc8af606a4e2dd3fc8efe12a4394c0df931a08f6d62a2654a3540f28df3` | 临时局域网分发（`delivery.json` 已于 12-30 02:23 过期）→ **清理** |
| `dist/lan-delivery/2026-12-30-short-url/` | `local.pyw` / `local.port` | < 0.1 MB | 2026-12-30 00:31 | — | 临时短链脚本 → **清理** |
| `dist/releases/2026-12-30-strava/` | `Meridian-Windows-x64-Portable.zip` | 195,400,419 | 2026-12-30 01:34 | `182b5eacfbc9af31540e06330285c256baf1c93b6747ebc8cb7b432f1a4aa644` | `ec8a3a7`/`62fe270` Strava 初版桌面包 → **清理** |
| `dist/releases/2026-12-30-strava/` | `Meridian-Android-arm64-debug.apk` | 26,710,626 | 2026-12-30 01:27 | `c1af195ab19d7e3c5622da5e97566ba3464ae16878c7c3878eb97ce40b535c0a` | `3fe705c` Strava 初版 Android 包 → **清理** |
| `dist/releases/2026-12-30-strava-fix/` | `Meridian-Windows-x64-Portable.zip` | 195,400,918 | 2026-12-30 01:55 | `45868b61f9ac0ba5208543f08ed88833b7bf58f9f0de689bed85a39183d32c7a` | **`07aa1d0` 最新桌面便携包 → 保留并上传 GitHub Pre-release** |
| `dist/releases/2026-12-30-strava-fix/` | `Meridian-Android-arm64-debug.apk` | 26,711,344 | 2026-12-30 01:48 | `c8261534f00e573c7e08fcbede25643be5634bdca4d69278625ed8d295c4bd9b` | `a112661` 限流修复过渡 APK（已被 `strava-activity` 替代）→ **清理** |
| `dist/releases/2026-12-30-strava-app/` | `Meridian-Android-0.5.0-beta.1-arm64-v8a-debug.apk` | 26,712,179 | 2026-12-30 23:18 | `5bf3d4498244ba3707cc827cb380b58a737095b2db98e044bf296e14b54008fa` | `597c96c` 直唤授权过渡 APK → **清理** |
| `dist/releases/2026-12-30-strava-local/` | `Meridian-Android-0.5.0-beta.1-arm64-v8a-debug.apk` | 26,712,290 | 2026-12-30 23:43 | `78382030a58613fdc7ff5ecaaaa77be4eb279689d67a8eaf855067571dbfb626` | `945d978` 直唤路线页过渡 APK → **清理** |
| `dist/releases/2026-12-30-strava-activity/` | `Meridian-Android-0.5.0-beta.1-arm64-v8a-debug.apk` | 26,717,702 | 2026-12-31 00:04 | `3b11e26bf6cc3150a51d863b376adc3512fbdd7b605bacb08351acf154cabb9d` | **`0ced7c6` 最新 Android APK → 保留并上传 GitHub Pre-release** |
| `dist/builds/*`（3 个目录） | `v5-build` / `strava-build` / `strava-fix-build`（共 1,068.4 MB） | — | 2026-12-29 ~ 12-30 | — | 临时打包工作目录（含 4 份重复 `sql.js` zip 与 `node_modules`）→ **清理** |
| `dist/profiles/1.3.0-beta.1/` | `footprints.gpkg` / `meridian-sync/` / `meridian-copies/`（213.9 MB） | — | 2026-12-30 | — | **本机运行数据（含同步证书与历史足迹）→ 严格保留，严禁上传** |
| `dist/brouter-core/` | 运行时 BRouter 引擎（61.7 MB） | — | 2026-12-29 | — | **本地打包依赖 → 保留** |
| `dist/release-1.2.0/` | 正式版 `v1.2.0` 归档（285.2 MB） | — | 2026-12-16 | — | **已发布正式版留档 → 保留** |

### 重复项汇总说明
1. `node_modules/sql.js/dist/{sqljs-wasm,sqljs-worker-wasm,sqljs-all}.zip` 在 3 个 `builds/` 和 `test-runs/2026-12-29-copy-check/build/` 中各重复了 **4 份**。
2. `river-mixed-desktop.meridian`（`e4aeaec6a9e6`）在 `2026-12-29-copy-check` 与 `2026-12-29-v5` 中重复了 **2 份**（仓库 `docs/interop/fixtures/` 中已有原件）。
3. `check.apk` 与 `2026-12-29-copy-check/Meridian-Android-arm64-debug.apk` 完全同哈希（`f79beb71a54b`）。
4. `C:\Work\Projects\_meridian-baseline\`（约 25 GB）保存了 12-29 迁移时的离线验证日志、`repo-all.bundle`（35.5 MB）、`stash.bundle`（27.7 MB）与模拟器/门禁临时目录（其中 `avd-0338bbf-75a4241e` 等占主要体积），与日常运行无关。

---

## 三、GitHub 历史里程碑节点策略

- **标签锚点**（源码永久可回溯，不重复上传冗余大包）：
  - `v1.3.0-beta.1-contract` → `14ce6f3`（契约护栏 + 换乘/接道修复 + 升版起点）
  - `v1.3.0-beta.1-copy` → `0e36af6`（双端全局 UI 术语统一与核验回执里程碑）
  - `v1.3.0-beta.1-strava` → `07aa1d0`（Strava 闭环与桌面/Android 限流修复节点）
  - `v1.3.0-beta.1` → 最新收口提交（Pre-release，附验证后桌面便携包、最新 Android APK 与 `SHA256SUMS.txt`）
  - `android-v0.5.0-beta.1` → `0ced7c6`（Android `0.5.0-beta.1` `versionCode 5` 独立标签，对齐 `.github/workflows/android.yml`）
- **安全边界**：所有上传产物均已核查不含密钥、`.env`、同步证书或个人足迹（`dist/profiles/` 严禁上传）。
