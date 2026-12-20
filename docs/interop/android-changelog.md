# Meridian Android 开发与迭代日志

本文为开发过程记录。原模拟器截图保留文件名供本地定位，未随仓库发布。记录中的构建结果只适用于当次实验。旧局域网下载服务属于当时的测试环境。现可查阅[最终 APK 交付件摘要](../../process/meridian-migration/history/artifacts.json)、[0.4.0 单测报告](../../process/meridian-migration/history/0.4.0/test/)及[构建说明](../../android/README.md)。

本日志持续记录当前存档下 Android 子项目（`android/`）的每一步改动、构建产物与验证证据。

---

## 基线记录：`0.4.0`（2026-12-19 ~ 2026-12-20）

- 建立独立同级子项目 `android/`（Option A）与 GitHub Actions 工作流 `.github/workflows/android.yml`。
- 完成与桌面端无服务器 `.meridian` v1 路书互通、局域网扫码互传（`LanTransferManager`）、多策略分段编辑（`Plan.legModes`）、峰谷极值累计爬升对齐（`Route.kt`）、单口径传递性策略选择对齐（`Domain.kt`）、来源设备标识（`createdBy`）、GPX 安全导入（`RouteFiles.parseGpx`）与首次使用引导。
- 模拟器（Android 16 / API 36）已验证局域网 Wi-Fi 桥接往返下载/回传及多策略路书 UI。

---

## 条目 `2026-12-20 #1`：上海/IP 启动定位、同款开屏动画与桌面级交互重做

### 需求
1. 初始地点默认生成在上海（`121.4737, 31.2304`），或联网且未开启隐私区/严格离线时根据使用者 IP 自动定位（通过 `ipwho.is`）。
2. 与桌面版一致的开屏动画（`MeridianIntro`），动画推进与收尾时间精确同步 IP 定位、底图加载及应用初始化完成状态。
3. 整体交互界面参考桌面版重做，统一浮岛搜索栏、右侧竖排工具、可折叠/展开底部工作台、常驻三段式策略切换与内联路点/分段策略列表，解决此前多层弹窗混乱的问题。

### 修改文件
- [RoutingCoordinator.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingCoordinator.kt)：新增 `SHANGHAI_CENTER`、`parseStartupLocation`、`fetchStartupLocation`（3 秒超时、保留两位小数、隐私/离线门禁零外发）。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：新增 `startupCenter`、`startupLocationReady` 状态；冷启动有草稿或隐私/离线时直接就绪零请求，否则异步请求 IP 定位并回落上海。
- [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：初始相机改为 `vm.startupCenter`（上海），新增 `mapReady`、`userMovedCamera` 与 `moveToStartup`。
- [MeridianIntro.kt](../../android/app/src/main/java/cn/meridian/pocket/MeridianIntro.kt)：新增 Compose 版桌面同款山脊/公路/日升/品牌开屏动画（日间/夜间双色、7 层分形山脊种子 `9473`、归一化进度同步 `ready` 状态、点击跳过、5 秒兜底超时）。
- [Theme.kt](../../android/app/src/main/java/cn/meridian/pocket/Theme.kt)：对齐桌面版 `index.css` 色板（`#0F172A` / `#059669` / `#ED9336` 与暗色 `#F3F4F6` / `#10B981` / `#36BF93`），新增 `panel` 与工具图标。
- [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)：重构为桌面风格顶部悬浮搜索岛（品牌+状态点 / 搜索框 / 主题切换）与右侧竖排工具按钮（查看全线 / 离线路网）；南昌示例地标仅在南昌视野附近渲染，避免上海等城市出现杂散文字。
- [RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)：重做为统一桌面风工作台面板（拖拽把手切换收起/展开、常驻三段式策略切换栏、里程/爬升/下降卡片、可拖动海拔图、内联路点与逐段策略编辑、固定底部 4 键互通栏 `打开路书 / 导入GPX / 本机副本 / 示例`）。
- [UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：竖屏全屏地图 + 底部浮动可展开圆角工作台；横屏/宽屏自动切换桌面式左右分栏；挂载 `MeridianIntro` 并联动 `vm.initialized && vm.startupLocationReady && native.mapReady`。
- [CoordinatorTest.kt](../../android/app/src/test/java/cn/meridian/pocket/CoordinatorTest.kt)：新增 `startupLocationParsesIpResponseAndRespectsGate` 单测。

### 验证结果
- Gradle 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**78 / 78 通过**：Coordinator 15、Offline 7、Portable 15、Resilience 12、Segments 9、WindowsGolden 20）、`:app:assembleRelease` 全部成功。
- 产物：`Meridian-Android-0.4.0-arm64-release.apk`（`20,577,644` 字节，SHA-256 `1f3e44bf2e5094ba87e69e76c0382b946ebb70c7d392edc6d077ea22064fd9b0`）。
- 模拟器 `Medium_Phone_API_36.1` 实测：
  - `logcat` 实证 IP 定位成功并在 1.44s 内完成：`request=geocode result=ok elapsedMs=1440` → `startup location=ip(位置已省略)` → `offline MapLibre style loaded`，无任何 `AndroidRuntime` 异常。
  - 截图：`emu-v2-intro-exit.png`（开屏动画）、`emu-v2-home.png`（首页浮岛与收起工作台）、`emu-v2-expanded.png`（展开态工作台与定位测试实景矢量图）。

---

## 条目 `2026-12-20 #2`：修复底部按钮边框重叠、精简胶囊元素并改为内联搜索下拉

### 需求
根据用户实机/截图反馈（按钮位置重叠与边框出框、胶囊按键过多、搜索点击弹出整页弹窗），精简视觉层级并将搜索改为桌面版简洁内联下拉形式。

### 根因与改造
- **边框重叠/出框根因**：Material 3 `Surface(onClick = ...)` 会强制应用 `48 dp` 最小触控高度，与 `.height(30.dp)` + `.border(...)` 叠用时边框被撑大并与相邻按钮和底栏四周边框碰撞。已全部移除 `Surface(onClick = ...)` + `<48 dp` 边框组合（含底部工具按钮与地图右侧 `MapToolButton`），改为 `Box` / 无 `onClick` 的 `Surface` + `BorderStroke` + `clip` + `clickable`，保证绘制边界与点击边界严格一致。
- [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)：
  - 顶部搜索框改为真实内联 `BasicTextField`（`ImeAction.Search`），点击原地聚焦，右侧在搜索态切换为 `×` 关闭按钮。
  - 搜索态直接在顶栏下方渲染轻量浮动下拉卡片（输入提示 / 搜索触发行 / 匹配结果列表），移除南昌预设推荐；搜索展开时自动隐藏右侧浮动工具与状态提示，避免重叠。
  - `MapToolButton`、`Theme` 按钮与底部 `Edit` 提示徽章统一改用 `BorderStroke` / `Box` 避免尺寸外溢。
- [UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：
  - 移除整页 `SearchSheet` 弹窗；`BackHandler` 支持返回键收起内联搜索。
  - 移除底部工作台外层四边 `.border(...)`，保留圆角与阴影层次。
- [RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)：
  - 头部状态改为简洁纯文本（去除绿色胶囊底色），展开/收起箭头改用精确尺寸 `Box`。
  - 策略切换条与里程/爬升/下降数据区去除多余外边框；`Footer` 改用单条顶部 `HorizontalDivider`。
  - 收起态（Peek）底栏仅保留单行核心操作：有路线时为透明扁平 `换线 / 改道 / 撤销` + 主按钮 `导出`；无路线时为单行文字入口 `打开路书 · 导入GPX · 本机副本 · 离线路网`。
  - 展开态内联保留路线重命名、路点与逐段策略调整，以及底部纯文字互通栏 `打开路书 · 导入GPX · 本机副本 · 示例 · 新建`。

### 验证结果
- Gradle 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**78 / 78 通过**：Coordinator 15、Offline 7、Portable 15、Resilience 12、Segments 9、WindowsGolden 20）、`:app:assembleRelease` 全部成功（`BUILD SUCCESSFUL in 1m 42s`）。
- 产物：`Meridian-Android-0.4.0-arm64-release.apk`（`20,594,028` 字节，SHA-256 `a6e7d1f2e3069103491c627cdef002eaa12db08e820edfcd64dfc8fb15d0f097`），已同步更新 `SHA256SUMS.txt` 及当时的局域网测试副本。
- 模拟器 `Medium_Phone_API_36.1` 实测（零 `AndroidRuntime` 异常）：
  - `emu-v3-route.png`（收起态路线：单行底栏、无重叠边框、无胶囊堆叠）。
  - `emu-v3-search.png`（内联搜索输入 `115.882,28.686` 下拉结果，无弹窗、无重叠、右侧工具自动隐藏）。
  - `emu-v3-expanded.png`（展开态工作台：路线名称、内联路点与逐段策略清晰整齐）。

---

## 条目 `2026-12-20 #3`：修复打开默认仍停留在江西南昌“赣江两岸”的问题

### 根因
- 旧版会话持久化在 `meridian.db` 中的内置示例草稿（`"赣江两岸"` / `Plan.demo` 或 `Plan.alternate`）在启动时被当作用户草稿恢复，导致 `data.plan.pins.isEmpty()` 为 `false`，跳过了 IP 定位与上海默认视角，且地图 `fit()` 自动拉回了南昌。
- 另外，`NativeMap.moveToStartup()` 在 `map == null` 时提前写入了 `lastStartupCenter`，可能导致异步地图就绪后跳过首次定位；空画布下 `fit()` 与 `reset()`（新建）未回退到上海/IP 视角。

### 修改文件
- [Domain.kt](../../android/app/src/main/java/cn/meridian/pocket/Domain.kt)：新增 `Plan.isBuiltInDemo()`，仅匹配未改名的内置 `Plan.demo` / `Plan.alternate`。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：
  - 启动恢复草稿时若命中 `isBuiltInDemo()`，自动丢弃并覆盖清理 `meridian.db` 中的旧示例草稿，以空画布启动并继续执行上海/IP 定位。
  - 抽取 `locateStartupIfNeeded(isLaunch)` 与 `ipLocated` / `recenterRequest`；点击 `新建`（`reset()`）时主动回到上海/IP 中心并按需触发一次 IP 定位。
- [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：
  - `fit()` 在空路线时回到 `vm.startupCenter`（`zoom = 11.5`）并刷新 `basemap()`。
  - `moveToStartup()` 先判空 `val m = map ?: return` 再记录 `lastStartupCenter`。
  - 新增 `recenterStartup(p)` 供 `reset()` 强制复位视角。
- [UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：监听 `vm.recenterRequest` 调用 `native.recenterStartup(vm.startupCenter)`。
- [CoordinatorTest.kt](../../android/app/src/test/java/cn/meridian/pocket/CoordinatorTest.kt)：新增 `builtInDemoDetectionMatchesOnlyUnmodifiedDemo` 单测。

### 验证结果
- Gradle 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**79 / 79 通过**：Coordinator 16、Offline 7、Portable 15、Resilience 12、Segments 9、WindowsGolden 20）、`:app:assembleRelease` 全部通过（`1m 17s`）。
- 产物：`Meridian-Android-0.4.0-arm64-release.apk`（`20,594,028` 字节，SHA-256 `5ec53c51b944a563c9b5d3fdc5d368611625242cc09e92d1567af151dcfa503b`），已同步更新 `SHA256SUMS.txt` 及当时的局域网测试副本。
- 模拟器 `Medium_Phone_API_36.1` **保留旧数据库直接覆盖安装**实测（零 `AndroidRuntime` 异常）：
  - `logcat` 确认自动清除旧示例并按 IP 定位：`dropped built-in demo draft on startup` → `draft restored=false pins=0` → `request=geocode result=ok elapsedMs=825` → `startup location=ip(位置已省略)` → `offline MapLibre style loaded`。
  - 截图：`emu-v4-startup.png`（空画布、定位测试 矢量底图、`我的骑行路线`、无南昌“赣江两岸”残留）。
