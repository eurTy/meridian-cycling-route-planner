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

---

## 条目 `2026-12-21 #1`：服务重启后模拟器端到端交互回归测试

### 环境与产物
- 模拟器：`Medium_Phone_API_36.1`（Android 16 / API 36，`1080×2400`），已重启并同步拉起 `18080` 局域网 APK 服务。
- 测试安装包：`Meridian-Android-0.4.0-arm64-release.apk`（SHA-256 `5ec53c51b944a563c9b5d3fdc5d368611625242cc09e92d1567af151dcfa503b`）。

### 测试结果
| 用例 | 实测结果 | 截图 |
|---|---|---|
| 冷启动定位与空画布 | ✅ 通过（`draft restored=false pins=0`，IP 定位 `661 ms` 回到定位测试城市，无南昌残留） | `emu-t1-launch.png` |
| 内联搜索与选点 | ✅ 通过（输入 `121.4737,31.2304` 下拉命中并打开 `PlaceSheet`，无弹窗、无重叠） | `emu-t2-search-place.png` |
| 示例算路与夜间模式 | ✅ 通过（在线 BRouter `507 ms` 算出 233 点 / `14.68 km` / `+90 m` / `-79 m`，深色对比度与单行底栏清晰） | `emu-t3-route-dark.png` |
| 点击“新建”复位视角 | ✅ 通过（路线清空回到 `我的骑行路线`，相机自动脱离南昌回到启动中心） | `emu-t4-reset-recenter.png` |
| 日志异常审计 | ✅ 通过（`Meridian:` 全程无错误或崩溃，`AndroidRuntime` 无异常） | — |

### 顺带观察（可按需再优化）
- 在 `emu-t3-route-dark.png` 与 `emu-t4-reset-recenter.png` 中，顶部搜索框保留了上一轮选点输入的坐标文本 `121.473700,31.230400`；目前不影响功能，如需在选点后或点击“新建”时自动清空可后续微调。

---

## 条目 `2026-12-21 #2`：面向客户的极简交互重整与彻底清除南昌默认残留

### 需求
1. 去除多余说明文字、复杂功能堆叠与重复按键，形成简洁直观的客户向交互界面。
2. 确认并消除开机默认位置仍可能回到江西南昌的残留路径。

### 修改文件
- [Domain.kt](../../android/app/src/main/java/cn/meridian/pocket/Domain.kt)：放宽 `Plan.isBuiltInDemo()` 匹配（标题以 `赣江两岸` 开头且路径与内置示例一致），避免稍有变动的旧示例草稿启动时拉回南昌。
- [RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)：
  - 移除底部面板标题栏重复的状态文字按钮（左上角品牌图标 + 状态圆点已统一承载状态与设置入口）。
  - 删除“首次使用指引”绿框卡片及冗余说明文案，精简空状态提示为“长按地图或搜索设起点 / 继续长按地图设终点”、混合策略提示为“已按段设策略”。
  - 空路线底栏精简为 `打开路书 · 导入 GPX`；展开态仅在有路点时展示 `打开路书 · 导入 GPX · 新建路线`（移除 `示例`、`本机副本`、`桥隧走向`、重复 `AltChip` 与额外 `重新算路`）。
- [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)：
  - 顶部空搜索框不再弹出“输入地名或经度,纬度…”提示卡片，仅在输入/搜索中/有结果时展开下拉；选点或 `新建` 时自动清空搜索词。
  - 右侧浮动按钮仅保留 `查看全线`，移除重复的 `离线路网` 按钮。
  - 删除硬编码的南昌地标画布文字叠加（`DemoNames.all`）；改道提示精简为“移动地图对准道路”。
- [RoutingSettings.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingSettings.kt)：标题改为 `设置`，移除过时版本号 `0.3.0`、重复导入入口、冗长说明段与版权墙；顶层仅保留 `离线模式`（开关即时生效）、`离线路网`、`本机副本`，隐私区 / 高德 Key / 备用 BRouter 收进默认折叠的 `高级设置 ▾`。
- [BookDialogs.kt](../../android/app/src/main/java/cn/meridian/pocket/BookDialogs.kt)、[SegmentsSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/SegmentsSheet.kt)、[WaypointSheets.kt](../../android/app/src/main/java/cn/meridian/pocket/WaypointSheets.kt)：移除导出/打开路书/副本/路网面板的技术脚注、边界坐标和 `r{revision}` / `WGS-84` 后缀。
- [CoordinatorTest.kt](../../android/app/src/test/java/cn/meridian/pocket/CoordinatorTest.kt)：补充 `Plan.demo.copy(title = "赣江两岸 · 跨端样本").isBuiltInDemo()` 断言。

### 验证结果
- Gradle 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**79 / 79 通过**：Coordinator 16、Offline 7、Portable 15、Resilience 12、Segments 9、WindowsGolden 20）、`:app:assembleRelease` 全部通过（`1m 44s`）。
- 产物：`Meridian-Android-0.4.0-arm64-release.apk`（`20,577,644` 字节，SHA-256 `f61a84909040ae7a49bc773c24720eda8595425433657f7dab023beda2ed60f2`），已同步更新 `SHA256SUMS.txt` 与 `18080` 局域网测试服务。
- 模拟器 `Medium_Phone_API_36.1` 实测（零 `E Meridian:` / `AndroidRuntime` 错误）：
  - 在线冷启动：`draft restored=false pins=0` → `startup location=ip(位置已省略)`（无南昌、无教程框、无重复按钮），截图 `emu-v5-home.png`。
  - 内联搜索：`SEARCH_EMPTY_HINT_PRESENT=False`，输入 `121.4737,31.2304` 正常下拉命中，选点后 `SEARCH_TEXT_STUCK_AFTER_PICK=False`（自动清空并飞至上海），截图 `emu-v5-search.png`。
  - 设置面板：`设置` 顶层极简清晰，`高级设置` 默认折叠，截图 `emu-v5-settings.png`。
  - 离线冷启动（开启 `离线模式` 后重启）：`draft restored=false pins=0` → `startup location=default(121.4737,31.2304) reason=skip`，画面直达上海黄浦江陆家嘴弯道（已自动恢复在线模式），截图 `emu-v5-offline-shanghai.png`。

---

## 条目 `2026-12-21 #3`：模拟器鼠标与点击交互对齐桌面版

### 需求
在模拟器中让鼠标操作与桌面版一致（滚轮围绕指针缩放、双击设起点、单击追加路点不拉镜头、右键呼出选项/取消改道）。

### 修改文件
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：新增 `addPoint(point, label)`，复用 `< 2 m` 近点校验与混合策略保持逻辑，调用 `compute(..., fit = false)` 避免点选路点时镜头跳动。
- [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：
  - 禁用 MapLibre 默认双击缩放（`isDoubleTapGesturesEnabled = false`）。
  - 通过 `setOnGenericMotionListener` 支持鼠标滚轮围绕光标缩放（`ACTION_SCROLL` → `CameraUpdateFactory.zoomBy(..., focus)`）与右键操作（`BUTTON_SECONDARY`：改道中取消改道，否则弹出选点菜单）。
  - 初版依赖 `OnMapClickListener` 判双击实测未触发（MapLibre 仅在 `onSingleTapConfirmed` 回调单击）；改为通过 `GestureDetector.onDoubleTap`（`setOnTouchListener` 返回 `false`，不干扰平移/双指缩放/单击/长按）直接识别双击设起点，并用 `350 ms` 防抖避免双击后误加终点。
  - 已有起点后单击空白地图直接追加路点（点击已有路线线宽或备选线仍保留原交互）。
  - 长按空地图直接设起点，长按已有路点时呼出选点菜单。
- [RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)：空状态提示同步更新为“双击或长按地图设起点 / 点击地图设终点”。

### 验证结果
- Gradle 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**79 / 79 通过**）、`:app:assembleRelease` 全部通过（`1m 33s`）。
- 产物：`Meridian-Android-0.4.0-arm64-release.apk`（`20,577,644` 字节，SHA-256 `48bc6f74387f2274afbd1fe18586f30d0c62000f728f9ff4f17061fc88bc8369`），已同步更新 `SHA256SUMS.txt` 与 `18080` 局域网测试服务。
- 模拟器 `Medium_Phone_API_36.1` 实测（零 `E Meridian:` / `AndroidRuntime` 错误）：
  - 双击 `(420, 900)`：`AFTER_DBLCLICK_HAS_END_HINT=True`、`AFTER_DBLCLICK_HAS_PLACESHEET=False`（直接落 `起` 点且无弹窗）。
  - 单击 `(680, 1200)`：直接落 `终` 点并触发在线 BRouter 算路（`519 ms`，`0.44 km` / `+0 m` / `-5 m` / `15` 点）。
  - 截图：`emu-v6-mouse-route.png`。

---

## 条目 `2026-12-21 #4`：Phase 1 地图底座与视野革命（6 套底图、中英地名规则、高德 GCJ-02 零偏移与动态安全视野）

### 需求
全面对标 Windows 桌面端重构 Android 地图底座，移除演示期硬编码南昌底图边界与 `DemoNames`，补齐 6 套底图、`CHINA_LABEL_POLYGON` 境内外中英地名规则、高德 GCJ-02 渲染/拾取零偏移纠偏、动态安全区 `fitBounds`、缩放旋转手势/罗盘/公制比例尺与沉浸全图模式。

### 新增与修改文件
- [build.gradle](../../android/app/build.gradle)：扩展现有 `runtimeAssets` Sync 任务，直接从 `../../src/shared/styles` 同步 `liberty.json`、`bright.json`、`positron.json` 到 `styles/`，双端共用单一真源。
- [CoordTransform.kt](../../android/app/src/main/java/cn/meridian/pocket/CoordTransform.kt)（新增）：纯 Kotlin Krasovsky 1940 WGS-84 ↔ GCJ-02 双向纠偏（5 步不动点反算误差 `< 0.05 m`，WGS-84 零拷贝快速路径），存储与导出数据恒保持 WGS-84。
- [MapStyles.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyles.kt)（新增）：完整装配 6 套底图（`OSM` / `CyclOSM` / `骑行热力底图` / `卫星混合图` / `高德路网图` / `自定义 XYZ`）、`CHINA_LABEL_POLYGON` + `LOCALIZED_NAME_EXPR`（附 `useWithinExpression` 回退开关与 `["linear", 1]` → `["linear"]` C++ 表达式归一化）、`CYCLING_ROUTE_PALETTE` 分段策略五色、离线平滑兜底样式及 HTTPS 域名白名单 + 私网/回环防 SSRF 校验。
- [MapViewport.kt](../../android/app/src/main/java/cn/meridian/pocket/MapViewport.kt)（新增）：实测浮层动态安全区 `computeCameraPadding`、海拔联动 `isPointInSafeProfileView`、动态公制 `MapScaleBar`（半透明衬底卡片确保深色卫星图清晰可读）及仅非正北高亮显示的 `MapCompassButton`。
- [MapLayersSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/MapLayersSheet.kt)（新增）：6 底图双列卡片选择器（标注 `WGS-84` / `GCJ-02`）、自定义/热图 HTTPS XYZ 输入校验、备选虚线/地形晕渲/骑行热图开关及离线路网管理入口。
- [Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)：持久化底图选择、自定义/热图 URL 与图层叠加开关。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：升级 `mapClient` 为全链路 HTTPS 白名单（`tiles.openfreemap.org`、`server.arcgisonline.com`、`webrd01~04.is.autonavi.com`、`tile.openstreetmap.org`、`s3.amazonaws.com` 及已校验自定义 HTTPS 域名）、规范 `User-Agent`、`followRedirects(true)` + `followSslRedirects(false)` 及重定向跳数私网拦截；移除 `DemoNames`。
- [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：彻底移除南昌包围盒与 4 层无字 `world-*` 逻辑；启用双指缩放、旋转（`isRotateGesturesEnabled=true`）、双击放大、禁用 `quickZoom` 防误缩放，保留模拟器鼠标滚轮与右键操作；全链路显示/拾取/`fit`/`center`/`ensureVisible`/`dashes`/`visibleTiles` 经过 `CoordTransform`；切换 `WGS-84 ↔ GCJ-02` 无缝保持物理中心；在线样式加载失败时自动平滑降级离线底图。
- [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)、[UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)、[Theme.kt](../../android/app/src/main/java/cn/meridian/pocket/Theme.kt)、[RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)、[WaypointSheets.kt](../../android/app/src/main/java/cn/meridian/pocket/WaypointSheets.kt)：接入浮层尺寸实时测量与动态安全区 `ViewportInsets`、右侧紧凑控件栈（罗盘/图层/全览/`+ -`/沉浸全图）、`MapScaleBar`、海拔游标越界平滑跟随 `ensureVisible`；移除死代码 `SearchSheet`；空状态文案同步更新为“长按地图设起点”。
- 新增单测：[CoordTransformTest.kt](../../android/app/src/test/java/cn/meridian/pocket/CoordTransformTest.kt)、[MapStylesTest.kt](../../android/app/src/test/java/cn/meridian/pocket/MapStylesTest.kt)、[MapViewportTest.kt](../../android/app/src/test/java/cn/meridian/pocket/MapViewportTest.kt)。

### 验证结果
- 桌面端类型检查：`npm run typecheck` 通过。
- Android 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**94 / 94 通过**，含原有 79 项 + 新增 15 项 Phase 1 测试）、`:app:assembleDebug`、`:app:assembleRelease` 全部成功。
- 产物：`Meridian-Android-0.4.0-arm64-release.apk`（`20,638,252` 字节，SHA-256 `9a758868322a2d8a5746a9ed6ba46fa8bbfe2b7feb89be096d3da62152ebd27b`），已同步刷新 `18080` 局域网测试服务。
- MapLibre Native `11.11.0` 对 `['within', CHINA_LABEL_POLYGON]` 实测结果：
  - 全部矢量底图（`osm` / `cyclosm` / `strava-heatmap` / `esri-sat`）均在 **`within=true`** 模式下零错误解析加载，未触发回退；其中 `["linear", 1]`（OpenFreeMap `boundary_3`）已通过 `sanitizeExpression` 归一化为 `["linear"]`。
  - 样式加载耗时：`osm` `777.1 ms`、`cyclosm` `387.6 ms`、`esri-sat` `130.8 ms`、`strava-heatmap` `75.8 ms`、`amap-road` `19.3~51.7 ms`；`Mbgl` 日志全程 0 错误/0 警告。
  - 模拟器 OpenGL ES Translator 下 `dumpsys gfxinfo` 平移/缩放样本（37 帧）：`50th = 57 ms`、`90th = 200 ms`（含模拟器 GPU 翻译层开销，真机需重点体感帧率）。
- 模拟器 `Medium_Phone_API_36.1` 截图验收：
  - `p1-osm2.png`（IP 定位城市标准矢量图与中文地名/高速标牌）
  - `p1-layers-open.png`（6 底图卡片选择器与图层开关）
  - `p1-cyclosm.png`（CyclOSM 专用骑行道虚线高亮）
  - `p1-sat-polyline.png`（Esri 卫星混合图 + 省界/市级中英注记 + 深色底图清晰可读的 `200 km` 比例尺卡片）
  - `p1-amap-polyline.png`（高德 `GCJ-02` 下 `7.92 km` 跨八一大桥 `#10B981` 实线与桥面/道路零偏移重合，动态安全区 `fit()` 居中无遮挡）
  - `p1-immersive.png`（一键沉浸全图模式）
  - `p1-tokyo-zoom.png`（东京站境外 `东京都` / `千代田区` / 道路标牌中文显示，无杂乱假名）

---

## 条目 `2026-12-21 #5`：Phase 1.5 性能与交互阻断修复 + 两条永久铁律落地

### 根因与改造
1. **根治卡顿（94.59% → 3.38% 卡顿率，p90 200 ms → 24 ms）**：
   - [MapStyles.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyles.kt)：默认关闭逐特征 `['within', CHINA_LABEL_POLYGON]` 多边形求值（`useWithinExpression = false`），改为视口主区极简 `coalesce` 表达式并在相机跨境空闲时就地切换；新增 `pins-src`/`pins-layer` 与 `cursor-src`/`cursor-layer`（使用位图图标，零 `glyphs` 依赖，兼容全部 6 套底图及离线模式）。
   - [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：切换硬件 `SurfaceView`（`textureMode(false)`）避开 `TextureView` GPU 回读瓶颈；彻底移除 `onCameraMove` 里的 `frame++` 全屏 Compose 重组；路点/改道点/海拔游标全量迁入 MapLibre C++ 原生图层同帧渲染；比例尺与罗盘按阈值（`zoom >= 0.08` / `bearing >= 0.8°`）节流更新，备选差值气泡仅在 `onCameraIdle` 刷新。
   - [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)：移除全屏 Compose `Markers` 画布。
2. **根治点选漂移**：
   - [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：统一 `MapView` 局部坐标唯一边界 `screenToWgs84(x, y)` / `wgs84ToScreen(p)` / `roundTripPixelError(x, y)`；常驻相机 `padding` 恒保持 `0`，`center()` 改为单步数学偏移居中；准星采样固定取 `(view.width/2f, view.height/2f)`；全部显示/拾取/拖拽/准星/游标严格经过 `CoordTransform`。
3. **铁律 1（IP 优先 → 上海兜底）**：
   - [RoutingCoordinator.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingCoordinator.kt)：升级 3 源 HTTPS IP 定位（`ipwho.is` → `api.ip.sb` → `get.geojs.io`，均 2.5s 超时、四舍五入 `0.01°`）。
   - [Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)、[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：新增城市级 `0.01°` 24h 缓存供在线冷启动秒开；开启严格离线/隐私区时清除缓存并唯一兜底上海（`121.4737, 31.2304`）；新增 `redoStack`/`redo()`、`movePin()`、`insertViaAt()`、`clearBends()`。
4. **铁律 2（桌面模拟器完全对齐 Windows 版）**：
   - [DesktopPointerAdapter.kt](../../android/app/src/main/java/cn/meridian/pocket/DesktopPointerAdapter.kt)（新增）：严格区分鼠标与真机触屏，实现滚轮指针锚点缩放、空图双击设起点（禁双击缩放）、有点单击续点、左键拖点（保留抓取偏移零跳变）/拖线改道、`Ctrl/Shift`+拖拽或右键拖拽旋转俯仰、右键拦截 Android 返回并弹路线/路点/空地操作菜单、悬停光标形态切换（`HAND` / `GRAB` / `GRABBING` / `CROSSHAIR` / `DEFAULT`）。
   - [MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)、[UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：拦截鼠标来源 `KEYCODE_BACK`；转发快捷键 `Ctrl+Z` / `Ctrl+Y` / `Ctrl+Shift+Z` / `N` / `U` / `F` / `Esc` / `+` / `-`；新增右键路线操作与路点操作菜单。
5. **Phase 1 尾巴收口与单测**：
   - [MapStyles.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyles.kt)、[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：`s3.amazonaws.com` 收紧为仅放行 `/elevation-tiles-prod/` 路径前缀；`mapClient` 网络拦截器逐跳拦截 IPv4/IPv6 私网与回环（含 `::ffff:127.*`、`::1`、`fe80:*`、`fc*`、`fd*`）。
   - [check-apks.cjs](../../android/tools/check-apks.cjs)：升级适配 `0.4.0` APK，校验 `assets/styles/{liberty,bright,positron}.json` 与桌面端真源一致、`DesktopPointerAdapter` 入包且无内置 `.rd5`。
   - 新增/扩展单测：[DesktopPointerTest.kt](../../android/app/src/test/java/cn/meridian/pocket/DesktopPointerTest.kt)、[CoordinatorTest.kt](../../android/app/src/test/java/cn/meridian/pocket/CoordinatorTest.kt)、[MapStylesTest.kt](../../android/app/src/test/java/cn/meridian/pocket/MapStylesTest.kt)。

### 验证结果
- 桌面端类型检查：`npm run typecheck` 通过。
- Android 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**99 / 99 通过**）、`:app:assembleDebug`、`:app:assembleRelease` 全部通过。
- APK 校验：`check-apks.cjs` ✅ 通过（`Meridian-Android-0.4.0-arm64-release.apk`，`20,654,636` 字节，SHA-256 `624a5ff9ddee71a00cd013bb901ba345b820bd77e48bfcee3c3a9ac12aae8e54`）。
- 模拟器 `dumpsys gfxinfo` 对比（同平移/缩放操作序列）：
  - 样式加载（`osm`）：`777.1 ms` → **`189.1 ms`**（4.1×）
  - 总渲染帧数：`37` 帧 → **`148` 帧**（4.0×）
  - 卡顿率：`94.59%` → **`3.38%`**
  - 50th / 90th / 95th / 99th 帧耗时：`57 / 200 / 250 / 350 ms` → **`18 / 24 / 27 / 34 ms`**
- 模拟器实测：
  - `SurfaceView` 在底部弹窗（`p15-surface-sheet.png`）与全屏沉浸（`p15-key-f.png`）下零黑屏、零裁剪，原生位图标注锐利贴合道路。
  - 铁律 1 在线冷启动 #1：`request=geocode result=ok elapsedMs=508` → `startup location=ip(位置已省略)`；冷启动 #2：`startup location=cached-ip(位置已省略)` 秒开。
  - 铁律 2 快捷键 `F` 进入沉浸全图、`Esc` 退出均已实测通过。

### 补充修复 `2026-12-21 #5b`（三项专项实测捕获并根治）
- **实测捕获的阻断问题**：
  1. `NativeMap.fit()` 在空路线（`vertices.isEmpty()`）与单点（`vertices.size == 1`）分支未设置 `fitted = true`，导致用户在空图双击放 `起` 点、单击放 `终` 点时，`plotTracks` 误判 `!fitted` 强行把镜头拉到安全中心并放大（实测首点曾偏离 `(+116, +243) px`）。
  2. 鼠标模式下未关闭 MapLibre 内置 `isDoubleTapGesturesEnabled`，空图双击设起点时同时触发放大跳动。
- **修复**：
  - [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：`fit()` 空/单点分支补齐 `fitted = true`，`plotTracks` 仅在 `lastFocus != focus` 或首次未移动相机时自动 `fit()`；鼠标 `ACTION_DOWN` 自动关闭 `isDoubleTapGesturesEnabled`（触屏切回时恢复 `true`）。
  - [MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)：加强 `dispatchKeyEvent` 对 `event.device?.sources` 含 `SOURCE_MOUSE` 的 `KEYCODE_BACK` 拦截。
- **最新产物**：`Meridian-Android-0.4.0-arm64-release.apk`（`20,654,636` 字节，SHA-256 `f9a0e8c7d34462bb00569f0b7129f409715bf5251d15bfd4b8b3bc6e18f8ea75`），**99 / 99** 单测通过，`check-apks.cjs` ✅ 通过。
- **三项实测复核**：
  - ① 在线纯净冷启动命中 IP 定位（`773 ms`）；断网纯净冷启动落点上海 `121.4737, 31.2304`（无南昌残留），联网后 `368 ms` 自动切回在线底图。
  - ② 滚轮在 `(260, 520)` 缩放 tight 锚定西藏中路/南京路新世界城（`500 m → 200 m`）；空图单击 `(320, 760)` 不误插点；空图双击 `(320, 760)` 缩放纹丝不动、`起` 落点质心 `(318.9, 759.2)`（偏差 `1.3 px`，圆心 `0 px`）；单击 `(760, 1120)` `终` 落点质心 `(758.7, 1119.5)`（偏差 `1.4 px`，`起` 零位移）。
  - ③ 上海市中心 `200 m` 街道级高德 `GCJ-02` 对照：`起` 精确落六合路、`终` 精确落汉口路、`0.68 km` `#F97316` 路线严丝合缝贴合道路中央；`OSM` 拖动 `50th=34 ms / 90th=57 ms`，`AMAP` 拖动 `50th=22 ms`。
  - 注：`adb shell input mouse keyevent 4` 在 Android 16 预测性返回下仍退至桌面（系统注入级 `KEYCODE_BACK` 行为）；真机/模拟器物理鼠标右键走 `BUTTON_SECONDARY` 分支，由 `DesktopPointerAdapter` 直接消费并弹菜单。

---

## 条目 `2026-12-24 #1`：Phase 2 视觉与移动端交互重塑 + 双重防误退与滚轮兼容补丁

### 需求
1. **两项防护补丁**：
   - 分层返回与双击防误退：按 `图层面板 → 路线菜单 → 路点菜单 → 改道预览 → 搜索 → 沉浸全图 → 展开态抽屉` 逐层收起；仅在最底层地图主态提示 `再按一次返回退出`（`1.5 s` 内二次触发才退出）。
   - 放开 `DesktopPointerAdapter` 对 `ACTION_SCROLL` 的输入源限制，同时支持 `AXIS_VSCROLL` 与 `AXIS_SCROLL`，兼容 `scrcpy --mouse=uhid` 及外接鼠标。
2. **Phase 2 视觉与交互重塑**：
   - 独立新增 `GlassTheme.kt` 实现对齐桌面 `index.css` 的浅色液态玻璃 / 深色黑曜磨砂双模式 Token（**严禁在前景文字容器使用 `Modifier.blur` / `RenderEffect`**），补齐 `tnum` 等宽数字、按下 `scale(0.96f)`（`160 ms`）微交互及 `>= 44dp` 触控热区。
   - 竖屏三段式阻尼手势抽屉（`PEEK ~112dp` / `HALF ~42%` / `EXPANDED ~75%`）与横屏桌面级可收起悬浮玻璃工作台（`336dp`），动态联动安全区与公制比例尺让位。
   - 守住 Phase 1.5 基线（无 `onCameraMove` 全屏重组、IP 优先 → 上海兜底、高德/OSM 零漂移）与全部红线（不动 `brouter-core` / `.brf`、`usesCleartextTraffic="false"`）。

### 新增与修改文件
- [GlassTheme.kt](../../android/app/src/main/java/cn/meridian/pocket/GlassTheme.kt)（新增）：`lightGlass` / `darkGlass` 玻璃 Token（首轮实测后将无模糊玻璃底色微调至 `0xEAF8FAFC`/`0xF5FFFFFF` 与 `0xE816181D`/`0xF214161B`，深色选中态胶囊 `raisedBg` 设为 `0xFF282E38` 确保高对比度与零文字串扰）、`TabularStyle`、`Modifier.pressScale`、`GlassSurface`、`GlassIconButton`、`DrawerDetent`、`DrawerMath`（含 `shouldExitOnDoubleBack`）、`ThreeDetentGlassDrawer`（`spring(dampingRatio = 0.84f, stiffness = StiffnessMediumLow)`）。
- [DesktopPointerAdapter.kt](../../android/app/src/main/java/cn/meridian/pocket/DesktopPointerAdapter.kt)：`ACTION_SCROLL` 放宽来源限制并同时支持 `AXIS_VSCROLL` / `AXIS_SCROLL`；全部 `PointerIcon.TYPE_DEFAULT` 弃用调用替换为 `TYPE_ARROW`。
- [UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：注入 `Glass` ThemeLocal；常驻分层 `BackHandler` 与根目录双击退出 Toast；竖屏挂载 `ThreeDetentGlassDrawer`、横屏挂载可收起 `336dp` 左侧悬浮玻璃工作台；路线算成自动 `PEEK → HALF`、清空复位 `PEEK`。
- [RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)：拆分为适配 `PEEK`/`HALF`/`EXPANDED`/`sideMode` 的 `ControlsHeader` 与 `ControlsBody`、`PeekPrimaryPill`、`PeekTextAction` 与玻璃槽三段式 `StrategySegmentControl`。
- [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)：玻璃化顶部一体化搜索浮岛、下拉搜索结果卡、右侧紧凑控件栈、`ZoomGlassCapsule`、Toast/编辑胶囊与备选差值气泡。
- [MapViewport.kt](../../android/app/src/main/java/cn/meridian/pocket/MapViewport.kt)、[Theme.kt](../../android/app/src/main/java/cn/meridian/pocket/Theme.kt)：比例尺与指北罗盘切换至 `GlassSurface` / `GlassIconButton`；新增 `chevronLeft` / `chevronRight` 图标。
- [GlassThemeTest.kt](../../android/app/src/test/java/cn/meridian/pocket/GlassThemeTest.kt)（新增）：覆盖 `DrawerMath` 三段高度、滑动吸附速度、点击循环与双击返回时间窗断言。

### 验证结果
- 桌面端类型检查：`npm run typecheck` 通过。
- Android 校验与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**103 / 103 通过**，含新增 4 项 `GlassThemeTest`）、`:app:assembleDebug`、`:app:assembleRelease` 全部通过（`1m 10s`，零编译警告）。
- APK 完整性校验：`check-apks.cjs` ✅ 通过（`Meridian-Android-0.4.0-arm64-release.apk`，`20,687,404` 字节，SHA-256 `3ab625d9f64ec05f317d85fae8a699a0f318c99eba1659a84f8ed0dd34f0d803`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）。
- 模拟器 `Medium_Phone_API_36.1` 实测（零 `E Meridian:` / `AndroidRuntime` 错误）：
  - `startup location=ip(位置已省略)` ✅，分层返回与根目录单次 Back 不退出（`AFTER_LAYERED_BACK_FOCUS=...MainActivity`）✅。
  - `dumpsys gfxinfo`（覆盖冷启动、日夜切换、三段抽屉动画、沉浸切换与横屏旋转共 `273` 帧）：`50th = 18 ms`、`90th = 42 ms`、`95th = 53 ms`，GPU `50th = 12 ms`、`90th = 17 ms`、`95th = 19 ms`。
  - 6 张实测截图核验：`p2-light-peek.png`（浅色 Peek 留出 >80% 地图）、`p2-light-half.png`（浅色 Half 玻璃质感锐利）、`p2-dark-half.png`（深色黑曜 Half 策略胶囊高对比度）、`p2-dark-expanded.png`（深色 Expanded ~75%，注：抽屉滑过右侧 `-`/沉浸按钮时隐约可见其底层轮廓，可在 Phase 3 顺手在 `EXPANDED` 态淡出右侧工具栈）、`p2-immersive.png`（全图沉浸）、`p2-landscape.png`（横屏 `336dp` 可收起左侧悬浮玻璃工作台）。

---

## 条目 `2026-12-24 #2`：Phase 3 规划功能全面对齐桌面端 + Phase 2 展开态右侧工具栈收口

### 需求
1. **Phase 2 细节收口**：竖屏抽屉处于 `EXPANDED`（~75%）展开态时自动淡出右侧地图工具栈并同步禁用其点击/触摸事件接收。
2. **Phase 3 核心对齐**：
   - 紧凑 5 键编辑排（`撤销 / 重做 / 返程 / 清空 / 手动连线 Freehand`）与三策略「全线 / 下一段」作用域。
   - 路段风险分组审视（桥隧 / 逆行 / 渡轮 / 陡坡与待核）、点击联动定位、一键 150 m `No-Go` 避让绕行（零改动 `brouter-core`）、确认忽略与恢复全部忽略。
   - `Cue Points` 五类提示增删改与中英关键词自动识别（对齐 `CUE_TYPE_META` & `inferCueTypeFromText`），并在 FIT 导出按轨迹顶点精准写入标准 `course_point`（`generic=0 / summit=1 / water=3 / food=4 / campsite=27`）。
   - `.meridian` v1 完整序列化/反序列化 `avoid`、`direct` 与 `cues`，放宽不必要只读锁并严守 `prohibited` / `unverified` 安全红线。
   - 可折叠坡度色阶交互式海拔图（`ElevationSheet.kt`），缺测高程严格保持 `null` 不补零，支持触控与鼠标悬停/拖拽联动原生游标。
   - 全部新增覆盖物（No-Go 圆、风险高亮段、Freehand 线、Cue 标）走 MapLibre Native `GeoJsonSource` 并经 `CoordTransform` 保证高德 `GCJ-02` 零偏移；接通桌面右键路线菜单 Phase 3 动作。

### 新增与修改文件
- [PlanningModels.kt](../../android/app/src/main/java/cn/meridian/pocket/PlanningModels.kt)（新增）：`AvoidPoint`、`CueKind`、`CuePoint`、`inferCueKindFromText`、`formatCueDisplayText`、`StrategyScope`、`RouteRisk`、`formatNogosParam`、`nogoCirclePolygon`、`trackConflictsWithNogos`、`RiskAudit` 与 `computeEdgeGradePct`。
- [ElevationSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/ElevationSheet.kt)（新增）：可折叠坡度色阶海拔图，严格保留 `null` 缺测段与估算虚线段，支持触控与鼠标悬停/拖拽联动原生游标及陡坡徽章定位/忽略。
- [PlanningToolsPanel.kt](../../android/app/src/main/java/cn/meridian/pocket/PlanningToolsPanel.kt)（新增）：`EditToolbar5`、`FreehandBanner`、`RiskReviewSection`、`AvoidPointsSection`、`CuePointsSection` 与 `CueEditorSheet`。
- [Domain.kt](../../android/app/src/main/java/cn/meridian/pocket/Domain.kt)、[Route.kt](../../android/app/src/main/java/cn/meridian/pocket/Route.kt)、[Roads.kt](../../android/app/src/main/java/cn/meridian/pocket/Roads.kt)：`Plan` 扩展 `avoid`/`cues`/`directLegs`/`dismissedRisks`/`reversed()`/`clearLegBendsAt()`；`Track` 扩展 `risks` 与 `directTrack()`（缺测高程保持 `null`）；`Roads.kt` 自动检出逆行/桥隧/渡轮/陡坡风险。
- [Engine.kt](../../android/app/src/main/java/cn/meridian/pocket/Engine.kt)、[RoutingCoordinator.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingCoordinator.kt)：零改动 `brouter-core` 接入 `RoutingContext.nogopoints`（按 BRouter `prepareNogoPoints` 规则以 `name = "nogo<radius>"`、`nogoWeight = Double.NaN`、`isNogo = true` 构造）；在线端 `params["nogos"]` 自动剔除隐私区内避让点并复核返回轨迹；支持 `directLegs` 混算。
- [RouteFiles.kt](../../android/app/src/main/java/cn/meridian/pocket/RouteFiles.kt)、[MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)：FIT `course_point` 写入五类标准枚举字节并严格按 `along` 升序锚定轨迹顶点。
- [Portable.kt](../../android/app/src/main/java/cn/meridian/pocket/Portable.kt)、[PortableReader.kt](../../android/app/src/main/java/cn/meridian/pocket/PortableReader.kt)：完整往返 `avoid` / `cues` / `direct` 与风险列表，按顶点切点精确恢复 `directLegs`，严守 `prohibited`/`unverified`/未知风险/混合高德只读红线。
- [MapStyles.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyles.kt)、[NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：新增原生 `nogos-src`/`nogos-fill`/`nogos-line`、`risk-highlight-src`、`freehand-src`、`cues-src`/`cues-layer` 位图图标图层并统一经 `CoordTransform` 纠偏。
- [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)、[RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)、[UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)、[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)、[Theme.kt](../../android/app/src/main/java/cn/meridian/pocket/Theme.kt)：竖屏 `EXPANDED` 自动淡出并卸载右侧工具栈；接入 5 键工具栏、策略作用域、风险/避让/码表提示区块、`ElevationSheet`、右键路线菜单与分层返回收口；移除旧 `Profile`。
- [Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)：模拟器升级实测捕获 Gson 反序列化旧草稿时将 Kotlin 非空集合注入为 `null` 的崩溃隐患；已在 `DraftCodec.decode` 防御性清洗全部新增集合并自动重算旧草稿 `risks`，保留用户数据无感升级。
- [Phase3PlanningTest.kt](../../android/app/src/test/java/cn/meridian/pocket/Phase3PlanningTest.kt)（新增）：8 项单测覆盖 Cue 分类、返程/清改道、No-Go 参数与几何、风险审计与 `null` 高程、真实本地 BRouter 150 m 避让绕行、`.meridian` v1 往返、FIT `course_point` 样本导出及旧草稿 Gson 兼容迁移。

### 验证结果
- 桌面端类型检查：`npm run typecheck` 通过。
- Android 内核与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**111 / 111 通过**，零失败，零警告）。
- FIT 校验：`node android/tools/check-fit.mjs android/app/build/phase3/cue-check` ✅（`fitHeaderCRC: true`、`fileCRC: true`、`decodeErrors: 0`、`maxDeltaDeg: 4.19e-8`，完整输出 `generic / water / food / summit / campsite` 7 个 `course_point`）。
- APK 校验：`check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`20,736,556` 字节，SHA-256 `d4b7eb464e9eb51a7c474c453e9476015ce43ed06d26fcffaaa8629db52353cd`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）。
- 模拟器 `Medium_Phone_API_36.1` 实测（保留旧 `meridian.db` 覆盖升级，零崩溃/零 `Mbgl:E`）：
  - `EXPANDED_RIGHT_TOOLS_VISIBLE=False` ✅（展开态右侧工具栈已完全移除且不可点击）。
  - 截图核验并二次修复浅色模式 `slotBg.copy(alpha = ...)` 过深问题：`p3-light-expanded-fixed.png`、`p3-freehand-route.png`、`p3-dark-expanded.png`、`p3-landscape-fixed.png`。
  - `dumpsys gfxinfo`（`428` 帧）：`Janky = 26 (6.07%)`、`50th = 17 ms`、`90th = 27 ms`、`95th = 34 ms`；GPU `50th = 13 ms`、`90th = 19 ms`、`95th = 20 ms`、`99th = 25 ms`。

---

## 条目 `2026-12-24 #3`：Phase 3.5 UI 极简去卡片重构 + 常规模拟器全局键鼠交互落地

### 需求
1. **工作台极简去卡片重构（1:1 复刻桌面端 `index.css` 与 `PlannerSidebar.tsx`）**：
   - 全工作台统一 `16.dp` 水平安全留白，消除裁切贴边。
   - 顶部顺序改为：**34dp 翡翠绿 `#07835E` 实底策略切换条**（微淡槽底 `alpha <= 8%`）→ **极简细线 `.strategy-scope`（左 `1.dp` 分割线，右纯文本 `全程 | 下一段`）** → **无卡片底色 5 键编辑排**（`撤销 / 重做 / 返程 / 清空 / 手动`，下方单条 `1.dp` 分割线，合并去除重复手动连线 Toast）。
   - 移除主面板常驻 `OutlinedTextField`「路线名称」大输入框与「保存」按钮，改为标题旁轻量铅笔图标行内重命名。
   - 压缩「缺少路网」提示为单行细线提示条（`36.dp` 高，左文右「下载」文字按钮），移除巨型实心大绿条按钮。
   - 途经点列表去卡片化，改为无底色纵向时间轴（`20.dp` `起 / 1 / 终 / 改` 圆标 + `1.dp` 竖线串联 + 精简 4 位坐标、彻底删除 `WGS-84` 副标题 + 紧凑图标按钮上下移/删除 + 连线旁轻量分段策略胶囊）。
   - `ElevationSheet`、`RiskReviewSection`、`AvoidPointsSection`、`CuePointsSection` 同步去卡片化，靠留白与 `1.dp` 细线分层。
2. **彻底打通默认 Android Emulator 全局键盘与鼠标交互**：
   - `MainActivity.dispatchKeyEvent()` 全局接管硬件键盘快捷键（支持长按连续缩放/平移、`Esc` 始终生效且不退 App）。
   - 自动识别模拟器环境（`isLikelyEmulator()`）并在「设置」页新增「桌面键鼠交互模式」开关（模拟器默认开启、真机默认关闭）；开启后即使 Qt 宿主将鼠标左键转为 `SOURCE_TOUCHSCREEN`，依然严格执行「空图双击设起点 / 单击续点 / 拖点拖线 / `Shift+点击` 或长按路线菜单」，同时完整保留真实 `SOURCE_MOUSE` / `scrcpy --mouse=uhid` 滚轮锚点缩放、右键菜单与悬停光标。

### 修改文件
- [GlassTheme.kt](../../android/app/src/main/java/cn/meridian/pocket/GlassTheme.kt)：新增 `emeraldFill = #07835E` 与 `hairline`；槽底 `slotBg` 收紧至 `0x120F172A`（浅 `7%`）/ `0x14FFFFFF`（深 `8%`）。
- [Theme.kt](../../android/app/src/main/java/cn/meridian/pocket/Theme.kt)、[PlanningModels.kt](../../android/app/src/main/java/cn/meridian/pocket/PlanningModels.kt)：新增 `pencil` 图标；`StrategyScope.ALL` 改为 `全程`。
- [RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)：统一 `16.dp` 边距；标题栏行内重命名；翡翠绿策略栏 + 细线 `全程 | 下一段`；单行缺路网细线提示条；无卡片纵向时间轴 `WorkbenchWaypoints`（含上下移、删除、去 `WGS-84`）。
- [PlanningToolsPanel.kt](../../android/app/src/main/java/cn/meridian/pocket/PlanningToolsPanel.kt)、[ElevationSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/ElevationSheet.kt)：去除全部厚重灰底圆角卡片，改为通透玻璃面 + `1.dp` 细线分隔；精简手动连线单行细线提示。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)、[Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)、[RoutingSettings.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingSettings.kt)：新增 `renamingTitle`、`reorderPin()`、`desktopInputMode` 持久化与设置开关；移除 `toggleFreehand()` 重复 Toast。
- [DesktopPointerAdapter.kt](../../android/app/src/main/java/cn/meridian/pocket/DesktopPointerAdapter.kt)、[MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)、[NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)、[UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：扩展全局快捷键（`=`/`+`/`-`、`↑↓←→`/`WASD`、`Shift+←/→`、`N`/`U`/`F`/`M`/`Ctrl+Z`/`Ctrl+Y`/`Ctrl+Shift+Z`/`Esc`），落地 `touch-as-mouse` 单指桌面点选、`Shift+点击` 路线菜单与多指捏合透传。
- [DesktopPointerTest.kt](../../android/app/src/test/java/cn/meridian/pocket/DesktopPointerTest.kt)：扩展全套快捷键、`isLikelyEmulator()` 与 `StrategyScope` 断言。

### 验证结果
- `:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**112 / 112 通过**，零警告）、`:app:assembleDebug`、`:app:assembleRelease` 全部通过。
- `check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`20,752,940` 字节，SHA-256 `25585250c9baaeccd57fdd685ab30dd87a9d78afc70863eef7858f597028776d`）。
- `check-fit.mjs` ✅（`fitHeaderCRC: true`、`fileCRC: true`、`decodeErrors: 0`）。
- 常规模拟器 `Medium_Phone_API_36.1`（`ranchu / sdk_gphone64_x86_64`，**无 `scrcpy`**）实测：
  - **键盘日志**：`ZOOM_IN`、`ZOOM_OUT`、`PAN_RIGHT`、`RESET_NORTH`、`TOGGLE_FULLSCREEN`、`ESCAPE`、`UNDO`、`REDO` 全部命中并实际触发（`AFTER_KEYS_FOCUS=...MainActivity`，零异常）。
  - **触控模拟桌面点击**：空图单击忽略 → 空图双击在诺维娜落下 `起` 点 → 单击追加 `终` 点并展示单行 `缺少 E100_N0.rd5  下载` 与纵向时间轴。
  - **去卡片核验**：`HAS_WGS84=False`、`HAS_BIG_BTN=False`、`HAS_ROUTE_NAME_FIELD=False`。
  - **截图**：`p35-half-missing-day.png`、`p35-timeline-day.png`、`p35-half-missing-light.png`、`p35-timeline-light.png`（暗色时间轴）。
  - **`dumpsys gfxinfo`（`645` 帧）**：`Janky = 35 (5.43%)`、`50th = 18 ms`、`90th = 27 ms`、`95th = 31 ms`；GPU `50th = 13 ms`、`90th = 19 ms`、`95th = 21 ms`。

---

## 条目 `2026-12-24 #4`：Phase 4 双端同用户加密无感联动与「我的路书」统一同步视图

### 需求
- 打通 Windows 桌面端 ↔ Android 端同用户无感同步与一键画布接力（Handoff），告别手动导入/导出文件，同时保留原有 `lan-transfer.ts` 给临时对外分享。
- 严格复用 `.meridian` v1 字节流及其 `documentId` / `revision` / `parentManifestSha256` 版本血缘；解耦 `SyncEngine` 与 `SyncTransport`（为后续 Phase 4.5 `WebDavTransport` 预留统一接口）。
- 坚守安全与架构红线：不改动 `brouter-core` / `.brf` 权重；Android 端保持 `usesCleartextTraffic="false"`；`SyncClient` 使用独立 TLS 证书指纹固定 `OkHttpClient`（不复用 `mapClient`、不全局忽略校验）；`MeridianDb` 升级 v2 并提供显式 `MIGRATION_1_2`（禁止破坏性清库）。

### 修改与新增文件

**桌面端（TypeScript / Electron / React）：**
- [sync-protocol.ts](../../src/shared/sync-protocol.ts)（新增）：共享同步索引类型、`normalizeCertFingerprint`、`buildPairingUri` / `parsePairingUri`、`reconcileSyncIndex`（`SKIP / PULL / PUSH / DELETE_LOCAL / DELETE_REMOTE / CONFLICT` 冲突分叉保护）。
- [device-sync.ts](../../src/main/io/device-sync.ts)（新增）：纯 Node 生成持久化 ECDSA P-256 自签 X.509 v3 DER 证书（计算 `certSha256`）；`isTrustedSyncRemote` 限定回环、同子网 LAN 与 Tailscale `100.64.0.0/10`；HTTPS + RFC 6455 WebSocket 服务端（拒绝 CORS `Origin`，提供 `/api/v1/pair`、`/status`、`/books`、`/books/:docId/:sha`、`PUT/DELETE /books/:docId`、`/ws`）；UDP `224.0.0.251:5353` mDNS 广播 `_meridian-sync._tcp.local`；120s 一次性配对令牌二维码、`unpairDevice()` 与 `pushHandoff()`。
- [meridian-book.ts](../../src/shared/meridian-book.ts)、[book-copies.ts](../../src/main/io/book-copies.ts)：扩展 `MeridianBookCopyMeta` 可选 `manifestHash` / `parentManifestSha256`，新增 `getRawBytes(id)`。
- [ipc.ts](../../src/shared/ipc.ts)、[index.ts](../../src/preload/index.ts)、[ipc-handlers.ts](../../src/main/ipc-handlers.ts)：接入 `SYNC_GET_STATUS`、`SYNC_START_PAIRING`、`SYNC_UNPAIR_DEVICE`、`SYNC_PUSH_HANDOFF`、`SYNC_EVENT` 与 `before-quit` 清理。
- [App.tsx](../../src/renderer/src/App.tsx)、[Modals.tsx](../../src/renderer/src/components/Modals.tsx)：桌面端新增 `onSyncEvent` 更新轻提示；「传给手机」弹窗拆分 **「永久联动」**（状态、发送到手机当前画面、已绑定设备管理/解绑、配对二维码与可复制配对码）与 **「临时互传」**（保留原 `LanTransferManager`）。
- [device-sync.test.ts](../../src/tests/device-sync.test.ts)（新增）：4 项测试覆盖自签证书生成、指纹固定 TLS 配对、CORS 与复用令牌拦截、`.meridian` v1 字节流上传/下载往返及 `reconcileSyncIndex` 分叉保护。

**Android 端（Kotlin / Java / Compose）：**
- [SyncProtocol.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncProtocol.kt)（新增）：同步协议镜像与解耦的 `SyncTransport`、`LocalSyncStore`、`SyncEngine`。
- [SyncClient.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncClient.kt)（新增）：独立 `SyncTls.buildPinnedClient(certSha256)` 严格校验叶证书 SHA-256；`LanDirectTransport` 支持 `[lastGood, staticHost, discoveredHost, ...hosts]` 回退直连；`pairWithDesktop()` 与 `SyncWebSocketClient` 实时监听。
- [SyncDiscovery.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncDiscovery.kt)（新增）：`NsdManager` 自动发现 `_meridian-sync._tcp.`（修复 `nsd?.discoverServices` 可空调用）。
- [SyncPairingSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncPairingSheet.kt)（新增）：`QrScannerDialog`（`Camera2` + `YUV_420_888` + ZXing）、`DeviceSyncSheet`（扫码绑定 / 手动粘贴 `meridian://pair?...` / 静态 IP 直连 / 同步与解绑）、`MyBooksSheet`（统一「我的路书」视图，含 `已同步 / 待同步 / 冲突分支 / 仅本机` 状态与软删除、外部导入入口）。
- [AndroidManifest.xml](../../android/app/src/main/AndroidManifest.xml)、[build.gradle](../../android/app/build.gradle)：声明 `CAMERA` 与 `android.hardware.camera required="false"`，保持 `usesCleartextTraffic="false"`；引入离线缓存的 `com.google.zxing:core:3.5.4`。
- [MeridianDb.java](../../android/app/src/main/java/cn/meridian/pocket/MeridianDb.java)、[Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)：Room 升级 `version = 2` 新增 `BookRow` 与 `BookDao`，提供显式 `MeridianMigrations.MIGRATION_1_2`；长期配对凭据与 `deviceId` 存入 `AndroidKeyStore` AES-GCM。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)、[RoutingSettings.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingSettings.kt)、[UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)、[RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)：接入 1.5 s 防抖后台推送、接力提示条（`incomingHandoff`）、「设置 → 设备联动（电脑同步）」与「我的路书」统一入口及分层 `BackHandler`。
- [SyncProtocolTest.kt](../../android/app/src/test/java/cn/meridian/pocket/SyncProtocolTest.kt)（新增）：6 项单测覆盖配对 URI 编解码、证书指纹校验与同步状态机。

### 验证结果
- 桌面端：`npm run typecheck` ✅；`src/tests/device-sync.test.ts` **4 / 4 通过**；全量 Vitest **60 / 60 文件、799 / 799 项通过**。
- Android 内核与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**118 / 118 通过**，13 个测试类：`CoordinatorTest` 17、`CoordTransformTest` 4、`DesktopPointerTest` 4、`GlassThemeTest` 4、`MapStylesTest` 8、`MapViewportTest` 4、`OfflineTest` 7、`Phase3PlanningTest` 8、`PortableTest` 15、`ResilienceTest` 12、`SegmentsTest` 9、`SyncProtocolTest` 6、`WindowsGoldenTest` 20）、`:app:assembleDebug`、`:app:assembleRelease` 与 `lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,031,516` 字节，SHA-256 `c2fcfc9c240ede0ef0283068c2077398881599551dcb1e9c75afff5e5a0dabcf`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）。
- 模拟器 `Medium_Phone_API_36.1` 覆盖升级实测（保留旧 v1 `meridian.db`，`lastUpdateTime=2026-12-24 12:59:51`）：
  - `MIGRATION_1_2` 静默升级成功，启动与打开「我的路书」查询新表 `books` 零 `AndroidRuntime:E` / `Meridian:E` / `SQLiteLog:E` / `Room:E`。
  - 截图核验：`p4-sync-sheet.png`（设置 → 设备联动，含 `扫码绑定电脑` 与 `meridian://pair?...` 手动配对兜底）、`p4-my-books.png`（我的路书统一列表，含 `未绑定电脑` / `导入路书` / `导入 GPX`）。
  - 热帧 `dumpsys gfxinfo`（切换后仅采到 3 帧，`50th / 90th / 95th / 99th = 17 ms`）。
  - `check-fit.mjs` 未重跑（默认路径 `deliverables/v0.3.0/test/edited.fit` 不存在，Phase 4 未改动 FIT 导出）。

---

## 条目 `2026-12-24 #5`：Phase 4 实网 3 处收口 + Phase 5 骑行随行定位、进度智能识别与路上改线

### 需求
- **Phase 4 实网收口**：
  1. `SyncTls.buildPinnedClient` 同时校验叶证书 SHA-256 指纹与私网 / Tailscale（`100.64.0.0/10`）/ 回环 / `.local` 主机范围，兼容动态局域网与 Tailscale IP。
  2. Windows 桌面端在已存在配对设备时启动即自动静默开启 HTTPS/WSS + mDNS 联动服务（无需手动点开「传给手机」弹窗）。
  3. 提高「设备联动」与「我的路书」`ModalBottomSheet` 不透明度消除透底，核查确认无重复手动连线 Toast。
- **Phase 5 核心新增（零改动 `brouter-core` / `.brf`）**：
  - 恢复 `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` 正常声明（冷启动绝不弹窗索权，仅在点击右侧「随行定位」按钮时动态申请）；采用零 GMS 原生 `LocationManager`（`GPS_PROVIDER` 优先 + `NETWORK_PROVIDER` 回退，前后台自动启停，过滤 `accuracy > 80 m` 与瞬移毛刺）。
  - 防跳变单调滑动窗口（`[lastAlong - 150 m, lastAlong + 800 m]`）+ 航向角惩罚（`speed >= 1.2 m/s`），避免原路往返与 8 字环线跳变；支持 `ON_ROUTE` / `OFF_ROUTE` / `ARRIVED` 三态判定、缺测 `null` 不补零剩余爬升、`splitTrackAtAlong` 与手动锚定兜底。
  - 全部覆盖物走 MapLibre 原生图层（`route-ridden-line`、`rider-acc-fill` / `rider-acc-line`、`rider-layer`），统一经 `CoordTransform` 支持高德 GCJ-02 与 OSM WGS-84；手势拖动自动解除跟随。
  - 极简 Peek「骑行下一阶段仪」（`RidePeekBar`）、顶部 `OffRouteBanner` 及路上 3 个高频一键改线动作（从当前位置接回下一站 / 跳过下一途经点 / 搜点插到下一站前，全部支持 Undo 与 Phase 4 自动回传）。

### 修改与新增文件

**Phase 4 收口：**
- [SyncClient.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncClient.kt)、[SyncProtocolTest.kt](../../android/app/src/test/java/cn/meridian/pocket/SyncProtocolTest.kt)：新增 `SyncTls.isAllowedSyncHost(host)` 并补齐动态 Tailscale IP 与错误指纹的 `hostnameVerifier` 单测。
- [ipc-handlers.ts](../../src/main/ipc-handlers.ts)、[device-sync.test.ts](../../src/tests/device-sync.test.ts)：启动时检测 `deviceSync.getStatus().devices.length > 0` 自动静默 `start()`，补充重启重载测试。
- [UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)、[SyncPairingSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncPairingSheet.kt)：`Sheet` 新增 `opaque` 参数（`alpha = 1f`），「设备联动」与「我的路书」启用不透明底色。

**Phase 5 新增与接线：**
- [AndroidManifest.xml](../../android/app/src/main/AndroidManifest.xml)：移除位置权限 `tools:node="remove"`，声明 `ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION` 及 `android.hardware.location.gps required="false"`（保持 `usesCleartextTraffic="false"`）。
- [RideLocationProvider.kt](../../android/app/src/main/java/cn/meridian/pocket/RideLocationProvider.kt)（新增）：`RiderFix`、`LocationFilter`、`RideLocationProvider`。
- [RouteProgressEngine.kt](../../android/app/src/main/java/cn/meridian/pocket/RouteProgressEngine.kt)（新增）：`RideStatus`、`FollowMode`、`RideProgressState`、`RouteProgressEngine`、`RidePlanMutations`。
- [RideStatusCard.kt](../../android/app/src/main/java/cn/meridian/pocket/RideStatusCard.kt)（新增）：`RidePeekBar` 与 `OffRouteBanner`。
- [MapStyles.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyles.kt)、[NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：新增 `route-ridden`、`rider-acc-src`、`rider-src` 原生图层与 `rider-dot` / `rider-arrow` 位图、`buildSimpleLineGeoJson(..., color)`、`updateRiderOverlay`、`applyFollowCamera` 及拖动自动释放跟随。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)、[MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)、[MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt)、[RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)、[ElevationSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/ElevationSheet.kt)、[WaypointSheets.kt](../../android/app/src/main/java/cn/meridian/pocket/WaypointSheets.kt)、[UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：接入薄层状态、前后台启停、右侧「随行定位」按钮（按需申请权限）、`OffRouteBanner`、`RidePeekBar`、途经点「设为当前位置」、海拔图「标在此处」、路线右键「标记我在这里」及选点弹层「插到下一站前」。
- [RouteProgressEngineTest.kt](../../android/app/src/test/java/cn/meridian/pocket/RouteProgressEngineTest.kt)（新增）：8 项单测覆盖直线推进、原路往返防跳、8 字环线交叉、3 次偏航与恢复、缺测高程 `null`、`LocationFilter`、无缝切分与 3 种改线变换。

### 验证结果
- 桌面端：`npm run typecheck` ✅；全量 Vitest **60 / 60 文件、799 / 799 项通过**。
- Android 内核与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**126 / 126 通过**，14 个测试类，含 `RouteProgressEngineTest` 8 / 8、`SyncProtocolTest` 6 / 6）、`:app:assembleDebug`、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,064,372` 字节，SHA-256 `e14371c8bcce7b5485eb2886ae48bc91f0cf0254ff6ed2ff6fbfd012aa00b037`）。
- 模拟器 `Medium_Phone_API_36.1` 实测（覆盖升级 `lastUpdateTime=2026-12-24 13:33:06`，零 `AndroidRuntime:E` / `Meridian:E` / `SQLiteLog:E` / `Room:E` / `Mbgl:E`）：
  - `p5-sync-opaque.png`：纯白不透明弹窗，无透底。
  - `p5-manual-peek.png`：手动锚定至途经点 1 后，已骑段置灰、剩余路线保持翡翠绿、蓝点精准贴合分界点，Peek 切换为 `第 2/3 段 · 距Lavender 3... +27 m · 跳过 · 退出`。
  - `p5-off-route.png`：通过 `adb emu geo fix` 注入定位后，原生蓝点精准落于对应道路位置。
  - `p5-amap-rider.png`：连续偏航定位触发顶部 `● 已偏离路线 1644 m  接回下一站` 胶囊与底栏红标 `接回`；跨区瞬移（新加坡 → 上海，> 2,600 km/s）被 `LocationFilter` 正常拦截。
  - 高德底图在境外（新加坡）无街景瓦片，国内城区 GCJ-02 贴合建议真机实测确认。
  - `dumpsys gfxinfo`：拖动过程仅触发 3 帧 Compose UI 重绘（`50th / 90th / 95th / 99th = 18 ms`），地图持续走 `SurfaceView` 原生渲染。

---

## 条目 `2026-12-24 #6`：对标桌面端的按需自动下载路网（RD5）与 LRU 容量上限

### 需求
- 无需用户手动安装路网，与 Windows 桌面端（`src/main/routing/brouter-tiles.ts`）一致：在线算路优先；无法在线时按当前路线需要自动下载对应 5°×5° RD5 分片并自动重算。
- 新增可配置 LRU 缓存容量上限（`512 MB` / `1 GB` 默认 / `2 GB`），超限自动清理最久未用且非当前路线占用的分片；保持严格离线 / 隐私区 / 隔离路书门禁零外发，且绝不改动 `brouter-core` / `.brf`。

### 修改文件
- [SegmentsStore.kt](../../android/app/src/main/java/cn/meridian/pocket/SegmentsStore.kt)：新增 `rd5-cache.json`（位于 `root`，保持 `segments4/` 仅存 `.rd5` 文件）、`SUPPORTED_TILE_LIMITS_MIB`（`512` / `1024` / `2048`）、`touch()`、`trimToLimit(protectedTiles, targetRatio)`（在 `roads.write` 锁下淘汰最久未用瓦片，绝不中断正在进行的算路）、`setLimitMiB()`、`clearAll()` 与 `usageBytes()`；`download()` 接收 `protectedTiles` 防止同条路线新下载分片互相淘汰。
- [RoadLibrary.kt](../../android/app/src/main/java/cn/meridian/pocket/RoadLibrary.kt)：暴露 `limitMiB`、`usageBytes`、`autoMode`、`queueIndex`、`queueCount`；新增 `ensureMissing(tiles, protectedTiles, onAllReady, onFailed)` 顺序断点续传队列、`setLimitMiB()` 与 `clearCache()`。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：遇到 `MissingSegmentException` 且满足 `label == "route" && canDownload` 时按 `autoFetchedEpoch` 自动触发一次 `library.ensureMissing(...)`，全部校验安装后自动 `retry()`；`localWithNogos()` 调用 `library.store.touch(requiredTiles(p))` 更新 LRU 热度；`invalidate()` 同步取消过期自动下载。
- [RoutePanel.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutePanel.kt)、[RoutingSettings.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingSettings.kt)、[SegmentsSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/SegmentsSheet.kt)、[MapLayersSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/MapLayersSheet.kt)：单行自动获取进度条（含百分比、队列计数与「取消」）、设置页与缓存管理页统一升级为「路网自动缓存」（`已用 X / 上限 Y` + **`512 MB | 1 GB | 2 GB`** 切换 + 「清空缓存」二次确认）。
- [SegmentsTest.kt](../../android/app/src/test/java/cn/meridian/pocket/SegmentsTest.kt)：新增 4 项单测覆盖 `rd5-cache.json` 隔离位置、LRU 淘汰与保护集、`limitMiB` 持久化与 `clearAll` 保护。

### 验证结果
- `:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**130 / 130 通过**，`SegmentsTest` **13 / 13**）、`:app:assembleDebug`、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- `node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,080,756` 字节，SHA-256 `cb73a081a29d7e90008d50feefcf32b57986f2f911771122e3dd975fc44d6346`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）。
- 模拟器 `Medium_Phone_API_36.1` 实测（零 `AndroidRuntime:E` / `Meridian:E` / `SQLiteLog:E` / `Room:E`）：
  - 启动即自动完成缺失分片下载校验，设置页实测显示 **`已用 34.16 MiB / 1 GB · 共 1 块`** 及 **`512 MB | 1 GB | 2 GB`** 容量上限切换（见 `p5-cache-settings.png`）。

---

## 条目 `2026-12-24 #7`：Phase 5.5 收官打磨（Wi-Fi 静默预缓存、屏幕常亮、自适应图标与国内高德 GCJ-02 实测）

### 需求
1. **Wi-Fi 后台静默预热路网**：在非计费 Wi-Fi（`NET_CAPABILITY_NOT_METERED`）下，完成规划或电脑同步接力后静默预缓存当前路线缺失的 RD5 分片（严守离线/隐私门禁、LRU 容量上限与保护集，蜂窝流量下绝不预热）；设置页新增开关（默认开启）。
2. **骑行看图体验与品牌一致性**：随行跟车/定位期间按需启用 `FLAG_KEEP_SCREEN_ON`；优化 `RidePeekBar` 长地名截断排版确保段数/距离/爬升永不挤压；`设置` 弹窗补齐 `opaque = true` 消除淡透底并修正说明文案孤字折行；补齐对齐桌面端 `build/icon.svg` 的标准 Android Adaptive Icon。
3. **国内场景定向验证**：在上海城区切至高德底图（GCJ-02），使用 `adb emu geo fix` 实测蓝点、已骑置灰段、剩余高亮段、偏航胶囊及一键接回下一站零偏移对齐。

### 修改与新增文件
- [Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)、[RoadLibrary.kt](../../android/app/src/main/java/cn/meridian/pocket/RoadLibrary.kt)、[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：新增 `autoPrewarmWifi`（默认 `true`）、纯函数 `shouldPrewarmTilesOnWifi()`、`ensureMissing(..., silent = true)`、`isUnmeteredNetwork()` 与 `prewarmRouteTilesIfWifi()`（接在 `compute()` 成功与 `acceptHandoff()` 后，不触发重算）。
- [RoutingSettings.kt](../../android/app/src/main/java/cn/meridian/pocket/RoutingSettings.kt)：`Sheet(..., opaque = true)`，新增「Wi-Fi 下自动预缓存当前路书路网」开关，优化单行说明文案。
- [UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)：`rideTrackingActive || followMode != FREE` 期间挂载 `FLAG_KEEP_SCREEN_ON`，退出或销毁立即清除。
- [RideStatusCard.kt](../../android/app/src/main/java/cn/meridian/pocket/RideStatusCard.kt)：`RidePeekBar` 拆分途经点名与距离/爬升节点，保证 `tnum` 数字永不裁切、长站名优雅省略。
- [ic_launcher_background.xml](../../android/app/src/main/res/drawable/ic_launcher_background.xml)、[ic_launcher_foreground.xml](../../android/app/src/main/res/drawable/ic_launcher_foreground.xml)、[ic_launcher.xml](../../android/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml)、[ic_launcher_round.xml](../../android/app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml)、[AndroidManifest.xml](../../android/app/src/main/AndroidManifest.xml)：补齐矢量 Adaptive Icon（翡翠渐变 + 等高线 + 罗盘指针）。
- [SegmentsTest.kt](../../android/app/src/test/java/cn/meridian/pocket/SegmentsTest.kt)：新增 `wifiPrewarmGateBlocksMeteredDisabledPrivacyAndCompleteCache` 单测。

### 验证结果
- 桌面端：`npm run typecheck` ✅；全量 Vitest **60 / 60 文件、799 / 799 项通过**。
- Android 内核与全量单测：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**131 / 131 通过**，14 个测试类，`SegmentsTest` **14 / 14**）、`:app:assembleDebug`、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,083,972` 字节，SHA-256 `8a265f0e9e8991a63a076ed5d932af37511161b589b1548712a9fc11686b1d6f`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）；`aapt2 dump badging` 确认 Adaptive Icon 资源 `res/BW.xml` 已打包生效。
- 模拟器 `Medium_Phone_API_36.1` 国内上海高德底图（GCJ-02）实测（零 `AndroidRuntime:E` / `Meridian:E` / `SQLiteLog:E` / `Room:E` / `Mbgl:E`）：
  - `p55-settings-opaque.png`：纯白不透明设置弹窗，含 `512 MB | 1 GB | 2 GB` 上限、`Wi-Fi 下自动预缓存当前路书路网` 开关及单行无折行说明。
  - `p55-china-amap-route.png`：上海人民广场 → 外滩中心 → 外白渡桥，高德底图道路与黄浦江杨复线轮渡段严丝合缝。
  - `p55-china-amap-offroute.png`：200 m 比例尺下（外滩·中央 / 汉口路 / 四川中路），已骑置灰段、剩余高亮段与 GPS 蓝点完全贴合高德道路，顶部弹出 `● 已偏离路线 178 m  接回下一站`，底部 `RidePeekBar` 完整展示 `第 2/2 段 · 距121.490500,31.242000 · 4.8 km · +62 m · 接回` 及 `注意 2.4 km · 隧道 24 m`。
  - `p55-china-amap-rejoin.png`：点击 `接回下一站` 后即时从外滩·中央蓝点沿真实道路重算接回（`5.26 km`、`70 m`、`91 m`、`陡坡 1`），支持撤销。

---

## 条目 `2026-12-24 #8`：Meridian M1 可靠局域网互联（固定端口 + 多路发现 + 单一状态机 + 桌面单一入口）

### 核心改造
1. **Windows 桌面端**：
   - 将 `src/main/io/device-sync.ts` 拆分为 `src/main/io/sync/{state.ts,discovery.ts,pairing.ts,firewall.ts,server.ts,index.ts}`（原文件保留兼容导出），单文件全部 ≤ 600 行。
   - 固定端口池 `SYNC_PORTS = [48443, 48444, 48445, 48446, 48447]`，优先复用 `sync-state.json` 的 `lastPort`，仅 `EADDRINUSE` 顺延，生产代码禁用 `port: 0`。
   - 新增 UDP `48450` 主动探测应答器（仅回复可信私网/Tailscale 来源 JSON，不含敏感凭据），保留 mDNS 广播；`/api/v1/status` 返回 `port` 与 `protocol: 1`。
   - 新增 `build/installer.nsh` 与 `electron-builder.yml` `nsis.include`，按端口放行 `Meridian Sync TCP (48443-48447)` / `Meridian Sync UDP (48450)`（`profile=private,domain`）；运行时 `firewall.ts` 严格按 `netsh` 退出码判定并提供单次提权「一键允许」。
   - 重构 `Modals.tsx` 弹窗为单一「连接手机」入口（移除双 Tab 与工程黑话，保留「发给其他人」次级入口）；`PlannerSidebar.tsx` 底栏按钮改为「连接手机」并支持空路线直连。
2. **Android 端**：
   - 新增纯 Kotlin 状态机 [LinkMachine.kt](../../android/app/src/main/java/cn/meridian/pocket/LinkMachine.kt)（181 行）与文案映射 [LinkCopy.kt](../../android/app/src/main/java/cn/meridian/pocket/LinkCopy.kt)（40 行），彻底消除 `syncConnected` / `syncError` 矛盾态；退避序列 `0, 2, 4, 8, 16, 30` s，401 进入 `NeedsRepair` 并清除凭据。
   - 新增 [SyncLink.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncLink.kt)（474 行）：并行发现（`lastGoodHost:lastPort`、UDP `48450` 探测 + `MulticastLock`、`NsdManager`、手动地址、历史 hosts）及 5 s 后 Wi-Fi `/24` 子网扫描 fallback（32 并发、400 ms、5 min 冷却，不依赖 `ACCESS_WIFI_STATE`）；所有候选经固定指纹 HTTPS `GET /api/v1/status` 校验 `deviceId` 后方可进入 `Connecting`。
   - 更新 `SyncClient.kt`（移除 `hostIdx` 轮询，仅连接状态机指定的 `host:port`，启用 20 s WebSocket ping）、`SyncProtocol.kt`（向后兼容 `lastGoodHost`/`lastPort`）、`MainActivity.kt`（`onStart`/`onStop` 60 s 延迟后台断开，零新增 Gradle 依赖）、`Planner.kt`、`SyncPairingSheet.kt` 与 `RoutingSettings.kt`（UI 禁用词 0 命中）。

### 验证结果
- 桌面端：`npm run typecheck` ✅；全量 Vitest **61 / 61 文件、805 / 805 项通过**（含新增 `src/tests/sync-link.test.ts` 6 项）。
- Android 端（离线构建）：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**137 / 137 通过，15 个测试类**，含新增 `LinkMachineTest` 6 项）、`:app:assembleDebug`、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,100,388` 字节，SHA-256 `6296bb0625b1129ed08956c9b42541188a1e7f7a23b7240042ced0e98fc24c08`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）。
- 红线核查：`brouter-core/` 与 `*.brf` 零改动；`usesCleartextTraffic="false"` 保持不变；新增 `CHANGE_WIFI_MULTICAST_STATE` 权限；所有新增单文件均 ≤ 600 行；新增/重构 UI 禁用词 0 命中。
- 注：当前无已连接模拟器或真机，真机 5 项 DoD 联调与桌面端重启测试待安装新 APK 后验收。

---

## 条目 `2026-12-25 #1`：M1 实机热修 + M2（手机端极简减法 + 一键「发给码表」）

### M1 实机热修（3 处）
1. **公用网络防火墙放行与离线态按钮弱化**：
   - [installer.nsh](../../build/installer.nsh) 与 [firewall.ts](../../src/main/io/sync/firewall.ts) 升级为新规则名 `Meridian Sync TCP Any` / `Meridian Sync UDP Any`（`profile=any`）并自动清理旧规则；来源安全仍由服务端 `isTrustedSyncRemote` 严格限制同子网/Tailscale/回环。
   - [Modals.tsx](../../src/renderer/src/components/Modals.tsx)：设备离线时按钮弱化为次要灰态 `待连上后发送`（避免误导已直达）。
2. **断网回退后在线底图自动恢复**：
   - [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt) 在 `updateConnection()` 恢复联网、`onHostResume()` 及 `selectBasemap()` 时强制递增 `mapStyleRevision`；
   - [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt) 增加 `fellBackOffline` 状态与 `ensureOnlineStyleIfNeeded()`，联动 [MapOverlay.kt](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt) 主动恢复在线样式。
3. **概览视野隐藏绿色改道控制点**：
   - [MapStyles.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyles.kt) `buildPinsGeoJson(..., showBends)` 支持隐藏 `pin.shape`；[NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt) 仅在 `vm.editing || cameraZoom >= 11.0` 时渲染并响应改道点。

### M2 手机端极简减法 + 一键「发给码表」
1. **L1 地图主页减法**：
   - 顶栏仅保留 `[品牌 + 单一同步状态点] [搜索框]`，夜间模式移入 `设置 › 地图`；
   - 右侧工具栈在普通触屏模式下最多保留 **3 个图标**（`图层` / `全览` / `随行定位`，罗盘仅非正北时浮现）；缩放 `+/-` 与沉浸全图按钮仅在 `桌面键鼠模式` 下显示（触屏轻触空白切换沉浸）；
   - 移除顶部常驻报错横幅（改为 3 s 自动消失轻提示）、移除 5 键编辑排与 `全程 | 下一段` 行、移除「示例」与独立的缺片下载条。
2. **拆分 `screens/` 模块（单文件全部 ≤ 600 行）**：
   - [RouteDrawer.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawer.kt)（460 行）、[RouteDrawerParts.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawerParts.kt)（281 行）、[WaypointsTimeline.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/WaypointsTimeline.kt)（251 行）、[ExportSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/ExportSheet.kt)（307 行）、[SettingsSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/SettingsSheet.kt)（212 行）。
   - Half 态底部收敛为 **`发给码表` + `撤销` + `⋯ 更多`**（收纳重做/返程/手动连线/拖动改道/备选线/全屏看图/我的路线/清空）。
   - 合并风险提示为单枚 `注意 N 处` 胶囊，单一离线状态为 `✓ 离线可用` / `正在准备离线…` / `连上 Wi-Fi 后自动准备离线`。
3. **「发给码表」导出规范与全局去黑话**：
   - [AndroidManifest.xml](../../android/app/src/main/AndroidManifest.xml) 新增 `<queries>` 声明常见码表 App（iGPSPORT、Garmin Connect、迈金、顽鹿、行者、Wahoo、Bryton、Strava）；
   - [RouteFiles.kt](../../android/app/src/main/java/cn/meridian/pocket/RouteFiles.kt) 新增 `safeExportFileName()`（`Meridian_yyyyMMdd_HHmm.{fit|gpx}`）、GPX 1.1 `<wpt>` + `<trk>`（无 `<rte>`）、FIT `course_point` 上限 `≤ 100`（首尾起终点保留、超限均匀抽稀）；
   - [MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt) 支持 `application/vnd.ant.fit` → `application/octet-stream` 回退、`MediaStore.Downloads` 保存及 Strava GPX 网页导入引导；
   - 全局清理 UI 禁用词（`路书→路线`、`重算→更新路线`、`RD5→离线数据`，去除 `WGS-84`、`GCJ-02`、`HTTPS`、`BRouter` 等工程术语）。

### 验证结果
- 桌面端：`npm run typecheck` ✅；全量 Vitest **61 / 61 文件、806 / 806 项通过**；已重打便携版 `dist/.portable-m1r2/Meridian-1.2.0-Portable.exe`（`142,068,548` 字节，SHA-256 `eb304acdfea04a7e83f1172deb33e4ed1904efa3ca186d9326c8be819afb3e8b`）并更新桌面快捷方式至 `1.2.0-m1r2`。
- Android 端（离线构建）：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**16 测试类，142 / 142 通过**，含新增 [M2ExportAndCopyTest.kt](../../android/app/src/test/java/cn/meridian/pocket/M2ExportAndCopyTest.kt) 5 项）、`:app:assembleDebug`、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- FIT 实校验：`node android/tools/check-fit.mjs` ✅（`fitHeaderCRC=true`、`fileCRC=true`、`decodeErrors=0`、`coursePoints=100`、`records=151`、`gpxPoints=151`、`maxDeltaDeg=4.19e-8`）。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,133,548` 字节，SHA-256 `f0e897f738ff3e76a0c0e747f621f2bf85ee85385d891339dba1b59f5571cfba`）。
- 模拟器 `Medium_Phone_API_36.1` 实测截图：`m2-home.png`、`m2-export.png`、`m2-more.png`、`m2-settings.png`（零崩溃、零禁用词）。
- 红线核查：`brouter-core/` 与 `*.brf` 零改动；`usesCleartextTraffic="false"` 保持不变；全部新增/拆分单文件 ≤ 600 行。

---

## 条目 `2026-12-25 #2`：M2 补强（`ACTION_VIEW` 优先直达码表导入页 + Strava 准直达）

### 核心改动
1. [AndroidManifest.xml](../../android/app/src/main/AndroidManifest.xml)：`<queries>` 补齐 iGPSPORT、迈金/顽鹿、行者、黑鸟、Garmin Connect、Wahoo/ELEMNT、Bryton、Strava 国内外常见包名，并同时声明 `ACTION_VIEW`（`content` scheme + FIT/GPX/octet-stream/`*/*`）、`ACTION_SEND` 及 `https` 网页导入查询；`usesCleartextTraffic="false"` 保持不变。
2. [ExportSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/ExportSheet.kt)（402 行）：新增纯 Kotlin `ExportDispatch`（`ACTION_VIEW` 优先 → MIME 回退 → `ACTION_SEND` 回退 → `null` 降级下载；`mergeDiscoveredPackages` 合并去重并排除自身包名）；`ExportCatalog` 扩充国内外常见包名与 `STRAVA_IMPORT_URL = "https://www.strava.com/maps/create"`。
3. [MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)（273 行）：`saveToDownloads` 改为写入 `Downloads` 根目录（排在最近文件首位）；点击具体码表 App 优先 `ACTION_VIEW` 直达导入页，其次 `ACTION_SEND`，均无响应则保存下载首位并尝试拉起该 App；点击 Strava 静默保存 GPX 到下载首位并直接拉起浏览器打开网页导入页，弹出「路线已保存到下载首位，选择刚生成的 GPX 即可导入」。
4. [M2ExportAndCopyTest.kt](../../android/app/src/test/java/cn/meridian/pocket/M2ExportAndCopyTest.kt)（159 行）：新增 `ACTION_VIEW` 优先、MIME 回退、`ACTION_SEND` 回退、无响应返回 `null`、`mergeDiscoveredPackages` 去重排除自身及扩充禁用词扫描单测。

### 验证结果
- Android 离线门禁：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**16 测试类，144 / 144 通过**）、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,133,840` 字节，SHA-256 `ee8b09a9fd21d4d48d31802395aac28e593a7cd6cd1d7a25b43b546a7a0571d8`）。
- `:18080` 短链：`HTTP 200`（`21,133,840` 字节）。
- 红线核查：`brouter-core/` 与 `*.brf` 零改动；`usesCleartextTraffic="false"` 保持不变；单文件均 ≤ 600 行；禁用词 0 命中。
- 注：本机模拟器未安装 iGPSPORT / Wahoo / Strava，真机直达导入页效果待你在装有上述 App 的手机上安装验收。

---

## 条目 `2026-12-25 #3`：M3（桌面中转供片 + 精准选片 + 统一离线管线 + 视觉与交互设计工程打磨）

### 零、顺手补丁（M2 Strava 防回弹）
- [MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)：新增 `openUrlInBrowserExcluding(url, excludedPackage)`，打开 Strava 网页导入入口时排除 `com.strava` 包名以避免 App Links 拦截弹回手机端。

### 一、桌面端中转供片仓
- [tile-relay.ts](../../src/main/io/sync/tile-relay.ts)（新增，134 行）：新增受鉴权端点 `GET /api/v1/tiles/:name`（Bearer Token + `isTrustedSyncRemote` + `isBRouterTileName` 校验）；纯 64 KiB `fs.createReadStream` 流式回传，支持 RFC 9110 `Range` / `If-Range` / `ETag`（`200` / `206` / `416` / `404` / `400`），严禁整文件读入内存。
- [server.ts](../../src/main/io/sync/server.ts)、[index.ts](../../src/main/io/sync/index.ts)、[ipc-handlers.ts](../../src/main/ipc-handlers.ts)、[brouter-service.ts](../../src/main/routing/brouter-service.ts)：挂载 `tileRelay` 并新增 `resolveTileForRelay(name, signal)`（优先本地缓存，缺失时遵守离线/在线策略代拉回传）。
- [tile-relay.test.ts](../../src/tests/tile-relay.test.ts)（新增，164 行）：覆盖 `parseByteRange`、`401` / `400` / `404` / `200` / `206` / `416` 流式与 Range 断点续传校验。

### 二、Android 精准选片、统一离线管线与内存压降
- [Segments.kt](../../android/app/src/main/java/cn/meridian/pocket/Segments.kt)（191 行）：移植桌面 `brouterTileNames` 线段穿越选片算法并默认附带四向 `2 km` 边界缓冲，显著减少斜向跨省路线的分片数量。
- [SegmentsStore.kt](../../android/app/src/main/java/cn/meridian/pocket/SegmentsStore.kt)（468 行）：新增 `TileRelaySource`、每分片独立锁、`LowStorageException`、`>= 1.5x` 可用空间守卫与可注入 `relayClientBuilder`（生产默认严格保持 `SyncTls.buildPinnedClient`）；优先走已配对桌面 pinned HTTPS 中转（`Range` 续传），失败静默回退 `brouter.de`（取消或空间不足立即终止）。
- [RoadLibrary.kt](../../android/app/src/main/java/cn/meridian/pocket/RoadLibrary.kt)（230 行）：桌面中转时支持 2 并发下载（分片锁防重）、远程直连保持 1 并发；进度回调 `>= 200 ms` 节流。
- [Engine.kt](../../android/app/src/main/java/cn/meridian/pocket/Engine.kt)：仅调参 `rc.memoryclass = 64`（零改动 `brouter-core` JAR）。
- [OfflinePreparer.kt](../../android/app/src/main/java/cn/meridian/pocket/OfflinePreparer.kt)（新增，580 行）：纯 Kotlin 统一状态机 `OfflineRouteState` / `OfflineCopy`、1.5 km 闭合多边形缓冲环、300 MB LRU 保护淘汰策略（保护当前路线与最近 3 条路线）；Android 编排层写入本地 `offline-osm-style.json` 并调用 `OfflineManager` + `OfflineGeometryRegionDefinition`（z10–z15，`>= 200 ms` 节流）。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)、[NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：串联 `relayProvider`、`offlinePreparer`、`clearAllOfflineData`、`onHostTrimBackground` 与断网自动切换本地已缓存离线底图（轻提示一次 `已切换至离线地图`）。

### 三、视觉与交互设计工程打磨（Design Engineering Skill）
- [GlassTheme.kt](../../android/app/src/main/java/cn/meridian/pocket/GlassTheme.kt)：抽屉手势拖拽接入 `heightDp.stop()` 可打断无过冲弹簧（`dampingRatio = 0.88f`）与档位吸附触觉反馈；`glassStrongBg` 提至 `0xFC` 消除浅/深模式抽屉底层地图文字透印。
- [RouteDrawerParts.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawerParts.kt)、[RouteDrawer.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawer.kt)：抽离独立 `OfflineStatusBadge`（`AnimatedContent` + `12.dp` / `1.8.dp` 描边进度环 + `tnum` 等宽百分比，不触发地图与整页重组）；关键确认动作（策略切换、`发给码表`）与 [RideStatusCard.kt](../../android/app/src/main/java/cn/meridian/pocket/RideStatusCard.kt)（`接回` / `接回下一站`）补充轻触觉反馈；文字操作保持 `>= 44 dp` 触摸热区。
- [SettingsSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/SettingsSheet.kt)：升级「离线与存储」（单色占比进度条 + `512 MB | 1 GB | 2 GB` 切换 + `Wi-Fi 下自动准备离线` + `离线模式` + 二次确认红色文字 `清理缓存`），增加分段栏下方 `10.dp` 呼吸间距。
- 禁用词清理：[WaypointSheets.kt](../../android/app/src/main/java/cn/meridian/pocket/WaypointSheets.kt) `路网备选 → 骑行备选`、[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt) `HTTPS 瓦片地址 → HTTPS 地图地址`、[MapStyles.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyles.kt) `高德路网图 → 高德地图` / `国内详尽街道与路网 → 国内详尽街道`。
- 测试更新：[OfflinePreparerTest.kt](../../android/app/src/test/java/cn/meridian/pocket/OfflinePreparerTest.kt)（新增 9 项，含 7 个 UI 文件禁用词扫描，覆盖 `走廊` 与 `瓦片`）、[SegmentsTest.kt](../../android/app/src/test/java/cn/meridian/pocket/SegmentsTest.kt)、[ResilienceTest.kt](../../android/app/src/test/java/cn/meridian/pocket/ResilienceTest.kt)。

### 验证结果
- 桌面端：`npm run typecheck` ✅；全量 Vitest **62 / 62 文件、809 / 809 项通过**；Windows 便携版 deployed：`C:\Users\zty\AppData\Local\Meridian\Portable\1.2.0-m3\Meridian-1.2.0-Portable.exe`（`142,072,437` 字节，SHA-256 `b89d9ed276713fb49306d43e3463d939064508c38c0009f61a622a07f046d0bb`），桌面快捷方式已更新至 `1.2.0-m3`。
- Android 离线门禁：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**17 测试类，153 / 153 通过**）、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,166,608` 字节，SHA-256 `998f97e333fccb0ddeeacead552ddb73279efaaef6b278aa49b1febb2e0c5604`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）；`:18080/m.apk` `HTTP 200`（`21,166,608` 字节）。
- 模拟器 `Medium_Phone_API_36.1` 实测：
  - `dumpsys meminfo`：`TOTAL PSS` 冷启后 `166.7 MB`、暗/亮切换与飞行模式重算峰值 `196.5 MB`、打磨重装复验 `185.6 MB`（均远低于 `350 MB` 目标）。
  - 稳态 `dumpsys gfxinfo`（`157` 帧）：`Janky = 4 (2.55%)`、`50th = 23 ms`、`90th = 29 ms`、`95th = 36 ms`、`99th = 65 ms`；GPU `50th = 18 ms`、`90th = 21 ms`、`95th = 22 ms`。
  - 飞行模式实测：断网切换策略完成本地离线重算（`5.89 km → 5.53 km`，`注意 5 处`，`陡坡 2`），零崩溃、零裸异常；已恢复联网。
  - 6 项视觉自审全通过（首轮抓出 3 处细节并完成修复复验）：`m3-light-drawer.png`、`m3-light-settings.png`、`m3-dark-settings.png`、`m3-dark-drawer.png`、`m3-offline-flight.png`。
- 红线核查：`brouter-core/` 与 `*.brf` 零改动；`usesCleartextTraffic="false"` 保持不变；全部新增/修改单文件 ≤ 600 行；前景文字容器零 `Modifier.blur` / `RenderEffect`；UI 禁用词 0 命中。

---

## 条目 `2026-12-25 #4`：M3 截图收口 + M4（码表历史骑行数据回流与桌面足迹闭环）

### 零、M3 截图漏网细节收口（3 处）
1. **断网底图优先走已缓存矢量图**：[OfflinePreparer.kt](../../android/app/src/main/java/cn/meridian/pocket/OfflinePreparer.kt) 新增 `hasCachedOfflineStyle()`，[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt) 启动阶段即写入 `offline-osm-style.json` 并暴露 `hasOfflineVectorStyle()`；[NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt) 离线时优先加载 `offline-osm-style.json` 渲染已有街道底图（实测飞行模式下完整呈现上海街道与水系，告别整片空白米黄）。
2. **统一空态/加载态底栏与暗色对比度**：[RouteDrawer.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawer.kt) 收拢 `我的路线 | 导入路线 | 导入 GPX` 为 `我的路线 | 导入`，提亮暗色模式下 `正在更新路线…` 与禁用态 `重试`；[SyncPairingSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncPairingSheet.kt) `MyBooksSheet` 同步统一为 `我的路线 | 骑行记录 | 导入`。
3. **统一存储单位为 `MB`**：[RoadLibrary.kt](../../android/app/src/main/java/cn/meridian/pocket/RoadLibrary.kt) `bytesLabel()` 改为 `%.1f MB`（如 `50.2 MB / 1 GB`），并将 `MiB` 加入 [M2ExportAndCopyTest.kt](../../android/app/src/test/java/cn/meridian/pocket/M2ExportAndCopyTest.kt) 与 [OfflinePreparerTest.kt](../../android/app/src/test/java/cn/meridian/pocket/OfflinePreparerTest.kt) 禁用词扫描。

### 一、Windows 桌面端 M4（单向回传接收 + 隐私区裁剪 + 拖拽批量导入）
- [sync-protocol.ts](../../src/shared/sync-protocol.ts)、[ipc.ts](../../src/shared/ipc.ts)：新增 `SyncRideIndexEntry`、`ride-received` 同步事件、`IPC.TRACK_IMPORT_FILES` 与 `getPathsForFiles`。
- [rides.ts](../../src/main/io/sync/rides.ts)（新增，270 行）：受鉴权端点 `GET /api/v1/rides/index` 与 `PUT /api/v1/rides/:id`（流式 50 MB 限额、超限立即返回 `413` 并断开、`X-Meridian-Format` 与 `X-Meridian-Sha256` 校验、按 `rawSha256` 幂等去重返回 `{ duplicate: true }`、复用 `track-importer.ts` 解析、桌面端应用 `clipLineByPrivacyZones` 裁剪后写入 `.gpkg` 草线台账；单向语义，桌面删除不回删手机）。
- [server.ts](../../src/main/io/sync/server.ts)（547 行）、[index.ts](../../src/main/io/sync/index.ts)、[ipc-handlers.ts](../../src/main/ipc-handlers.ts)、[preload/index.ts](../../src/preload/index.ts)：挂载 `rideSync`，接入 `webUtils.getPathForFile`（适配 Electron 35 拖拽）与 `IPC.TRACK_IMPORT_FILES`。
- [App.tsx](../../src/renderer/src/App.tsx)：处理 `ride-received` 自动刷新足迹台账与提示「已收到手机骑行记录 · XX.X km」；新增窗口级 `.fit`/`.gpx`/`.tcx`/`.zip` 拖放批量导入玻璃覆盖层。
- [sync-rides.test.ts](../../src/tests/sync-rides.test.ts)（新增，257 行）：覆盖 `GET index`、`PUT` FIT/GPX/TCX、幂等去重、哈希校验 `400`、超 `50 MB` `413`、未鉴权 `401`、CORS 拒绝与隐私区裁剪生效。

### 二、Android 端 M4（解析、双层去重、Room v3、收件箱、Intent 与 `RidesSheet`）
- [FitCodec.kt](../../android/app/src/main/java/cn/meridian/pocket/FitCodec.kt)（新增，249 行，零 `android.*`）：仅解码 `record`（20）与 `session`（18），严格使用 `1989-12-31T00:00:00Z` 基准（`+631065600L` s）与半圆坐标转换，跳过 `0x7FFFFFFF` 无效坐标、未知字段、`developer_data` 字段与压缩时间戳头。
- [TrackParser.kt](../../android/app/src/main/java/cn/meridian/pocket/TrackParser.kt)（新增，390 行，零 `android.*`）：流式 `XmlPullParser` 解析 GPX/TCX（禁止 DOM，上限 `50 MB`；缺失高程严格保留 `null`；提供 JVM 单测 stub 兜底扫描器），输出 `polyline6` 抽稀预览（`≤ 2000` 点）、单调时间戳自动区分「骑行记录 / 规划路线」及双层去重（`rawSha256` 或 `startTime±5s / duration±5s / distance±1%`）。
- [MeridianDb.java](../../android/app/src/main/java/cn/meridian/pocket/MeridianDb.java)、[Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)：升级 `version = 3` 新增 `rides` 表（`rawSha256` 唯一索引）与 `RideDao`，编写显式非破坏性 `MIGRATION_2_3`。
- [RideInbox.kt](../../android/app/src/main/java/cn/meridian/pocket/RideInbox.kt)（新增，246 行）：落盘解析去重入库、仅在 `syncState == "synced"` 且满 30 天后清理原始文件（保留摘要与 `previewPolyline`）、`LinkState.Online` 或新导入时单向 pinned HTTPS 静默回传。
- [AndroidManifest.xml](../../android/app/src/main/AndroidManifest.xml)、[MainActivity.kt](../../android/app/src/main/java/cn/meridian/pocket/MainActivity.kt)、[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)、[SyncLink.kt](../../android/app/src/main/java/cn/meridian/pocket/SyncLink.kt)、[NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)、[UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)、[SettingsSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/SettingsSheet.kt)：注册 `ACTION_VIEW` / `ACTION_SEND` / `ACTION_SEND_MULTIPLE` 接收 FIT/GPX/TCX；统一 `OpenMultipleDocuments`「导入」入口；新增 `ride-preview-src` 原生预览层（经 `CoordTransform` 纠偏 + 自动缩放）与 `RidePreviewBanner`。
- [RidesSheet.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/RidesSheet.kt)（新增，279 行）：极简去卡片列表（日期、格式、`tnum` 里程/时长/爬升、`已同步到电脑足迹` / `回家后自动同步到电脑`），点击预览地图轨迹，删除带二次确认与轻触觉反馈。
- [FitCodecAndRideInboxTest.kt](../../android/app/src/test/java/cn/meridian/pocket/FitCodecAndRideInboxTest.kt)（新增，219 行）：覆盖 FIT 解码、GPX/TCX 分流与 `null` 高程、双层去重、单向同步及 30 天清理。

### 验证结果
- 桌面端：`npm run typecheck` ✅；全量 Vitest **63 / 63 文件、810 / 810 项通过**；Windows 便携版 deployed：`C:\Users\zty\AppData\Local\Meridian\Portable\1.2.0-m4\Meridian-1.2.0-Portable.exe`（`142,074,105` 字节，SHA-256 `0a48c2e8cf48b07d7355d2c7d95be8907e5d26fee67c5e13e340d2a2eca93265`），桌面快捷方式已更新至 `1.2.0-m4`。
- Android 离线门禁：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**18 测试类，156 / 156 通过**）、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,199,656` 字节，SHA-256 `5075b5d7b1dcdd454f0c7bba3a0f1e573b472e904f77c6d13c1692778a844b21`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）；`:18080/m.apk` `HTTP 200`（`21,199,656` 字节）。
- 模拟器 `Medium_Phone_API_36.1` 实测（保留现有 `v2` 数据库覆盖安装）：
  - `MIGRATION_2_3` 零 `Room` / `SQLiteLog` / `AndroidRuntime` / `Meridian:E` 错误。
  - 真实 `ACTION_VIEW` 导入 `.gpx` / `.tcx` / `.fit` 全部成功（`已收到 1 条骑行记录 · 2.8 km`），复投重复 `.gpx` 被准确拦截保持 3 条记录，点击 FIT 记录在地图上精准绘制天蓝预览线与 `RidePreviewBanner`。
  - 飞行模式实测：渲染完整上海矢量街道与水系（零空白米黄）。
  - `dumpsys meminfo`：`TOTAL PSS = 223.0 MB`（目标 `< 350 MB`）；`dumpsys gfxinfo`（`142` 帧）：`p50 = 17 ms`，`p90 = 30 ms`，GPU `p50 = 8 ms`，`p90 = 14 ms`，`p95 = 15 ms`。
  - 6 项视觉自审全通过：`m4-empty-light.png`、`m4-settings-mb.png`、`m4-rides-light.png`、`m4-rides-dark.png`、`m4-ride-preview.png`、`m4-offline-map.png`。
- 红线核查：`brouter-core/` 与 `*.brf` 零改动；`usesCleartextTraffic="false"` 保持不变；全部新增/修改单文件 ≤ 547 行；UI 禁用词（含 `MiB`）0 命中。

---

## 条目 `2026-12-26 #1`：真机联调热修（点位点击操作/防误触 + 未出线抽屉直显 + 离线准备防卡死）

### 修复问题
1. **触控模式点位交互与防误触**：
   - [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt)：此前触控单击仅命中绿色改道点（`pin.shape`），点击正式路点或空白处均会误追加新路点。现按优先级处理：**① 任意路点（起/途经/终/可见改道点，30 dp 热区）→ 弹出路点操作面板**；**② 提示标（26 dp）→ 打开提示编辑**；**③ 备选虚线 → 切换路线**；**④ 手动连线 → 逐点追加**；**⑤ 主路线 → 弹出路线操作菜单**；**⑥ 空白处单击不再误加点**（长按地图或搜索添加；模拟器桌面键鼠模式保持不变）。
   - [UI.kt](../../android/app/src/main/java/cn/meridian/pocket/UI.kt)、[Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：升级路点操作面板，补齐行内**名称/备注编辑**（`labelPin`）、**在此添加提示点（标注）**、**设为起点/终点**（`movePinToEndpoint`）、**上移/下移**、**定位**与红色**删除此路点**（可撤销）。
2. **未找到路线大块空白与按键缺失**：
   - [RouteDrawer.kt](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawer.kt)：当 `active == null` 且已有路点时，`HALF` 态立即渲染 `WorkbenchWaypoints` 路点时间轴（直接定位/上下移/删除），底栏切换为 `撤销 | 加点 | 清空`；`PEEK` 态同步露出 `撤销` 与 `清空`；更新触控操作提示文案。
3. **准备离线长时间卡住**：
   - [SegmentsStore.kt](../../android/app/src/main/java/cn/meridian/pocket/SegmentsStore.kt)：收紧默认超时为 `connect 8s / read 12s / call 90s`（原 `callTimeout` 为 15 分钟）。
   - [RoadLibrary.kt](../../android/app/src/main/java/cn/meridian/pocket/RoadLibrary.kt)：引入 `queueSeq` 代际计数；新请求遇到旧 `prewarm` 时主动取消旧任务，不再静默 return 导致状态永久卡死。
   - [OfflinePreparer.kt](../../android/app/src/main/java/cn/meridian/pocket/OfflinePreparer.kt)：从 `startMapRegion` 入口即启动看门狗（**25 s 无进度 / 90 s 总时长** 自动停止并降级为非阻塞提示）；跨度 `> 2°` 的超大范围自动跳过海量矢量底图下载；`finishMapRegion` 与 `pause()` 正确复位 `preparing`。
   - [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：`invalidate()` 同步停止 `prewarm` 与 `offlinePreparer.pause()`；移除 `MissingSegmentException` 自动补片前卡死状态的 `library.active.isEmpty()` 门限；路点 `< 2` 时复位 `offlineState = IDLE`。

### 验证结果
- Android 离线门禁：`:brouter-core:verifyCore`、`:app:testDebugUnitTest`（**18 测试类，156 / 156 通过**，已将 `UI.kt` 纳入禁用词扫描）、`:app:assembleRelease`、`lintVitalRelease` 全部通过。
- APK 校验：`node android/tools/check-apks.cjs` ✅（`Meridian-Android-0.4.0-arm64-release.apk`，`21,216,040` 字节，SHA-256 `c56c7e564136be2145a98a2ba49ecc8657db21863526f140c0cccc8623cc141d`；119 core classes、14 patch hashes、3 BRF + 3 shared styles、0 bundled RD5）。
- 红线核查：`brouter-core/` 与 `*.brf` 零改动；`usesCleartextTraffic="false"` 保持不变。
- 注：本次未在模拟器复拍截图（待你在刚拍照的同一台真机上覆盖安装实测确认 3 项体验）。

---

## 2026-12-26 #2 · Android 五页导航、双向互传与手机端选线

基线为 `beta/v1.2.0-beta.1` 的 `11c7d05`，与同名测试标签指向的提交一致。本次为本地增量，Android 保持 0.4.0（4），桌面保持 1.2.0。现有 GitHub 附件仍是上一批构建。

### 界面与数据

- 主页展示最近电脑推送或本地待同步路线，提供搜索、筛选、本地轨迹缩略图、直接发给码表和存储管理。Room 由 3 无损迁移到 4，旧库缺失的摘要在后台补齐。列表使用摘要和最多 150 个预览点。
- 地图和随行共用一个 MapLibre 实例。手机浏览态与修改态分离，右侧提供图层、朝向、定位和修改。随行显示剩余距离、下一站、爬升、风险与亮屏开关。记录页负责导入和足迹同步，设置页按连接、离线、地图和高级功能分组。
- 路线几何与风险在后台生成，地图只更新变化的数据源。缩放低于 12 时概览约 2,000 点，保留分段和轮渡边界，详细视图与导出使用完整点列。MapLibre 启用本地汉字字体，已知地名和提示点按地图坐标投影，避开浮栏、底卡、比例尺及右侧工具。
- 桌面仅修改新规划默认名为「新建骑行路线」。Windows 解包版资源中的版本号与默认名已复核。

### 模拟器发现的问题与复测

| 现象 | 修改与结果 |
| --- | --- |
| 中文地名不显示、提示气泡压在按钮下面 | 增加矢量名称读取和已知名称回退，按控件实际矩形避让。南昌日夜两套截图均能看到中文道路、起终点、编号和两条提示。缺少名称数据时不编造地名。 |
| 更近的备选线抢走提示点 | 原轨迹在 180 m 内时优先保留原关联，超出才尝试重挂。已测 178 m、181 m 与全部超限。连续保存不再复活已删除的最后一条提示。 |
| 异步下载可能覆盖手机新修改，同 ID 外部副本可能写回原路线 | 写入事务复核版本，校验文件与同步索引，隔离导入副本及冲突分支，过期打开请求不能替换新选择。重连时同步待发修改，同摘要可补回丢失的确认。 |
| 旧历史导入统计把恰好 1.5 m 也计入爬升 | 采用严格大于 1.5 m 的峰谷结算及分块高程清洗，未知区间和独立轨迹段断开。旧样本 78.75 m，修后同坐标 GPX、TCX 均为 77.25 m，FIT 量化后 77.20 m。旧记录不做批量改写。 |
| 有本地路网仍等待在线请求 | 本地覆盖时优先使用本地候选。按途经点、避让点、隐私策略和路网版本区分缓存，顺序求解并可取消。保持 64 MB 核心配置，单段 250 km 上限不变。已连接电脑时允许离线路网中转，外部隔离文件、隐私和严格离线仍受原门禁限制。 |

### 互传与手机算法证据

1. 两台 API 36 x86_64 模拟器经 ADB 反向转发连接 Windows 项目中的真实同步服务，隔离临时目录，启用配对、TLS 固定及 WebSocket。测试使用手动连接链接。三份路线分别核验 11、7、2 个版本，20 份均通过桌面读取、文件摘要、清单摘要及父版本核验。赣江样本最终为 3 个正式点、1 个隐藏点、2 个提示、2 条备选、15,380.55 m，爬升 83 m，下降 73 m。
2. 在第二台模拟器开飞行模式后，离线改线 1,268 ms，强制重启仍显示待同步。恢复网络后桌面收到新版本，待同步卡自动收起。另通过系统文件选择器导入两份不同时间的 TCX 测试记录，每份 16.82 km，电脑临时 GeoPackage 中保留 2 条记录、2 段轨迹。重复导入第一份时手机拦截重复。记录页其余 3 条为迁移测试数据。两套测试接收服务均已停止并清理。
3. 混合只读路线实测可保存到手机。GPX、FIT 均 313 点，其中 202 点有高程，最大坐标差 0.000000042°，FIT 文件 CRC 通过，含 5 条课程提示。另用 218.89 km 合成长线压力样本实测导入、显示和 GPX 再导出，12,001 点全部保留，经纬度逐点差 0。
4. 南昌三点样本大路优先 14.68 km / +90 m，最小爬坡和最近距离均 14.54 km / +87 m。带隐藏点的赣江样本三策略均 15.38 km / +83 m。庐山 574 点桌面夹具全量 14,232.62 m、+1,302 / −581 m、14 处陡坡，额外移除 149 点高程后 +926 / −395 m、12 处陡坡。全缺测时指标显示「—」。

### 性能与局限

在 1080 × 2400、420 dpi 的 Android 16 模拟器上使用调试构建。宿主 GPU 为 RTX 3060 Laptop。不同 AVD、数据量和负载不作为等条件跑分。

| 操作 | 结果与口径 |
| --- | --- |
| 进程冷启动到主页 | 宿主 GPU 上 `am start -S -W` 的 TotalTime 为 1,352、2,089、1,299 ms，中位 1,352 ms，含一次飞行模式。软件渲染器最终覆盖安装后一次 3,822 ms。 |
| 点击路线到目标图层实际出现 | 最终一轮 586 ms，计时从打开操作到 MapLibre 在渲染帧中查询到该版本路线，含后台读取 131 ms。中文地名稍后完成。 |
| 主页切回地图 | 最终三次首个 Compose 帧 194、198、141 ms，中位 194 ms。同进程只加载一次地图样式。 |
| 本地求解 | 早期同一南昌三点大路样本，基线 7,509 ms，含在线等待 4,504 ms。改造后首轮 5,611 ms。宿主 GPU 最终三点最小爬坡 3,437 ms。已缓存候选切换多次记录为 3–13 ms，仅为计算时间。 |
| 内存 | 宿主 GPU 连续平移后 TOTAL PSS 170,689 KiB，软件渲染长线打开导出面板时 181,744 KiB，均小于 350 MB。 |
| 连续平移 | 宿主 GPU 下 6 次 760 ms 滑动，`gfxinfo framestats` 的 76 帧首末间隔 4.517 秒，平均 16.6 fps，帧耗时 P50 / P95 为 17 / 40 ms。Android 统计 74 帧超过截止期。软件渲染的独立样本约 8.7 fps。界面层仍有掉帧，独立地图 SurfaceView 的原生帧率不能由该指标推出。 |

- 验收范围包含真实本地算路、模拟定位、电脑同步协议及 GeoPackage 写入。未验证实体手机扫码、真实热点、实体码表接收及所有离线矢量底图范围。测试区路网预先放入应用目录，完整底图下载未达到 100%，界面保留未完成状态。模拟器网络转发不代表已验证跨设备无线网络。
- 桌面 typecheck 通过，Vitest 63 文件 810 项通过。Android 27 类 207 项通过，0 失败、0 跳过，含 20 项 Windows 黄金样本。核心核验、Release 构建、lintVitalRelease、check-apks 均通过，119 个核心类、14 个补丁哈希、3 份 BRF、3 份共用样式、0 个随包路网块。未改变核心、权重及禁用明文传输的配置。
- 本地 APK `Meridian-Android-0.4.0-arm64-release.apk` 为 21,363,496 字节，SHA-256 `950fcfbee0746ff8e5f51e2c593024b270907c7d1747de6c8decc6e114c146c5`。签名匹配旧测试版，沿用 Android Debug 证书。桌面两个包未签名。仅供本地验收，未上传 GitHub。双主题截图、帧日志、互传核验及交付文件保存在本机 `dist/mobile-ux/`。

---

## 2026-12-26 #3 · 0.4.0 Phase A 渲染与交互收口

### 本次变更

- **恢复 MapLibre 原生符号渲染**：`MapRenderer` 将 `pins-layer`、`cues-layer`、`cursor-layer` 保持可见，并在样式加载后注册 `MapMarkerAtlas` 与提示气泡位图；`MapLabels` Compose Canvas 只保留碰撞避让和文字/气泡，不再在相机移动期间重复绘制路点与光标，移除 `projectionFrame` 强制重组。
- **未出线路线可操作**：`RouteDrawer` 在存在路点但没有路线几何时直接提供 `撤销 / 修改路点 / 清空 / 重试`，展开状态直接显示 `WorkbenchWaypoints`，不强迫用户先切换地图编辑模式。
- **地图面板减负**：`MapTabStats` 只保留策略、离线状态与“注意 N 处”；“发给码表”统一使用短文案；设置卡片降低视觉重量并保留底部安全留白。
- **在线底图隐私门禁修正**：新增 `Planner.allowOnlineMap()`，有效隐私区列表不会错误关闭普通在线底图；严格离线、隐私配置不可读、网络暂停或未初始化仍保持 Fail-Closed。启动 IP 回退逻辑不变。

### 验证

- `:brouter-core:verifyCore`、`:app:testDebugUnitTest`（26 类 / 201 项通过，0 失败，0 跳过）、`:app:assembleRelease`、`:app:lintVitalRelease`：全部通过。
- `npm run typecheck`：通过；Vitest 63 文件 / 810 项通过。
- `node android/tools/check-apks.cjs`：通过（119 核心类、14 补丁哈希、3 BRF、3 共享样式、0 随包 RD5）。
- `emulator-5554` API 36：完成四 Tab 首页、地图路线、原生地图图层、六次连续平移和日志检查；无 `FATAL EXCEPTION`、`AndroidRuntime` 崩溃或 `Meridian:E` 应用错误。外部矢量底图源在本次环境返回 HTTP 504，已记录为测试网络限制。
- 最新 APK：`21,314,308` 字节，SHA-256 `25ad0e5d071ad8ffae3750f0c1c749cc363160e5ee14cae3f6cb2c822c2a45d3`，仅供本地验收。

### 证据与状态

- 新截图：`dist/mobile-ux/phaseA-home-final.png`、`phaseA-map-final.png`、`phaseA-map-after-pan-final.png`（保留早一轮 `phaseA-home.png`、`phaseA-map.png`、`phaseA-map-after-pan.png` 作为对照）。
- 帧和启动日志：`dist/mobile-ux/phaseA-gfx-final.txt`、`phaseA-logcat-final.txt`（保留早一轮 `phaseA-gfx.txt`、`phaseA-map-logcat.txt` 作为对照）。
- 本轮不修改 `brouter-core/`、任意 `.brf`、`usesCleartextTraffic=false`、TLS 固定或定位权限；不执行 Git 提交、推送或 GitHub Release。

## 2026-12-26 #4 · 0.4.0 离线圆标、提示气泡与平移复验

**修正 #3 验收结论。** 原图有路线和「终点」文字，缺少实际起终点圆标。原有 22 个窗口帧和两张首尾截图不足以评价六次平移的地图流畅度。Beta.2 保持暂停。

### 地图与界面

- 离线样式恢复去掉远程 sprite，清空复用样式里的旧路线数据。最后一级兜底样式保留应用图层。每次样式就绪先注册固定圆标，更新数据前补齐动态编号和提示图标，缺图时仅补回本地标记。
- 旧包另一次出现 sprite 504 时仍能画出路点。原 SwiftShader 模拟器单独移除 sprite 后，图层可命中两个点但未呈现。该驱动改用 MapLibre 原生地理纹理，清空同组符号源，其他驱动继续用 SymbolLayer。没有恢复 Compose 圆标重绘。
- 隐藏原生 cue-bubbles 与 offline-pin-text，移除原生气泡图片注册。静止后由 Compose 独立完成气泡及补充地名避让。两个提示恢复为两个气泡。
- 首页离线通知移至底部，避开标题和搜索。地图全览为比例尺和版权说明预留实测高度，至少 34 dp。删除未出线路点分支中不可达的判定。

### 复验结果

- [原模拟器长线](../../dist/mobile-ux/phaseAB-fixed-original.png)可见起终点。独立模拟器的 [ARM64 飞行模式](../../dist/mobile-ux/phaseAB-final-air.png)、[在线 OSM](../../dist/mobile-ux/phaseAB-final-online.png)、[高德底图](../../dist/mobile-ux/phaseAB-final-gcj.png)均可见起、1、2、终和两条提示。另复核了海拔游标及浅深两套界面。
- 六次平移单独截图，7 张图共识别 28 个圆标，四点每次平移在每个轴上的差异最多 1 px。三轮连续手势计时均不在手势窗口内截图。宿主 GPU 模拟器的地图图层分别记录到 121、104、112 帧，呈现间隔 P50 分别为 34.53、48.56、36.25 ms，P95 分别为 50.08、62.97、53.00 ms。未达 16 / 25 ms 目标，不能据此推导实体机表现。[报告第 6 节](android-0.4.0-simulator-deep-test-report.md#6-性能数据)区分了地图与系统窗口两种统计。
- Android 26 类 205 项通过，0 失败、0 跳过。桌面类型检查、63 文件 810 项测试、verifyCore、Release 构建、lintVitalRelease 与 APK 载荷检查通过。未修改 BRouter 核心、BRF、定位权限、明文网络限制或 TLS 固定。
- 仅更新本地 Android 交付文件及校验清单。ARM64 Release 沿用 Android Debug 测试证书，21,314,308 B，SHA-256 为 `c41630ca389a1dacb82adc37e74fd5f09e47442d506d641edecfc573e157860c`。未提交、推送、发布或安装至实体设备。

## 2026-12-27 · Android 0.4.0 本地验收包 · 离线准备、长途规划与策略切换

### 这次改了什么

- 把沿途路网和离线底图分开准备、核验。原流程在底图回调没有推进时会继续等待，过程百分比也不能证明数据已经落盘。现在给异步操作和无进展等待设上限，可以暂停、续传或明确提示失败。进度分别显示路网实收字节、底图资源数和下载速率。总量尚未确认时不显示推算百分比，校验完成才显示就绪。
- 前台服务允许切到其他应用后继续下载。强行停止或划掉任务会中断当次下载。重新打开原路线并继续时先核对本机缓存。已验证路网跳过，相同版本的部分文件可用 Range 和 If-Range 续传，版本变化或服务器不支持续传时重下该文件。底图按已落盘资源继续，在途数据可能需要重取。长距离底图按批准备，每批有下载上限，提示继续时需要再点一次。
- 250 km 上限按正式路点之间的骑行段检查。接缝偏离超过 2 m 会用上一段终点尝试重新接道，接不上时不画直线。新计算失败保留旧线和待修改路点，重试针对上一次未完成的方案。未获取用户手机原始轨迹，无法仅凭照片确认当时失败的唯一原因。
- 保留 Android 原来的 BRouter 1.7.10 核心、桥隧补丁及三份 BRF。它们来自早期桌面基线，Android BRF 与当前 Windows 文件不同。手机端独立比较候选，核对方向通行权限、匝道、国道连续性与骑行设施。明确禁止的候选单独剔除，有可行替代时优先避开携车条件未知的轮渡。未标明自行车许可的步道增加代价，仍需留意现场标志。
- 本地按路点、避让、路网和隐私状态复用同段三策略候选。联网按节点、脚本、参数及输入匹配，合并重复请求，脚本标识最多保留 24 小时。首次仅取所需在线候选，已算的其他策略会参与重选。新候选可以修正同一会话中旧策略的选择。并发网络请求最多两个，每段保留 6 次路线 GET 上限。隐私或严格离线下不启用在线算路。
- 横屏绘制隐藏底部导航，竖屏保留。缩减编辑栏为图标。右侧 2D / 3D 按钮切换俯视与倾斜视角，矢量底图支持时可显示立体建筑。未移植桌面山体高程网格。
- BRouter 搜索与解码方法纳入 [Android ART 基准配置](https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure)。仅对超过 20 km 的大路候选调整搜索轮次并保留细节重建。最近距离和最小爬坡仍保留两轮搜索。候选之间不共享搜索过程中会被修改的节点。

### 验收证据与边界

以下证据保存在本机工作区。使用 Android API 36 隔离模拟器，四核、192 MiB Java 堆，x86_64 环境运行 ARM64 测试包。未连接用户手机。

- 上海经平湖、嘉兴、杭州到绍兴北部的[五站测试路书](../../dist/mobile-ux/offline-fix/five-stops-check.md)全程超过 250 km。已复测[暂停](../../dist/mobile-ux/offline-fix/five-pause.png)、[重开](../../dist/mobile-ux/offline-fix/five-reopen.png)、[继续](../../dist/mobile-ux/offline-fix/five-continue.png)和[底图 773/773 资源核验](../../dist/mobile-ux/offline-fix/five-done.png)。底图 23.6 MB，沿途路网 16.0 MB。南昌样本在飞行模式重启后核验[离线资源](../../dist/mobile-ux/offline-fix/offline-details.png)。下载与编辑截图来自本轮分阶段构建。
- [横屏编辑](../../dist/mobile-ux/offline-fix/edit-wide.png)、[竖屏编辑](../../dist/mobile-ux/offline-fix/edit-port.png)、[倾斜视角](../../dist/mobile-ux/offline-fix/3d-final.png)均做过模拟器检查，未单独验收建筑模型。
- 在同一块 E120_N30 路网上做四段各三次求解。[更新前大路优先](../../dist/mobile-ux/offline-fix/base-cold.log) 92.280 秒，[新版大路优先](../../dist/mobile-ux/offline-fix/speed-profile-avd.log) 77.514 秒，均为 2659 个点、267.65 km、爬升 833 m。新版在模拟器手动触发了 speed-profile 编译。两次计时包含代码和编译状态差异，不能单独归因于某项优化或承诺侧载首开速度。
- [另一轮最小爬坡](../../dist/mobile-ux/offline-fix/art-reuse.log)首次 80.935 秒。此后大路优先从已有候选选线耗时 18 ms，后续四次直接命中会话结果，未启动新搜索。地图收到路线到出帧分别为 190、283、274、251 ms，不包含点击派发时间。
- [桌面 JRE 对照](../../dist/mobile-ux/offline-fix/desktop-five-bench.log)使用相同测试点和 Android 脚本，双线程首次 4.625 秒，热运行中位 2.485 秒，未包含界面、审计、网络与客户端后处理。[跨城对照](../../dist/mobile-ux/offline-fix/astar-pairs.log)大路优先 10 组几何保持一致，其余两种策略试验性减少搜索轮次时 20 组中 7 组变化，故未采用。
- [公网实测](../../dist/mobile-ux/offline-fix/public-live.log)中脚本预热成功后重启没有再次上传，公网 GET 仍在约 10 秒超时。缺图后自动补齐，南昌本地求解 4.966 秒。另一次[新路网下长途回退](../../dist/mobile-ux/offline-fix/real-fallback-all.log)本地求解耗时 111.620 秒，不含等待和下载。上述两次发生在本轮前序构建。最终包的网络缓存、并发、回退、禁行与重选走自动化回归，未取得可复现的在线提速数据。

| 最终包五站实测 | 里程 | 累计爬升 |
| --- | ---: | ---: |
| [大路优先](../../dist/mobile-ux/offline-fix/verified-main.png) | 267.65 km | 833 m |
| [最小爬坡](../../dist/mobile-ux/offline-fix/verified-climb.png) | 264.37 km | 806 m |
| [最近距离](../../dist/mobile-ux/offline-fix/verified-short.png) | 264.28 km | 822 m |

[最终构建](../../dist/mobile-ux/offline-fix/speed-art.log)通过 verifyCore、36 类 272 项单测、assembleRelease、lintVitalRelease、APK 载荷和签名检查，无失败和跳过。合并清单无粗略或精确定位权限，明文网络保持关闭。ARM64 0.4.0 版本码 4，沿用本机 Android 调试测试证书。[本地 APK](../../dist/mobile-ux/delivery/Meridian-Android-0.4.0-arm64-release.apk) 共 21,396,352 字节，SHA-256 为 `3587528e415f557eadd0c04b7b921a5d45f505e2a3c513b53857609816ca82e1`。仅作本地测试，未发布 GitHub。

## 2026-12-27 · Android 0.4.0 本地验收更新

### 底图与真机试用

原来只有点和线的画面来自未准备当地矢量底图的离线测试。导入路书默认隔离，路书携带路线，`.rd5` 用于算路，两者都不包含街道、地名和水系的底图。现在镜头停稳后抽查当前视野已渲染的底图要素，排除路线和标记。缺图、导入隔离和在线加载异常分别提供离线地图、本机状态或重试入口。抽查用于提示，不能代替沿线离线资源校验。

在模拟器中对五站样本明确允许联网，并用应用内「离线准备」确认导航路网 16.0 MB 和底图资源 769/769 项、23.5 MB。开启飞行模式并关闭 Wi-Fi，冷启动后仍能浏览沿线道路、水面和地名。最终包重测了渐进出线、点选备选、三策略回切及横竖屏编辑。改线后需要重新确认覆盖范围，当前视野有图不表示新路线全程已离线就绪。

- [双项校验](../../dist/mobile-ux/offline-fix/gate2-map-data.png) · [断网重开](../../dist/mobile-ux/offline-fix/gate2-offline-real.png) · [平移缩放](../../dist/mobile-ux/offline-fix/gate2-drag.png) · [倾斜视角](../../dist/mobile-ux/offline-fix/gate2-tilt.png)
- [实际底图上规划第 3 段](../../dist/mobile-ux/offline-fix/acceptance-prefix.png) · [确认后结果](../../dist/mobile-ux/offline-fix/acceptance-550.png) · [横屏](../../dist/mobile-ux/offline-fix/acceptance-edit.png) · [竖屏](../../dist/mobile-ux/offline-fix/acceptance-portrait.png)
- 真机建议同签名覆盖安装，先联网准备到两项均就绪。手动暂停后核对进度，再继续并切到后台。长线公共底图单批最多 2,900 张或 42,000,000 字节，触及上限需主动继续下一批。关网重开，沿线远近各看一次，再切三种策略。导入隔离、隐私区及严格离线时保持联网限制。

### 第一关 · 冻结三份骑行脚本

优先只求当前策略，分段验证后显示前缀，完整路线生成前禁用成品导出。后台补齐其他候选，结果按当前输入核对，显示虚线与可点选的提示，保留当前主线。输入不变可直接从会话恢复。在线请求继续受隐私、节点与预算约束。协调器仅抽出在线通信和路线组装，三个文件分别为 230、462、202 行。离线暂停保留双项计数，服务启动受限与主动暂停分开处理。比例尺、路点和备选提示避让控件，横屏编辑收起底部导航。

[五站固定输入对照](../../dist/mobile-ux/beta2-qa/five-android.json)使用同一块 E120_N30.rd5，最终三策略的顶点数、里程、爬升和逐点经纬高摘要均保持一致。大路优先 267.65 km / 833 m，最小爬坡 264.37 km / 806 m，最近距离 264.28 km / 822 m。四段前台搜索从 12 次降到 4 次，其余 8 次转后台。第一关 293 项 Android 单测通过。

[旧版无底图计时](../../dist/mobile-ux/offline-fix/speed-profile-avd.log)整线等待 77.514 秒。[第一关同条件计时](../../dist/mobile-ux/offline-fix/gate1-final.log)大路首段绘出 8.576 秒、前台整线求解 15.906 秒、全部比较 34.199 秒。少坡分别为 9.323、14.254、34.632 秒。此组仅比较调度，底图体验以第二关为准。

### 第二关 · 同源脚本与真实路网

Gradle 从仓库 resources/profiles 打包三份脚本，生成 engine.txt。安装升级时更新变化的引擎资源并让旧脚本缓存失效，保留有效路网。[覆盖升级摘要](../../dist/mobile-ux/offline-fix/gate2-upgrade.sha256)可供复核。Windows 与 Android 核心源码和桌面脚本未改。

[真实路网对照](../../dist/mobile-ux/beta2-qa/core-comparison/report.md)用三块路网、50 组固定点位各执行三种策略，包含步道、连接匝道、桥梁、隧道和轮渡。Windows 自带 Java 引擎与 Android 主机 JVM 的原始候选几何由 104/150 提高到 150/150。杭州花港公园一组约 273 m 偏移，两端均拒绝，未放宽吸附限制。其余最终选线几何由 93/147 提高到 146/147，再单独补齐手机端信号灯权重后达到 147/147。117 项两端高程完整的结果中，累计爬升绝对差中位数 0 m、最大 7 m。

[最终版模拟器实测](../../dist/mobile-ux/offline-fix/acceptance-final.log)在已缓存真实底图且飞行模式下，少坡首段绘出 10.718 秒，前台整线求解 15.077 秒，初线 264.59 km / 808 m。34.283 秒完成候选比较，未自动换线。手动接受后再切三次均命中会话记录，绘出分别耗时 485、116、154 毫秒。以下为切换后屏幕读数。

| 策略 | 里程 | 累计爬升 |
| --- | ---: | ---: |
| [大路优先](../../dist/mobile-ux/offline-fix/acceptance-422.png) | 267.67 km | 836 m |
| [最小爬坡](../../dist/mobile-ux/offline-fix/acceptance-550.png) | 264.63 km | 807 m |
| [最近距离](../../dist/mobile-ux/offline-fix/acceptance-674.png) | 264.52 km | 823 m |

[Android 构建](../../dist/mobile-ux/offline-fix/acceptance.log)通过核心核验、40 类 298 项单测、Release 构建、lintVitalRelease、资源和签名检查。桌面类型检查通过，首次并行测试遇到临时目录清理冲突，单独复跑及[限制四个工作进程的全量复跑](../../dist/mobile-ux/beta2-qa/desktop-rerun.log)通过 810 项。线上调度以受控请求测试，未以此推算真实公网速度。模拟器使用 speed-profile 和 ARM64 转译，时间不代表手机。

[本地 ARM64 APK](../../dist/mobile-ux/delivery/Meridian-Android-0.4.0-arm64-release.apk) 为 21,429,480 字节，SHA-256 为 `7b237d1f0bd093137ef85a6c4cc08577fa313e32c3e2ce28074eab55639a3971`。沿用 0.4.0 版本码 4 和本机测试签名。未向真机安装，未发布 GitHub。

---

## 2026-12-29 ~ 2026-12-31 · `0.5.0-beta.1`（`versionCode 5`，分支 `beta/v1.3.0-beta.1`）

- **跨端术语与接力闭环**：统一「发送至手机」「发送至码表」「发送下一段」「重新发送」「其他应用」及路线/路线库实体命名；保存时保留各段算路来源，支持显式换乘组与编号导航课程接力及回执详情展示。
- **Strava 独立授权与直唤**：接入 Android 回环授权、加密续期、定向配置领取与骑行上传进度持久化；授权与「发送至码表」优先直唤本地 Strava 应用，支持已同步骑行直开查看及将规划路线作为历史活动上传。
- **最新 APK（已同步至 Pre-release）**：`dist/releases/2026-12-31-v1.3.0-beta.1/Meridian-Android-0.5.0-beta.1-arm64-v8a-debug.apk`（`26,717,290` 字节，SHA-256 前 12 位 `408a7aed3b65`，对应双端 CI 全绿提交 `4e6951e`，已含 2 m 接缝断边与 `<trkseg>` 导出修复）。已上传至 GitHub Pre-release `v1.3.0-beta.1`。
