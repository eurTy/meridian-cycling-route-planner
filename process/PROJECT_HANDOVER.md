# Meridian · 子午线骑行路线规划 · 项目交接

[项目首页](../README.md) · [换机接续](RESUME.md)

> **2026-12-31 状态同步**：正式基线仍为 `main` 上的 `v1.2.0`。活跃开发已推进至分支 `beta/v1.3.0-beta.1`（桌面 `1.3.0-beta.1` / Android `0.5.0-beta.1`），包含统一术语、分段接力、Strava 闭环与工作区命名整理，详见 [v1.3.0-beta.1 说明](../docs/releases/v1.3.0-beta.1.md)。下文保留 `2026-12-20` 交接时的完整历史上下文。

> 2026-12-20 整理。下文按需求发生时的版本记录，保留当时的本机路径和发布状态。当前分支已收录后续工程和实验资料，实际入口见换机接续。

**记录日 2026 年 12 月 20 日**　桌面基线 [v1.2.0](https://github.com/eurTy/meridian-cycling-route-planner/releases/tag/v1.2.0) · [204fc9b](https://github.com/eurTy/meridian-cycling-route-planner/commit/204fc9b9a8daebc2d1e1461087dc60f1cdcef49f)　历史名称 RoadPlan Studio / Road_plan

Meridian 解决骑行前后两件事。出发前在地图上比较不同走法，手动修正个别路段，带着可信的里程、爬升和补给提示去骑行。骑完后按真实轨迹核对走过的路，确认后才计入个人足迹。**建议线路与实际经过的记录必须分开保存。**

| 接手目的 | 起点 | 先确认什么 |
| --- | --- | --- |
| 运行已发布版本 | [项目首页](../README.md) · [操作手册](../docs/guide.zh-CN.md) | Windows x64，安装包和便携包都沿用旧应用数据。先备份原项目和草稿 |
| 复现当前正式版 | [开发说明](../docs/development.zh-CN.md) · [本版修订](../release-notes.zh-CN.md) | 从标签单独检出。跨端开发请使用主线 |
| 排查选线错误 | [策略代码](../src/main/routing/cycling-strategy.ts) · [通行检查](../src/main/routing/structure-access.ts) | 先固定路网版本、实际接道点、通行约束与高程来源，再比较里程 |
| 接续手机和电脑互通 | 本文第六节 | 使用主线的 `android/` 和互通试例。v1.2.0 的旧源码包不含手机工程 |
| 追溯旧决定、失败案例和发布证据 | 本文第二、五、七节 | 比较提交和产物摘要。同一版号有过多次打包 |

## 2026-12-20 · Windows 发布检查与 Android 路网样本

**接续开发请选 `main`。** Windows 正式版仍为 [v1.2.0](https://github.com/eurTy/meridian-cycling-route-planner/releases/tag/v1.2.0)。主线包含 Android 0.4.0 开发工程、局域网互传和[发布检查修复 3cc414c](https://github.com/eurTy/meridian-cycling-route-planner/commit/3cc414ca2f67ab444028a8c7c5bf5ef7a7fcd020)。本轮在 Windows x64 上本地构建和验包，未发布新版本，未替换已有附件。

### 为什么会拦住发布

旧脚本把源码里的所有 `.rd5` 文件都视作本机路网缓存。Android 回归测试需要仓库中的 `android/app/src/main/assets/segments4/E115_N25.rd5`，因此 Windows 发布检查在导出源码时失败。删除样本会破坏手机端的真实路网测试。

[源码检查](../scripts/windows-release-source.mjs)现在只接受这个精确路径。它从同一份 Git 归档读取 `engine.txt` 和样本，要求清单只有一条路网记录，并独立核对实际字节。样本大小为 25,454,122 字节，SHA-256 为 `9d3a93d25cd90f0b24ffab24d5159637ac5a54ddf1482dafa1beab2673341929`。其他路网、私有配置和密钥仍会被拦截。Windows 运行时的 `E115_N20.rd5` 与 `E115_N25.rd5` 继续按桌面资源清单独立检查。

### 修复提交的验证结果

| 核验项 | 结果 |
| --- | --- |
| [发布检查回归](../scripts/windows-release-source.test.mjs) | 7 项通过，覆盖缺失、路径及大小写变化、额外文件、截断、等长替换、篡改清单和私有输入 |
| 桌面 | 两个 TypeScript 工程类型检查通过。59 个测试文件共 795 项通过 |
| Android | 79 项单测通过，包含真实路网样本读取。核对 119 个核心类、14 个补丁摘要和 5 项资源 |
| Windows 打包 | 安装版和便携版各有 191 个文件与目录版一致，两个包的 7-Zip 完整性检查均通过 |
| 源码归档 | 699 个文件与 Git 清单一致，ZIP 的 CRC 和 `source.androidSample` 校验通过。正式标签的旧源码包有 286 个文件 |

以上数字对应 `3cc414c`。新提交会改变源码 ZIP 的摘要。请按[换机复验步骤](RESUME.md)检查当前提交，使用当次报告，不要将新产物与第七节的正式版摘要混用。若样本核验失败，先核对提交、清单和文件内容，保留原样本与拦截规则。计划更换样本时按[开发指南](../docs/development.zh-CN.md#验证-windows-发布文件)复核来源与授权。手机与电脑间的真实传输、覆盖安装和户外路线仍需单独验收。

## 1. 先辨明版本、资料和数据

截至记录日，交接前的 `main`、本地 `origin/main` 和 `v1.2.0` 解引用后都是 `204fc9b`。该提交有 40 次可达提交记录，标签从 `v1.0.4` 到 `v1.2.0` 共 10 个。后续文档提交会改变分支头，复现实验请使用固定标签或提交。迁移仓库时，公开名称和程序改用 Meridian，Windows 安装标识仍为 `com.roadplan.studio`。

交接依据包含项目目录下 2026 年 12 月 10 日至 16 日的 6 条主会话，归集到 282 条输入事件、155 条任务结束答复。输入包括连续补充、截图和选择回答，数量不等于独立需求数。12 月 7 日至 9 日以仓库记录补足，12 月 19 日至 20 日的手机工作以本地源文件、变更记录、测试 XML 和安装包为据。文中将重复反馈合并，按后续决定标记替代关系。单独的个人地图册行程、个人轨迹、聊天附件、服务配置和本机日志均不随文档公开。

### 必须分开保留的四类内容

1. **Windows 正式源码。** [v1.2.0 源码树](https://github.com/eurTy/meridian-cycling-route-planner/tree/v1.2.0)含桌面端、构建与测试、三份 BRF 配置和已归档的 Go 研究。版本比较可从 [v1.1.6 到 v1.2.0](https://github.com/eurTy/meridian-cycling-route-planner/compare/v1.1.6...v1.2.0) 开始。
2. **迁移前的本机开发工作。** 当时 11 个已跟踪文件有改动，另有未跟踪的 Android 工程、桌面路书交换与局域网传输代码、测试、互通规范及工作流。上述开发内容现已归入主线。旧独立工程 `MeridianAndroid/` 被根目录 `.gitignore` 忽略。把整棵工作区重置到标签会丢失部分开发成果，单独保存 Git 差异也漏掉未跟踪和忽略的文件。
3. **个人项目和草稿。** 默认项目为 `%APPDATA%\roadplan-studio\workspace\footprints.gpkg`，也可以手动打开别处的项目。`src/renderer/src/store/planner-draft.ts` 的 `watchPlannerDraft` 与 `openPlannerProject` 以项目文件路径为键，在 IndexedDB 的 `meridian-planner/drafts` 中读写规划副本。清空规划会删除该副本，移动或改名 GeoPackage 后可能找不到对应草稿。退出程序后分别备份用户数据目录和外置项目文件，重要路线另导出。升级测试在隔离配置中打开副本，不要拿日常草稿试验迁移。
4. **构建缓存与现场证据。** `dist/.brouter-assets` 用于构建，`dist/brouter-core` 是开发环境的算路运行目录，`dist/release-1.2.0` 保存本机正式交付物。运行时另有路网、地图、高程、地名等缓存。历史报告中指向 `dist/` 的日志通常不随 Git 分发，复验时应保留新的日志、版本、路网文件名和摘要。

## 2. 从需求到实现的变更记录

下表时间为项目使用的北京时间。对相互冲突的要求，保留变化原因和最后落点。界面验收、源码合入、发布标签和实机验收分别记录。

| 日期或版本 | 原问题与要求 | 采纳结果、替换关系与依据 |
| --- | --- | --- |
| 12 月 7 日至 9 日 | 电脑端集中做路书，导入历史轨迹供参考。支持途经点、改道、跨河、提示点和码表导出，尽量减少重复算路 | `ad33b05` 建立工作台。后续 `930eb17`、`6dc3a64`、`36c0650`、`4b74877` 统一分段重算、标明直接连接、增加风险复核和自动提示、隔离渲染进程并修复并发取消。早期[产品分析](../docs/product/product-direction.zh-CN.md)和[个人规划方案](../docs/design/personal-cycling-planner-plan.zh-CN.md)保留当时的设想。订阅、社交和群体热度评分未列为已交付功能 |
| 12 月 10 日 | 大路策略避开国道和桥隧，错误绕入乡道。要求测试多个城市、多个途经点、国道换号、独立车道及禁骑情况 | 减少单纯因为桥隧身份产生的代价，按实际可骑行长度、同编号连续性和通行证据比较。保留原底图，国内可疑通道和路线明显绕行时补充高德普通自行车复核。底图上的道路线条不能证明自行车可以通过。见 `6232e0a`、`f00226a` 及[同点复验](../docs/analysis/route-weights-regression.zh-CN.md) |
| 12 月 10 日晚至 11 日 | 希望备选是真实道路、可直接选择、不挡主线，不用微小差异凑数量。个别过江点只能轮渡，单段失败还会影响其他分段 | 路网与高德候选保留实算几何、来源和风险，抑制近似重复方案。可从线条、编号或侧栏切换，隐藏备选只影响显示。跨水同时核对两岸接道与携车条件。见 `f00226a` 和 `src/main/routing/route-alternatives.ts` |
| 12 月 11 日 | 连续部署三点、拖动和切策略时卡住，公网 BRouter 返回 403 或超时。曾尝试专用服务、Go 自研、全国预装、现场建图和四叉树预编译 | 目标进一步明确为全球可扩展、少量朋友开箱可用、无需维护托管。停止依赖自建服务和客户端拉取大范围 PBF，保留 [Go 归档及实测](../archive/go-routing-20261211/README.md)。桌面回到 BRouter、本地精简 Java、核心两块 RD5 和按需下载。现有 [部署模板](../deploy/brouter/README.md)只是可选备用节点 |
| 12 月 11 日深夜至 12 日，1.0.2 至 1.0.4 | 拆开本地试用、数据备份、升级和正式分发。要求缺图时可继续算路，避免公共服务限流拖慢已缓存路线 | `0f692e5` 为 1.0.2、`d779191` 为 1.0.3 的历史提交。早期[状态记录](../docs/2026-12-11-work-status.md)只反映当时版本不明的现场。1.0.4 后续取消 Valhalla / FOSSGIS OSRM 应急方案，改回同类 BRouter 策略及国内高德补充。`3468c53` 为 1.0.4 修订基线 |
| 12 月 12 日，1.0.4 | 隧道穿山、桥梁跨峡谷时地表高程造成虚假坡度，等算完路再改海拔会让最小爬坡选错路 | 桥隧按两端高差与沿线长度处理，入口和出口的异常高差标为未知，本机原生搜索同时纳入。相关文件为 `scripts/BRouterStructureGrades.java`、`scripts/brouter-structure-patch.mjs` 和[固定样本报告](../docs/test-plan/results/v1.0.4-portal-grade.md)。在线引擎未必有相同补丁 |
| 12 月 12 日，1.0.5 | 拖动要先看到贴路预览，高德备选要能切换，首条路线不应等待全部后台复核。连续标点时须保持操作 | `ed796ce` 引入渐进算路。先交付本地检查后的首线，后台再补候选与复核。隐藏窗口出现约 1 秒迟滞的历史实验指向低频帧调度，当时停止大范围改写 React 渲染。测交互必须区分前台、后台和纯引擎耗时 |
| 12 月 12 日晚，1.0.5 标签之后 | 约 242 km 的长段暴露固定绕行上限、接驳和联网预算问题。要求风险分级，避免高德备选自动带来整段额外精算 | `a3dc51d` 采用分段动态绕行预算并处理接驳和请求次数。`4f63931` 按高速干道暴露程度计价，增加按需沿高德走向试算三维路网。`008015e` 精简工具区，支持移动控件和询问框。三次提交晚于本地 1.0.5 标签，复验不可只看历史打包文案 |
| 12 月 12 日晚至 13 日，1.1.0 | 支持直接点线、减少逐项确认、单列算路日志、切换在线偏好、双层地名、拖线折返修正。已完成路线合并后可超 250 km | `8febead`、`a8654dd`、`8f681a1`、`ebff4d9` 收拢。保留显式途经点，必要时清理隐藏改道点。合并只改变显示和编辑单元，各原始求解分段仍独立受限。后续 1.1.6 再次调整默认在线策略 |
| 12 月 13 日，1.1.1 至 1.1.2 | 开屏动画随真实加载结束。全屏隐藏工作台仍可标点、改道、搜索。窗口内半全屏和右边缘唤醒独立，弹层也要匹配透明度 | `b602021`、`7f6429e`、`155416f` 增加开屏、图标和聚焦模式，统一弹层样式。最终保留顶部和右侧工具背景约 65% 透明、海拔约 50% 透明的视觉方向，深色主题给浅色字与图标补暗描影 |
| 12 月 14 日，1.1.3 系列 | 最小爬坡反而更高、最近距离反而更远，二次切换重复计算，长段松手回弹。希望保留前一路线，撤销只处理编辑，口岸能有合理接续 | `6be7823` 为本地标签目标。之后的 `8cab810` 稳定候选比较、缓存与旅客换乘，`9082c0c` 彻底撤掉可选的辅路模式，`1e3268e` 增加慢切换检查。若要复验这些修复，使用后继版本。口岸接续分离骑行和非骑行里程，并未把禁骑道路变成骑行通道 |
| 12 月 14 日晚至 15 日，1.1.4 至 1.1.5 | 密集碎等高线、异常地形坑尖、虚高坡度、拖线后长段缺海拔。要求全地形通用，二维和三维表现一致 | `cd6f427` 加入三维、精简等高线、缓存与载入反馈。`9de8c99` 在换线、改道和草稿恢复后沿二维轨迹补采地形。地表估算只供查看，缺测灰线不计入可信爬升 |
| 12 月 15 日，1.1.6 | 有路网仍频繁上传策略、在线超时。落点远离道路，触屏双点误放大，想独立收起侧栏、恢复上次视野、空白时按城市打开 | `2e1e193` 统一接道、高程和缓存。`eb5e286`、`88d354c` 恢复智能优先并分开冷连接预算。`b6f66fc`、`f78c747` 修正触屏、侧栏、指南针、手动模式、IP 定位和测试隔离。该版有同号补丁，需比对提交和摘要 |
| 12 月 16 日，1.2.0 | 复审候选评分、高程、隐私、备选接道、长线导出和重复渲染，统一名称、发布入口和桌面程序 | `1642cd5` 修复缺高程候选引起的评分反转、峰谷结算、步行道路准入、足迹拟合、地形刷新与长路线提示。`204fc9b` 发布 Meridian，分开首页、使用与开发手册。安装版和便携版共用旧数据目录 |

## 3. 桌面工程与选线路径

### 从点击到可导出的几何

1. `src/renderer/src/components/MapCanvas.tsx` 配合 `map-taps.ts` 和 `route-hit.ts` 判断标点、拖动、选线。地图内部和导出以 WGS-84 经度在前、纬度在后，高德坐标转换集中在 `src/shared/coords.ts` 及相应服务边界。排查偏移时先区分坐标系、点击位置和道路吸附。
2. `src/renderer/src/store/useAppStore.ts` 管理 `waypoints`、`legs`、提示点、待算状态、历史快照与切换策略。`route-memory.ts` 负责规划记忆，`planner-draft.ts` 负责跨重启恢复。拖线的隐藏点、显式途经点和合并切点不能按同一规则删除。
3. `src/shared/ipc.ts` 定义进程间协议，`src/preload/index.ts` 经受限接口连接 `src/main/ipc-handlers.ts`。主进程 `src/main/index.ts` 启用上下文隔离与沙盒，初始化 `GeoPackageStore` 和 `BRouterService`。修改接口须核对类型、预加载、主进程和渲染调用四处。
4. `src/main/routing/brouter-service.ts` 的 `BRouterService.route` 组织覆盖检查、候选求解、限制、路线诊断和回退。`brouter-local-runtime.ts` 与 `scripts/ParentBoundRouteServer.java` 处理回环服务和进程生命周期。检查残留 Java 进程、Windows 文件锁或路网清理时，应同时查看 `brouter-tiles.ts` 与 `e2e/brouter-process-lifecycle.e2e.mjs`。
5. `structure-access.ts` 的 `taggedAccess`、`auditStructureAccess` 与 `auditUnmarkedCrossings` 检查通行证据。`ferry-routing.ts` 处理轮渡，`port-access.ts` 和 `src/shared/transfer-sections.ts` 处理非骑行接续。`amap-cycling-review.ts`、`provider-road-route.ts`、`corridor-reconstruction.ts` 分别负责国内复核、候选接驳和按需沿走向试算。
6. `route-phases.ts` 的 `mergeReviewedRoute` 合并后台结果。相同几何保留原高程和审计证据。普通备选由骑行者选择，明确阻断或具备实质安全改进的结果才可能改变首线。已取消、超限或属于已修改路段的旧结果不能覆盖新操作。观察 `firstRouteVisibleMs` 与 `finalReviewMs`，并行阶段耗时不可直接相加。
7. `src/shared/route-measurements.ts` 负责完成分段的测量、投影和改道计划。`src/shared/geo.ts` 的 `navigationExportIssue` 判断导航导出条件。`src/main/io/route-exporter.ts` 的 `generateAutoNavigationCuePoints`、`buildRouteFitBytes`、`buildRouteGpxXml`、`buildRouteGeoJson` 生成码表提示和文件。界面、地图和导出应采用同一条已完成的路线。

### 三种策略如何判定

先固定合法通行、接道点、轮渡和避让条件，再用同一组候选比较。以下为 v1.2.0 的 `src/main/routing/cycling-strategy.ts` 行为，修改任一策略要同时回归另外两种。

| 选项 | 代码 | 判据 |
| --- | --- | --- |
| 最近距离 | `cycle-shortest` | 从合格候选中选实算里程最短者。起终点不同、未接通或禁行的短线不能用来证明算法选错 |
| 最小爬坡 | `cycle-low-climb` | 在绕行预算内，按可比较的累计爬升收益选线。爬升相同时再选短者。高程来源不一致、缺口无法抵消或差异不足时不承诺更少爬升 |
| 大路优先 | `cycle-main` | 先比较分类有效的候选。若有与基准可比的高程，只在这些候选与基准间使用统一的道路代价和爬升收益评分。否则按道路代价比较，再以实际距离、连续性破平局 |

**例子。** 以 150 km 的最短可用基准为例，普通策略最多额外走 10 km。100 km 以内按 8% 计，之后每增加 10 km 多给 400 m。还要扣住单次 250 km 上限，因此 248 km 的基准最多增加 2 km。高暴露桥隧用 `safetyDetourLimit` 另算，避免短程因普通预算太小而无法绕开风险。

`weightedRoadDistance` 从总里程中减去主干里程的 10% 和次级干道里程的 4%，再加入路面、设施、暴露和信号灯等修正。`mainRoadSelection` 在高程可比时，每少爬 1 m 再抵扣 8 m 的评分代价。这个折算只用于排序，侧栏和导出仍报告实际里程。不能在两两比较中来回切换计价方式，否则新增一个缺测备选就可能颠倒其他两条线的先后。

`compareAscent` 区分完整同源、同向同序公共缺段和有界缺失。局部缺失路径的预估余量按实际缺失长度计算，`partialMeasurement` 超过 5% 不再给出这类估计。完全相同缺口的抵消走独立判断。不得把缺测当零，也不得用地图地形补齐值反推骑行道路的真实坡度。

**旧兼容规则。** `src/shared/types.ts` 的 `plannerMode` 将旧值 `cycle-frontage` 恢复为 `cycle-main`，打开时保留既有几何。内部仍保留 `resources/profiles/cycling-frontage-first.brf` 及部分兼容路径。不能根据文件名恢复第四个骑行选项，也不能在删去旧菜单后直接删掉引擎配置。

## 4. 接手后要保持的行为

### 地图交互与状态

- **开始和续点。** 空路书双击或触屏双点设起点，后续单击续点。双点不应放大地图，双指、滚轮和加减键仍能缩放。保留手动模式，指南针标出 N，点击恢复北向上。深浅主题切换后，搜索结果、底图选择器和确认框都要检查，不能只核对常驻工具条。
- **原点与接道点。** `src/shared/waypoint-snap.ts` 的 `routedWaypoint` 要求相邻有效道路端点彼此相距不超过 2 m，且各自距点击位置不超过 50 m，才展示吸附位置。原始点用于草稿、隐私、撤销和缓存。无路、待算、直接连接、禁行或接道不一致时保留原点供判断。明显偏移要显示两处位置，达到 1 km 自动展开。单看图钉不贴线还不能断定算法错误，应先检查附近是否存在可骑路网。
- **拖动与撤销。** 先用已有本机路网做局部快速预览，停稳后尝试精算，松手正式求解。预览不下载瓦片、不计入导出。松手后继续加点，只要原段和拖动目标未变，长段结果应能落地。隐藏改道点形成的冗余往返可清理，明确的往返途经点和合并切点必须保留。切策略不占用撤销步骤，撤销点位后尽量保留此后选定的策略。
- **减少遮挡。** 左栏可独立半隐藏。窗口内聚焦用 `Shift+F`，全屏用 `F`，触及边缘可唤醒工具。两种状态都保留编辑。按 `Esc` 先取消正在进行的操作，再恢复工作台。允许拖动地图控件和询问框，保留恢复控件位置入口。海拔图单击定位，按住移动才连续定位，单纯悬停不能反复拉走视野。
- **进度。** 分段百分比反映已完成步骤，下载百分比依赖已知总字节数。地形进度沿 2D / 3D 按钮从左下起顺时针推进。步骤耗时不等，不能把百分比直接换成剩余秒数。

### 海拔、坡度和地形

`src/shared/elevation-quality.ts`、`elevation-gain.ts` 与 `route-measurements.ts` 共同处理道路高程。单点毛刺优先依据相邻有效观测修正，极端峰坑或无法确认的连接标为未知。保留负海拔、零海拔和真实陡坡。累计爬升按 1.5 m 滞回和确认峰谷结算。示例高程 42、47、46 m，已确认上升 5 m，末尾回落 1 m 不扣去前段爬升。遇到缺口须分开结算。

悬停坡度和陡坡识别分别使用约 50 m、100 m 的距离窗口。持续约 200 m 且平均达到 8% 的陡坡才进入对应提示。检查稀疏长边、异常短边和缺测区间，不能简单截断所有高于某百分比的坡度。

`src/renderer/src/components/route-terrain.ts` 负责二维路线的地形估算。`terrain.worker.ts`、`src/shared/terrain-quality.ts`、`contour-quality.ts` 负责地图地形与等高线。相邻瓦片到达后刷新受影响区域，按面积、宽度、局部起伏和间距去掉碎片与对应标注。近海平原和高海拔台地应得到一致的处理，不能用某一绝对海拔剔除碎片。切换视图不得改变策略、已算距离或正式爬升。

### 网络与隐私

| 场景 | 预期行为 | 定位入口 |
| --- | --- | --- |
| 默认智能模式，已有路网 | 直接用本机 BRouter。启动时固定短线的服务探测与当前路线请求分别计数 | `brouter-service.ts`、`online-brouter.ts` |
| 缺图且允许联网 | 可先试公网、已配置的备用节点，失败后按需补图。国内符合条件时使用高德候选或整段回退。每段在线路网 GET 预算 6 次，上传策略和高德请求另记 | `brouter-tiles.ts`、`provider-road-route.ts`、`amap-cycling-review.ts` |
| 启动或网络恢复 | 独立探测超时 20 秒。已覆盖区域在线模式的上传、算路预算各 7 秒。缺图时上传 16 秒，求解按距离分为 14、16、18 秒。这些是阶段上限，不能相加充当实测响应 | `online-brouter.ts` 的 `PROBE_TIMEOUT_MS` 与 `onlineDeadlines` |
| 隐私设置不可读、路点命中隐私区或明确离线 | 使用已有本机路网，不用这些点位在线算路或补图。地图图层、地名、地形采样、在线复核和启动定位要分别验证是否产生请求 | `src/main/ipc-handlers.ts`、`src/shared/geo.ts`、`routing-isolation.test.ts` |
| 空白默认项目启动 | 先恢复视野或已有路线，允许时才按出口 IP 估计城市，3 秒超时，城市坐标保留两位小数。失败时桌面回退东经 120°、北纬 30°。用户移动地图后迟到结果不得抢回视野 | `startup-location.ts`、`map-viewport.ts`。可用 `--no-geoip` 关闭定位，`--offline-routing` 限制算路联网 |
| 缓存清理 | 默认非内置路网容量 1 GiB，可选 512 MiB 或 2 GiB。超限时优先淘汰近期未使用者，目标降到上限的 85% 以下。保留内置和使用中的区块，检查取消后的临时文件与 Windows 文件锁 | `BRouterTileCache`、`e2e/brouter-cache-eviction.e2e.mjs` |

地图底图、算路 RD5 与地形缓存相互独立。看得到某条路不代表本机有拓扑数据，能离线算路也不代表每个缩放级别都有底图。排查在线失败时先看会话里的算路明细，区分探测、BRF 上传、求解、瓦片下载和高德复核。公开构建不带个人高德 Key。曾提出为朋友免配置，最终只在显式私有构建中允许注入，公开包必须继续检查。

### 足迹、通行和导出

- `src/main/io/track-importer.ts` 导入 FIT、GPX、TCX 或 ZIP。停表断点两边各自处理。`src/main/routing/draft-generator.ts` 的 `generateDraftCandidates` 用最近距离策略拟合，保留原始记录，草线经过审核才纳入正式足迹。早期答复中曾写按大路拟合，v1.2.0 实现已改动。
- 同一连续段涉及隐私区，只用已有本机路网。采样间隔超过 3 km、接道不连续、首尾偏移超过 100 m、轨迹与路网双向抽样不符，或里程差超过 100 m 与原长度 15% 中的较大者，返回原轨迹并提示。拟合过程按约 80 km 分块，跨块衔接也要复核。
- `src/main/db/migrations.ts` 定义 GeoPackage 元信息和 `records`、`sources`、`journeys`、`footprint_segments`、`visits`、`decisions`、`releases`、`privacy_zones`。原始记录、确认线段和通过次数分别管理。撤回记录应阻止相同几何重新进入待核队列。分享前用 `src/main/io/privacy-clip.ts` 的 `clipLineByPrivacyZones` 检查裁切副本，另查文件名、地名和提示文字。
- 普通标签缺失或复核尚未完成可提示后保存。明确禁骑、禁止携车、未完成分段、缺路网、超限、骑行直连、没有实际渡线的手绘水上段、相邻骑行段未接通会阻断导航导出。必要时保留 GeoJSON 草稿。手选高德二维路线的短接线虽可能计入里程，也要单独检查是否实际可通行。
- 口岸推行和换乘采用 `transfer` 语义，不计骑行里程。GPX 分轨迹段，FIT 分文件。跨境、桥隧或轮渡的现场通行条件仍需出发前核实。模板中的测试路线不构成通行许可。

## 5. 最有价值的回归反例

把旧故障保留成验证条件。历史里程受路网快照、策略文件、引擎和在线服务影响，换数据后先比较通行与几何，再解释数值变化。坐标和测试设置可在相应报告中查到，日常测试使用公共地标。

| 曾经失败的场景 | 历史证据 | 下一次怎样判定 |
| --- | --- | --- |
| G228 佛昙湾同编号国道被迫绕内陆 | [权重与回归复验](../docs/analysis/route-weights-regression.zh-CN.md)中一组固定取样由 33.672 km 缩为 31.367 km。另一组截图复原点从旧便携包 42.393 km 变为 31.532 km | 两组点不要串用。复核桥梁、往返、起终点微移和前面新增一站，避免靠首尾回头凑国道覆盖 |
| 多途经点、道路换号和中间短缺标 | [跨城多途经点实网复测](../docs/analysis/intercity-multi-waypoint-retest.zh-CN.md)含泉州至莆田、广州至清远、福州至宁德 | 对比仅首尾点与完整有序点列。所有点依次命中，连续同编号能解释，禁骑与方向限制仍生效 |
| 东海、钟鼓山隧道的绕行判定 | [1.0.4 实测](../docs/test-plan/results/2026-12-12-routing-safety.md)中东海 6,445 → 5,903 m，钟鼓山 2,011 → 3,447 m。有无高德主线一致 | 核对洞内采样点到主线的距离，确认几何实际绕开。单看提示、总里程或高德返回状态不足以证明绕行 |
| Fayet 隧道出入口出现 165.25%、98.09% 坡度 | [原生坡度复验](../docs/test-plan/results/v1.0.4-portal-grade.md)中边 2、10、11 置为未知 | 同测普通山路、峡谷桥、低于海平面和跨缺口终点，不能误删真实高差。分别看首次搜索和最终展示 |
| 无路网、403、补图、缓存再次命中 | [台州模拟 403 与真实下载](../docs/test-plan/results/2026-12-12-routing-safety.md)中首次 19,323 ms，再算 1,631 ms，轨迹摘要一致 | 分开注入错误与公网实测。重启复用、取消和 Windows 持锁清理都要覆盖，不能只验证首条成功 |
| 最小爬坡高于其他候选、最近距离反而更远 | 12 月 14 日先有 139 组前台记录，随后反馈仍能复现。修复后另记录 59 组、354 次读数，见 `8cab810`、`1e3268e`、`1642cd5` | 使用相同接道点和同一批合格候选，轮换执行顺序，再次切回。新增一条缺高程候选不应改变已确定的可比排序。要记录未能比较的原因 |
| 长段改道松手回弹、途经点撤销后丢策略 | `src/tests/brouter-drag-preview.test.ts`、`long-merge.test.ts` 和 `e2e/app.e2e.mjs` | 拖动 100 km 以上的段，松手后立即追加下一点。确认只改目标段，折返清理不删除显式停靠点，合并超长线仍能按原切点重算 |
| 拖线后海拔图只剩很长的灰色直线 | `9de8c99`，历史隔离复测中一段 471 个顶点只有 14 个原始高程，后来地形估算能覆盖全部顶点 | 切换高德二维、恢复草稿、离线缺地形、隐私区各测一次。估算值有明确标识，不能混入正式导出、可信爬升和策略排名 |

## 6. 手机工程和桌面互通的实际交接状态

**当前主线已包含手机工程和跨端代码。** 桌面 v1.2.0 的标签和原发布源码包仍保留当时内容。Android 0.4.0 是开发版，先从主线核对手机构建、互通试例和工作流。

### 手机里程碑

| 本地版本 | 已有成果 | 边界和证据 |
| --- | --- | --- |
| 0.1.0，12 月 13 日 | 独立原生 Android 验证，地图、本机 BRouter 核心和桥隧补丁、飞行模式、改道、海拔、GPX / FIT | 原目录 `MeridianAndroid/deliverables/` 保留 APK、源码与证据压缩包。与当时的 Windows 工程隔离 |
| 0.2.0，12 月 13 日 | 补在线算路、国内高德、隐私与严格离线、局部预览和深浅主题字色 | `MeridianAndroid/deliverables/v0.2.0/`。历史验收包括 20 个桌面对照样本和双主题检查，尚不能推断与后续桌面算法完全一致 |
| 0.3.0，12 月 13 日 | 标准包取消预装路网，支持按当前路线或视野下载、断点续传、导入和移除 RD5。加入 `.meridian` 文件交换 | `MeridianAndroid/deliverables/v0.3.0/验证报告.md` 记载 ARM64 Release 从 43.79 MiB 降至 19.58 MiB。台州、厦门测试了在线和飞行模式重算，巴黎测试了缺图和恢复联网。使用 Android 16 模拟器，不能据此认定实体手机全部通过 |
| 0.4.0，12 月 19 至 20 日 | 新目录 `android/`，混合分段策略、互传、GPX 导入、冷启动定位、可折叠底栏、内联搜索、旧示例恢复修正 | `android/app/build.gradle` 标为 versionCode 4、versionName 0.4.0。主线的 `android/README.md` 已同步到 0.4.0，变更见 `docs/interop/android-changelog.md` |

新目录应用标识为 `cn.meridian.pocket`，最低 API 26，目标 SDK 36，默认 ARM64。用 JDK 17、Android SDK 36 和项目 Gradle Wrapper。以下命令从主线仓库根目录执行。

```powershell
Push-Location android
try {
    .\gradlew.bat :brouter-core:verifyCore :app:testDebugUnitTest :app:assembleRelease
} finally {
    Pop-Location
}
```

在 `android/app/build/test-results/testDebugUnitTest/` 读回 6 份既有 XML。Coordinator 16、Offline 7、Portable 15、Resilience 12、Segments 9、WindowsGolden 20，共 79 项，失败、错误、跳过均为 0。记录日另核对 `Meridian-Android-0.4.0-arm64-release.apk` 的 SHA-256 与本机清单一致，为 `5ec53c51b944a563c9b5d3fdc5d368611625242cc09e92d1567af151dcfa503b`。同版本曾有多份构建，版本号不能代替摘要。Gradle 未提供发布证书时回落到调试签名，`assembleRelease` 成功不足以证明可长期覆盖升级。上述 XML 来自迁移前的构建。修复发布检查后重新执行了 Gradle 路由核心检查和 79 项单测，未做真机验收。

### 互通设计与未解决的差异

- **工程划分。** 本地规划保留桌面根目录，手机在 `android/` 独立构建。拟用 `v1.x.x` 与 `android-v0.x.x` 区分标签。`.github/workflows/android.yml` 已在主线，远端 CI 结果以对应提交的运行记录为准。先比对新旧两个目录里的 BRF、补丁、固定样本和许可，不能直接覆盖任一目录。
- **路书格式。** `src/shared/meridian-book.ts` 定义 ZIP 容器、清单版本 1 和 `EPSG:4326` 坐标。每条路书记录 `documentId`、`revision`、父清单摘要和成员摘要。缺测高程写 `null`，未知坡度用 `gradeUnknown`。可见路点、隐藏 `bend` 和对应 `mergedBreaks` 的 `merged-stop` 必须区分。限制为压缩 16 MiB、展开 32 MiB、单成员 8 MiB、清单 2 MiB、最多 4,096 个条目、4,096 个路点和 150,000 个轨迹点。
- **编辑边界。** `src/main/io/meridian-book.ts` 的 `readMeridianBook` 将未知通行字段、禁行或未核实、手绘直连、避让区及部分混源路线标记只读。桌面 `writeMeridianBook` 暂不导出换乘、手绘或水上模式。多策略允许逐段编辑，`Domain.kt` 的 `Plan.withLegMode` 在全部策略相同时收回单一策略表示。文件不包含整套应用配置，仍含真实坐标、路线名和手动备注，不能当作脱敏文件分享。
- **局域网传输。** `src/main/io/lan-transfer.ts` 在桌面主动开启临时 HTTP 服务，绑定所选 IPv4 地址和随机端口，以 16 个随机字节生成临时路径，检查同一子网，默认 180 秒关闭。手机用系统浏览器下载、回传，桌面确认后导入。只在可信网络试用，二维码、下载链接和真实路书不得进入日志或仓库。协议的成员摘要用于查损坏，不提供传输加密或发送者身份保证。
- **冲突与副本。** 理想流程是先预览，在本机保存当前路线，同文档分支不直接覆盖。`BookCopiesStore` 按文件摘要去重，默认保留 30 份。当前 `acceptIncomingBook` 仅对符合条件的已完成骑行段异步尝试保存，保存失败可能被忽略，界面却可能显示已保存。应使成功提示取决于写入结果，失败时保留当前规划和导入选项。
- **恢复保护。** 原手机示例会在覆盖安装后被当作真实草稿恢复，阻止空白地图定位。新代码按标题和完整点列识别内置示例，空白且允许时尝试 IP 定位，否则回落上海。桌面回退中心与手机不同。还需测试在示例上只改了策略、备注或其他元数据而未挪点的情况，避免误清真实改动。

下一轮优先做两端往返测试。用本地 `docs/interop/fixtures/river.meridian` 与 `river-mixed-desktop.meridian`，分别验证桌面保存、手机打开、修改一段、回传、撤销和再次导出。比较主线顶点与次序、逐段策略、合并切点、改道点、空高程、风险、提示和父版本链。重点追查以下差异。

1. 桌面读取会解析多条备选，但用于恢复的 `originalPath` 取首条，写入也只发现一条符合条件的原线。多备选文件往返应给出明确的保留或只读行为，避免无提示丢线。
2. 桌面已有 `bookReadOnly` 提示，仍须验证拖动、换线、快捷键、重启和另存路径是否都执行限制。当前 `planner-draft.ts` 的草稿字段没有单独保存 `bookOrigin` 与 `bookReadOnly`，尤其要测重启后来源链和只读状态。
3. 验证打开外来文件不会触发自动重算、寻址、地形补采等外发。另测损坏包、容量边界、旧文件、同文档并行改动、过期链接、非同网段、回传取消和电脑已有未完成路线。真实手机和模拟器的结果分别记录。

## 7. 复现正式版、验收和发布

### 建立独立的 Windows 基线

从空目录运行。环境为 Windows x64、Node.js 20 或更高、Windows x64 JDK 17、Git。验包另需 7-Zip。第一次构建会下载 BRouter、补丁输入和默认路网。不要把开发中的跨端工作区直接当成正式打包目录。

```powershell
git clone --branch v1.2.0 https://github.com/eurTy/meridian-cycling-route-planner.git Meridian-v120
Set-Location Meridian-v120
git rev-parse HEAD
git status --short
npm ci
npm run build:brouter
npm run typecheck
npm test
npx vitest run --config e2e/route-audit.config.ts
npm run build
npm run test:e2e -- --corridor
node e2e/app.e2e.mjs
```

`git rev-parse HEAD` 应输出 `204fc9b9a8daebc2d1e1461087dc60f1cdcef49f`。交互开发可在准备好 BRouter 资源后运行 `npm run dev`。若构建机缺少 Java，先核对 `JAVA_HOME` 与 `javac`、`jdeps`、`jlink` 是否来自同一套 JDK。安装版运行使用随包 Java。重新下载的 RD5 可能已更新，比较数值时记录实际文件摘要。

### 按改动选择专项测试

| 变更范围 | 命令或用例 | 验收要点 |
| --- | --- | --- |
| 触屏、地图与视口 | 分别运行 `node e2e/app.e2e.mjs --map-input`、`--map-offset-far`、`--map-geoip`、`--map-fullscreen` | 一次双点只设一次起点，严重偏移可见，迟到定位不抢视野，退出全屏不丢工作 |
| 拖线、接续和高程 | 同一脚本分别带 `--long-drag`、`--long-merge`、`--port-transfer`、`--elevation-click`、`--progressive-stress` | 长段不回弹，超长合并保留切点，换乘不计里程，点击和按住才定位，旧请求不覆盖新段 |
| 桥隧和通行偏好 | `node e2e/brouter-preferences.e2e.mjs`、`node e2e/brouter-profile-weights.e2e.mjs` | 主路、距离、坡度及跨河穿山组合都能复现，禁行检查始终有效 |
| 可见窗口选线 | `node e2e/strategy-desktop.e2e.mjs handover 18 20261214 local --twice` | 先用 `MERIDIAN_SEGMENTS` 指向含 `E110_N20.rd5` 的目录。固定随机种子与瓦片，分别记录两轮请求数、最终主线、爬升和里程 |
| 足迹与导出 | `src/tests/draft-matching.test.ts`、`privacy-export.test.ts`、`route-export-elevation.test.ts`、`route-exporter.test.ts` | 原记录可追溯，撤回不复活，停表不连线，隐私副本按边界切开，后半程仍有自动导航提示 |

### 本机打包和校验

公开构建前，检查当前提交、`package.json` 和锁文件的版本、`electron-builder.yml`、使用手册、更新说明和下载文件名。确认私有构建开关未启用。以下只生成并核对本机交付物，不上传。

```powershell
$env:MERIDIAN_PRIVATE_BUILD = '0'
$env:CSC_IDENTITY_AUTO_DISCOVERY = 'false'
npm run build:win -- --publish never
npm run test:e2e -- --exe "dist/win-unpacked/Meridian.exe"
node e2e/brouter-delta-integrations.e2e.mjs "dist/win-unpacked/Meridian.exe"
node e2e/brouter-process-lifecycle.e2e.mjs "dist/win-unpacked/Meridian.exe"
node scripts/verify-windows-release.mjs
```

[验包脚本](../scripts/verify-windows-release.mjs)要求已跟踪文件没有未提交改动，读取当前提交生成源码压缩包，检查编译内容、公开构建的空 Key、Java、算路核心和两个可执行文件解包后的逐文件一致性。默认交付目录为 `dist/release-<版本>`，已存在时请给脚本传入构建目录和新的交付目录名，保留旧包以供比对。目录版必须连同相邻资源一起运行。

**v1.2.0 留档。** 12 月 16 日发布记录列出类型检查通过、785 项单测、151 项路线审计、32 项 Java 原生 HTTP 回归、6 组打包版桌面测试。安装版完成解包核对，便携版做过启动验证。没有据此推断安装版在所有 Windows 设备都完成覆盖测试。桌面触屏历史记录中包含模拟触摸，仍需实体二合一设备复验。

交接时对本机 `dist/release-1.2.0/SHA256SUMS.txt` 中的 6 个目标重新计算摘要，全部相符。该目录共 10 个文件，另 4 个是总清单及三份单独的摘要文件。原验证报告记录安装包、便携包各匹配 191 个文件，算路核心匹配 116 个文件，源码 ZIP 含 286 个文件，未内置个人高德 Key。另核对 GitHub 发布附件的元数据，便携版、安装版和源码包的 SHA-256 与下表一致。这里记录的是旧发布附件的核对结果。修复后主线的本地构建与测试见开头的验证表。

| 正式文件 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `Meridian-1.2.0-Portable.exe` | 141,891,426 | `5d215ff7f4a11803b1eecdea1c485d40a0f675c6f872980bdfa90cfca1317aeb` |
| `Meridian-Setup-1.2.0.exe` | 155,116,717 | `3878a59c816fc44989f2b7eb6d5954dc6d9ed0430b359850c53eda0022f61684` |
| `Meridian-1.2.0-Source.zip` | 1,870,744 | `d4d3db18004768cb755cf63d391ea319e667fcc960b7ced57c1169b397f24573` |

## 8. 建议的继续顺序

以下为接手建议，未约定新版本号或发布时间。

1. **保全本地差异。** 在原开发目录用 `git status --short --untracked-files=all`、`git diff --stat` 和 `git check-ignore -v MeridianAndroid/README.md` 确认范围。分开留存旧 Android 交付、新手机源码、互通规范、桌面补丁与测试。另行私下保存必要签名材料，清除公开文档中的绝对路径和私人截图。保留第三方许可与构建来源。
2. **先解决互通中的数据保留问题。** 将第六节的多备选、分支副本失败、只读恢复与零外发测试加到两端。以多次往返后仍能恢复原件为准，添加文件关联、二维码或工作流之前先固定交换样本和预期差异。
3. **再统一算法回归。** 手机当前保留的桌面对照样本来自 v1.1.0。补 v1.2.0 候选顺序反转、缺高程、峰谷结算和普通步行道限制样本。相同路网、同一组输入逐项比较结果，单列端侧策略差异和引擎差异。
4. **按实际反馈再优化性能。** 分别记录冷启动、瓦片命中、缺图、策略切回、拖动预览、后台复核及长途导出。标注前后台窗口、实际服务或模拟服务、缓存冷热和测量起止。先查哪个环节慢，避免一次网络下载缓慢就重写算路或渲染层。
5. **最后做分发验收。** 桌面核实配置继承、断网算路、进程回收和真实码表读回。手机核实实体 ARM64 设备、签名延续、旧草稿升级、严格离线和同网段往返。每次发布把源提交、构建摘要、验收环境、遗留缺陷和回退方式写在一起。同号重打包时要明确旧文件与新摘要的对应关系。

**接手完成的最低判断依据**是能从固定源码复现桌面版，解释一条长途路线为什么选这条路、为何绕行、哪些高度可信，证明原草稿和足迹可以恢复，并能清楚区分正式版、手机开发版和主线互通实现。后续维护以对应版本的源码和测试为准，旧分析继续用作反例与设计背景。
