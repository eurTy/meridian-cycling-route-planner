# Meridian 全局架构与产品规划（v1，2026-12-24）

> 适用基线：Desktop `1.2.0`（Vitest 799 绿）/ Android `0.4.0`（单测 131 绿）。
> 红线贯穿全文：不改 `brouter-core` 与 `.brf`；`usesCleartextTraffic="false"` 与 TLS 指纹固定不降级（只隐藏展示）；冷启动「IP 优先 → 上海兜底」；模拟器键鼠对齐 Windows；高德 GCJ-02 零偏移；零自建付费服务器。

---

## 交付物 1：产品减法与信息架构

### 1.1 职责边界（一句话裁决）

| 端 | 定位 | 允许做 | 不做 |
|---|---|---|---|
| Windows | 主规划工作台 + 足迹大本营 + **路网/底图中转仓** | 全量规划、风险审核、足迹台账（`.gpkg`）、RD5 缓存、给手机供片 | 不承担随行 |
| Android | 随行接收器 + 路上轻改 + 码表中转站 + 骑行记录收件箱 | 看进度、接回/跳过/插点、换策略、发码表、收历史骑行 | 不做复杂规划配置、不暴露工程参数 |

裁决依据：手机上的每个高级控件都会被“误触 + 看不懂”双重放大，复杂能力留桌面，手机只保留**路上 30 秒内能完成**的动作。

### 1.2 手机端页面树（最多 3 层）

```
L1 地图主页（唯一主屏）
├─ 顶部浮岛：[品牌 + 同步状态点] [搜索框]                     ← 夜间模式移入设置
├─ 右侧工具（≤3 个）：[随行定位] [图层] [全览]                  ← 缩放 +/- 与沉浸按钮仅在「桌面键鼠模式」显示
├─ 底部抽屉
│   ├─ Peek：路线摘要（里程 / 爬升 / 离线可用标识）｜骑行中→骑行仪
│   ├─ Half：策略三段 + 海拔图 + 主按钮【发给码表】+ 次按钮【撤销】【⋯更多】
│   └─ Expanded：途经点时间轴 + 提示点 + 注意事项（风险合并为一个列表）
└─ 浮层（非页面）：选点卡片 / 路线长按菜单 / 偏航胶囊 / 电脑推送提示条

L2 半屏面板（Sheet）
├─ 我的路线：列表（同步状态徽标）+ 顶部【导入】（GPX/FIT/路书统一入口）
├─ 发给码表：App 图标网格 + 「保存到手机」
├─ 骑行记录：收到的历史骑行列表（已同步到电脑 / 等待同步）
└─ 设置

L3 设置子页
├─ 连接电脑：设备卡片 / 扫码连接 / 解除连接
├─ 离线与存储：离线空间上限（512 MB / 1 GB / 2 GB）+ Wi-Fi 自动准备开关 + 清理
├─ 地图：底图选择、夜间模式、等高线
└─ 高级（默认折叠，普通用户不进）：手动指定电脑地址、隐私区、高德 Key、备用算路节点、桌面键鼠模式、导出诊断日志
```

### 1.3 控件处置清单

| 现有控件/入口 | 处置 | 去向 |
|---|---|---|
| 地图顶部常驻报错横幅 | **砍** | 改 3 s 轻提示；持续性问题只在状态点面板里 |
| 原始异常文本（`failed to connect…`、Java 栈） | **砍** | 映射文案词典；原文仅写诊断日志 |
| 证书指纹、IP/端口输入框 | **下沉** | 设置 › 高级 › 手动指定电脑地址（指纹完全不展示） |
| 右侧缩放 +/-、沉浸全图按钮 | **条件显示** | 仅桌面键鼠模式；触屏用捏合与单击空白切换沉浸 |
| 5 键编辑排（撤销/重做/返程/清空/手动） | **合并** | 保留【撤销】；其余进【⋯更多】 |
| 策略作用域「全程 \| 下一段」 | **下沉** | 长按时间轴中某段的策略胶囊 → 改本段 |
| 底栏「换线 / 改道 / 撤销」 | **砍** | 换线=点备选线；改道=拖路线；撤销已在 Half |
| 「示例」 | **砍** | — |
| 「本机副本」「打开路书」「导入 GPX」 | **合并** | 我的路线 ›【导入】 |
| 「缺少 E115_N25… 下载」条 | **砍** | 统一为「离线可用」状态（见 2.2） |
| 风险分组卡片（桥隧/待核/逆行/轮渡） | **合并** | Half 显示一个「注意 N 处」胶囊 → Expanded 列表 |
| 「设备联动」「我的路书」「离线路网」在设置并列 | **重组** | 按 L3 结构归类 |
| 桌面端「永久联动 / 临时互传」双 Tab | **合并** | 单一「连接手机」对话框；临时分享降为底部文字链「发给其他人」 |

### 1.4 文案与状态词典（大众骑友版）

**同步（状态点 + 面板标题，单一来源，见 2.1 状态机）**

| 内部状态 | 状态点 | 文案 | 可点动作 |
|---|---|---|---|
| `Unpaired` | 灰空心 | 未连接电脑 | 扫码连接 |
| `Searching` / `Connecting` | 灰实心呼吸 | 正在找电脑… | — |
| `Online` | 绿 | 已连上「{电脑名}」 | 立即同步 |
| `Syncing` | 绿呼吸 | 正在同步… | — |
| `Offline`（同网找不到） | 灰 | 电脑不在附近，回家后自动同步 | 重试 |
| `Offline`（无网络） | 灰 | 没有网络，改动已保存在手机 | — |
| `NeedsRepair`（401/指纹不符） | 橙 | 需要重新连接电脑 | 扫码重连 |
| 同步冲突 | 橙徽标（单条路线） | 两边都改过，已各存一份 | 选择保留哪份 |

**离线（单一心智）**

| 条件 | 文案 |
|---|---|
| 路网 + 走廊底图齐备 | ✓ 离线可用 |
| 准备中 | 正在准备离线… 62% |
| 计费网络且未齐备 | 连上 Wi-Fi 后自动准备离线 |
| 失败 | 离线准备未完成，在线时仍可正常使用 |
| 空间不足 | 离线空间已满，已清理最久未用的路线 |

**发给码表 / 历史骑行**

| 场景 | 文案 |
|---|---|
| 主按钮 | 发给码表 |
| 面板副标题 | 选择你的码表 App，或保存到手机 |
| 不支持直传的 App（Strava） | Strava 需在网页端导入路线，已为你保存 GPX |
| 收到骑行 | 已收到 1 条骑行记录 · 12.4 km |
| 重复 | 这条骑行已经导入过 |
| 同步结果 | 已同步到电脑足迹 / 回家后自动同步到电脑 |

**禁用词表**（UI 中出现即视为缺陷）：`.meridian`、`.rd5`、`RD5`、`WGS-84`、`GCJ-02`、`证书`、`指纹`、`SHA`、`重算`、`BRouter`、`IP`、`端口`、`token`、`mDNS`、`HTTP xxx`、`Exception`。替换：重算→更新路线；RD5→离线数据；路书→路线。

---

## 交付物 2：四大技术难题架构裁决

### 2.1 无感且打不死的局域网互联

**根因诊断**（直接对应实机 `:52697` vs `:65483`）：
1. 服务端每次启动随机端口，配对时写死的端口必然失效。
2. Electron portable 每次解压到 `%TEMP%` 随机目录 → **按程序路径的防火墙规则永远失效**；mDNS（UDP 5353）在公用网络配置文件下默认被拦。
3. 手机端 `syncConnected` / `syncError` 两个独立布尔由不同回调写入 → 状态自相矛盾。

**裁决**

| 维度 | 方案 |
|---|---|
| 端口 | 固定 TCP `48443`，冲突时顺延 `48444–48447`，选中值持久化；**生产环境禁止 `port: 0`** |
| 防火墙 | **按端口建规则**（与 exe 路径无关）：`TCP 48443-48447` + `UDP 48450`，`profile=private,domain`。NSIS 安装包安装时写入、卸载时删除；portable 首次开启连接时检测规则缺失 → 弹一次「允许手机连接」→ `Start-Process -Verb RunAs netsh …` 单次提权 |
| 主发布形态 | 桌面端主推 NSIS 安装包（固定路径），portable 作为备用 |
| 发现（并行，先到先用） | ① 上次成功地址 ② **UDP 主动探测**：手机向 `255.255.255.255:48450` 与子网定向广播发 `MRDN?v1`，桌面单播回 `{v,deviceId,port}` ③ NsdManager `_meridian-sync._tcp` ④ 设置里的手动地址 / Tailscale ⑤ **/24 扫描兜底**（仅 Wi-Fi、5 分钟最多一次、并发 32、连接超时 400 ms、端口 48443–48447） |
| 身份校验 | 所有候选一律经 pinned `GET /api/v1/status` 校验 `deviceId` + 指纹，**发现结果不可信，TLS 才可信** |
| 状态机 | 手机端单一 `StateFlow<LinkState>`，UI 只读派生；删除 `syncConnected`/`syncError` |
| 恢复 | 退避 `0,2,4,8,16,30,30…` s；以下事件立即重置为 0：网络可用回调、App 回前台、收到 UDP 回包；WS 心跳 20 s，45 s 无响应判死 |
| 省电 | App 退后台 60 s 后关闭 WS、停止发现；回前台立即恢复 |

```
            pair ok                       status ok          ws open
Unpaired ───────────► Searching ──cand──► Connecting ──────► Online ◄──┐
   ▲                     ▲  │                 │ fail            │ push/pull
   │ 401/指纹不符          │  └─none──► Offline(backoff)◄─────────┤ ws drop
NeedsRepair ◄────────────┴───────────────────┴─────────── 401 ──┘ Syncing
```

### 2.2 离线体验与内存/存储

**用户心智**：只有一个状态「离线可用」。没有勾选框。

**后台管线（OfflinePreparer，按路线触发）**

1. **精准选片**：Android 端 `requiredTiles()` 从 bbox 改为**线段穿越算法**（移植桌面 `brouterTileNames`），并附加 2 km 缓冲（改道余量），一条跨省线从 bbox 的 4–6 片降到 2–3 片。
2. **取片优先级**：已连电脑 → `GET https://电脑:48443/api/v1/tiles/{name}`（桌面直接流式回传本地 RD5 缓存，支持 `Range` 续传，局域网 30–80 MB/s）→ 电脑没有则电脑代下（桌面已有 `brouter-tiles.ts` 下载器）→ 最后才手机直连 `brouter.de`。
3. **走廊底图**：MapLibre Native `OfflineManager` + `OfflineGeometryRegionDefinition`（路线 1.5 km 缓冲多边形，z10–z15，当前在线底图样式）；高德/卫星不做离线，离线时自动回落到走廊矢量图。
4. **判定**：`离线可用 = 所需 RD5 全部校验通过 && 走廊区域 complete`；走廊失败不阻塞路网（降级文案“在线时仍可正常使用”）。
5. **触发**：路线定稿（同步接收/导入/规划完成）+ 非计费网络 + 未严格离线 + 不在隐私区；计费网络只按需补片。

**资源参数（默认值）**

| 项 | 值 |
|---|---|
| RD5 空间上限 | 1 GB（可选 512 MB / 2 GB），LRU，保护当前路线与“我的路线”前 3 条 |
| 走廊底图上限 | 300 MB，按路线 LRU |
| RD5 下载并发 | 1（局域网中转 2） |
| 底图瓦片并发 | 4 |
| 写盘 | 64 KB 缓冲流式写 `.part` → 校验 → 原子 rename（现状保留） |
| 存储余量保护 | 剩余空间 < 1.5×待下载量时不下载，提示空间不足 |
| 算路内存 | BRouter `RoutingContext.memoryclass` 设 64（参数而非内核改动）；单线程算路队列；每次求解结束 `Engine.close()` 释放 `NodesCache`；`withRoads` 读锁内不得持有 Bitmap/大对象 |

### 2.3 码表生态双向闭环

**导出（发给码表）**

| 坑 | 规避 |
|---|---|
| FIT 无标准 MIME | `type = application/vnd.ant.fit`；目标 App 不响应时自动退回 `application/octet-stream` |
| 中文/空格文件名导致部分 App 解析失败 | 文件名 `Meridian_yyyyMMdd_HHmm.fit`，路线名写入 FIT `course.name` / GPX `<name>` |
| 授权丢失 | `FileProvider` content URI + `ClipData` + `FLAG_GRANT_READ_URI_PERMISSION` |
| 系统分享列表太杂 | 自建面板：检测已安装包名（iGPSPORT `com.igpsport.globalapp`、Garmin Connect `com.garmin.android.apps.connectmobile`、迈金/行者等以 `queryIntentActivities` 结果为准）+ 「其他 App」系统 chooser + 「保存到手机」（MediaStore Downloads） |
| Strava 移动端不支持导入路线 | 不伪装支持：保存 GPX + 文案引导网页端导入 |
| 部分 App 只认 `<trk>` | GPX 1.1 导出 `<trk>` + `<wpt>`（提示点），不导出 `<rte>` |
| course point 上限 | FIT course_point 截断 ≤ 100（与桌面 80 条配额对齐） |
| Android 11+ 包可见性 | Manifest `<queries>` 声明上述包名 + `ACTION_SEND` intent |

**导入（历史骑行回流）**

- 入口：Intent filter（`VIEW`/`SEND`/`SEND_MULTIPLE`）接收 `application/vnd.ant.fit`、`application/gpx+xml`、`application/vnd.garmin.tcx+xml`、`application/octet-stream`、`*/*`（按扩展名二次判定）+ 我的路线 ›【导入】。
- 区分「路线」与「骑行」：有时间戳序列 → 骑行记录；无时间戳 → 路线。
- 解析：FIT 只解 `record`（lat/lon/alt/timestamp/distance）+ `session`；GPX/TCX 流式 XML（`XmlPullParser`，不建 DOM），单文件上限 50 MB。
- 去重键：`rawSha256`（同文件）+ 活动指纹 `startTime(秒) + 时长(±5 s) + 距离(±1%)`（同一骑行被不同 App 导出）。

**Room v2 → v3（显式 `MIGRATION_2_3`，禁止破坏性迁移）**

```
rides(
  id TEXT PK,               -- 活动指纹
  rawSha256 TEXT UNIQUE,
  startTimeMs INTEGER, durationS INTEGER, distanceM REAL, ascentM REAL NULL,
  sourceFormat TEXT,        -- fit|gpx|tcx
  sourceApp TEXT NULL,
  rawPath TEXT,             -- 原始文件，同步成功 30 天后删除
  previewPolyline TEXT,     -- polyline6，≤ 2000 点，用于列表缩略
  syncState TEXT,           -- pending|synced|failed
  importedAtMs INTEGER, deletedAtMs INTEGER NULL)
```

**桌面回传契约**

- `GET /api/v1/rides/index` → `[{id, rawSha256, deleted}]`
- `PUT /api/v1/rides/{id}`：body = 原始文件字节；headers `X-Meridian-Format`、`X-Meridian-Sha256`；桌面校验哈希 → 复用现有 `track-importer.ts` 写入 `.gpkg` 足迹台账 → 幂等（同 `rawSha256` 返回 200 + `duplicate:true`）
- 隐私区裁剪**只在桌面落库时执行**（单点规则），手机传原文件。
- 单向：手机 → 电脑。桌面删足迹不回删手机记录。

### 2.4 客户端防腐边界

**依赖方向（单向，违者不合并）**

```
UI (Compose screens)
  ↓
ViewModel 门面 (Planner = 状态聚合，≤ 400 行)
  ↓
Controllers：RouteSession · RoutingController · RideController · LinkManager · OfflinePreparer · RideInbox
  ↓
Domain（纯 Kotlin，零 android.* import）：Plan/Track/RouteProgressEngine/SyncProtocol/RidePlanMutations/FitCodec
  ↑ 实现接口
Adapters：Room DAO · OkHttp(SyncTransport) · LocationManager · MapLibre OfflineManager · FileProvider
```

| 文件 | 只负责 | 禁止 |
|---|---|---|
| `Planner.kt` | 聚合 Controller 状态为 Compose 可读字段、转发用户意图 | 网络、IO、算法、超过 400 行 |
| `RoutePanel.kt` → 拆为 `screens/` | 布局与交互 | 直接调用 Repository/Transport |
| `SyncClient.kt` | HTTPS/WS 传输与 pinned client | 状态判断、重试策略、UI 文案 |
| `SyncLink.kt`（新） | 发现编排 + 状态机 + 退避 | 解析路书、写库 |
| `device-sync.ts` → 拆为 `sync/server.ts`、`sync/discovery.ts`、`sync/pairing.ts`、`sync/tile-relay.ts`、`sync/rides.ts` | 各自单一职责 | renderer 依赖；跨模块直接读写 state 文件 |

护栏：CI 脚本统计 `*.kt` / `*.ts` 行数，单文件 > 600 行失败（现存超标文件列入白名单并随里程碑逐个移出）。

---

## 交付物 3：执行路线图（严格串行）

| 里程碑 | 核心目标 | 涉及模块 | 真机 DoD | 最易踩坑 |
|---|---|---|---|---|
| **M1 可靠互联** | 固定端口 + 多路发现 + 单一状态机 + 桌面单一「连接手机」 | `device-sync.ts`(拆分)、`ipc-handlers.ts`、`Modals.tsx`、NSIS 脚本、`SyncClient.kt`、新 `SyncLink.kt`、`SyncDiscovery.kt`、`SyncPairingSheet.kt` | 桌面重启 10 次，手机每次 ≤ 5 s 重连且端口不漂移；屏蔽 UDP 5353 后 ≤ 10 s 仍连上；飞行模式开关后 ≤ 5 s 恢复；全程 0 次矛盾状态；UI 0 个禁用词 | ① portable 路径随机导致程序规则失效——必须按端口建规则 ② Android 接收广播需 `MulticastLock`，否则部分机型丢包 |
| **M2 手机减法 + 发给码表** | 按 1.2/1.3 重构页面树与文案；发给码表面板 | `RoutePanel.kt` 拆 `screens/`、`MapOverlay.kt`、`RoutingSettings.kt`、新 `ExportSheet.kt`、Manifest `<queries>` | 一级界面控件数 ≤ 9；禁用词扫描 0 命中；iGPSPORT / Garmin Connect / 行者真机各导入 FIT+GPX 成功；Strava 走保存引导 | ① 拆分时破坏模拟器键鼠快捷键（铁律 2）——保留 `DesktopPointerAdapter` 绑定回归 ② 包可见性未声明导致检测不到已装 App |
| **M3 离线管线** | 桌面中转供片 + 精准选片 + 走廊底图 + 「离线可用」 | `sync/tile-relay.ts`、`Segments.kt`、`RoadLibrary.kt`、新 `OfflinePreparer.kt`、MapLibre OfflineManager | 跨省 200 km 路线：局域网备齐离线 ≤ 60 s；飞行模式下改线成功；内存峰值 < 350 MB（`dumpsys meminfo`）；空间上限生效 | ① OfflineRegion 在样式切换（高德↔OSM）时失效——走廊固定用 OSM 样式 URL ② 中转与直连同时写同一 `.part`——以文件锁 + 单队列串行 |
| **M4 历史骑行回流** | 接收 FIT/GPX/TCX、去重、Room v3、回传桌面足迹 | 新 `RideInbox.kt`、`FitCodec.kt`、`MeridianDb`(v3)、`sync/rides.ts`、`track-importer.ts` | 从 iGPSPORT/佳明分享 3 种格式均入库；同一骑行重复分享 0 重复；回家 Wi-Fi 下 ≤ 30 s 出现在电脑足迹；隐私区在桌面生效 | ① FIT 时间基准为 1989-12-31 UTC，遗漏偏移导致指纹失配 ② 大 TCX DOM 解析 OOM——必须 PullParser |

依赖说明：M3/M4 都依赖 M1 的稳定通道；M2 放在 M3 前，避免离线 UI 做完又被页面重构推翻。

---

## 交付物 4：M1「可靠互联」Agent 执行规格书

> 直接复制以下内容给执行 Agent。

```text
【任务】Meridian M1：可靠局域网互联（固定端口 + 多路发现 + 单一状态机 + 桌面单一入口）

【红线（任一违反即失败）】
- 不改 brouter-core、.brf；不改 AndroidManifest 的 usesCleartextTraffic="false"
- 所有手机→电脑请求必须经 SyncTls.buildPinnedClient（证书 SHA-256 固定），发现结果只作候选不作信任
- 不修改 .meridian v1 格式；不改 lan-transfer.ts 行为（仅移动其入口）
- 保持现有 Vitest 799 / Android 131 全绿；新增文件单文件 ≤ 600 行
- UI 不得出现：证书、指纹、SHA、IP、端口、token、mDNS、HTTP、Exception、failed

【A. 桌面端】
A1 拆分 src/main/io/device-sync.ts → src/main/io/sync/{server.ts,discovery.ts,pairing.ts,state.ts,index.ts}，
   index.ts 保留 getDeviceSyncManager 导出签名不变（ipc-handlers.ts 零改动或最小改动）。
A2 端口：常量 SYNC_PORTS = [48443,48444,48445,48446,48447]。启动时优先 state.json 中 lastPort，
   否则按序尝试；EADDRINUSE 才顺延；全部占用则报错并在 UI 显示「电脑端口被占用」。
   生产代码禁止 port: 0（测试通过 options.port 显式注入 0 允许）。选中端口写回 state.json。
A3 UDP 应答器（discovery.ts）：bind 0.0.0.0:48450（reuseAddr）。收到 ASCII "MRDN?v1" 时，
   仅对 isTrustedSyncRemote(源地址) 为真者单播回 JSON {"v":1,"deviceId":..,"port":..,"name":..}。
   不回复证书或 token。保留现有 mDNS 广播。
A4 防火墙：
   - electron-builder NSIS：build/installer.nsh 中 customInstall 执行
     netsh advfirewall firewall add rule name="Meridian Sync TCP" dir=in action=allow protocol=TCP localport=48443-48447 profile=private,domain
     netsh advfirewall firewall add rule name="Meridian Sync UDP" dir=in action=allow protocol=UDP localport=48450 profile=private,domain
     customUnInstall 删除同名规则。
   - 运行时 firewall.ts：`netsh advfirewall firewall show rule name="Meridian Sync TCP"` 检测；缺失时
     IPC 暴露 SYNC_FIREWALL_STATUS / SYNC_FIX_FIREWALL；修复走 PowerShell Start-Process -Verb RunAs 执行上述两条命令。
A5 /api/v1/status 响应新增 port、protocol:1；配对 URI 的 port 用 A2 选中端口。
A6 Modals.tsx 「phone-transfer」：删除双 Tab。
   - 无配对设备：标题「连接手机」，大二维码 + 一句话「用 Meridian 手机版扫一扫」+ 折叠「无法扫码？」(复制配对链接)。
   - 有配对设备：设备卡（名称 + 状态点 + 最近同步时间）+ 主按钮「发送当前路线」+ 次按钮「再连一台」+ 文字按钮「解除连接」。
   - 防火墙缺失时顶部一行提示「手机可能连不上这台电脑」+ 按钮「一键允许」。
   - 底部文字链「发给其他人（临时二维码）」→ 原 LanTransferManager 视图。
   - PlannerSidebar 底栏「手机」按钮文案改为「连接手机」。

【B. Android 端】
B1 新增 SyncLink.kt（纯状态机 + 编排，状态机部分零 android.* 依赖，放 LinkMachine 纯函数）：
   sealed interface LinkState {
     object Unpaired; object Searching; data class Connecting(val host:String,val port:Int)
     data class Online(val host:String,val port:Int,val sinceMs:Long); object Syncing
     data class Offline(val reason:OfflineReason,val nextRetryAtMs:Long)  // NO_NETWORK | NOT_FOUND
     object NeedsRepair }
   事件：Paired, Unpaired, CandidateFound(host,port), ProbeOk(host,port), ProbeFail, WsOpen, WsClosed,
         Unauthorized, NetworkAvailable, NetworkLost, Foreground, Background, SyncStart, SyncEnd, Tick(now)
   reduce(state, event, now): LinkState 为纯函数；退避序列 [0,2,4,8,16,30] 秒封顶 30；
   NetworkAvailable / Foreground / CandidateFound 将退避索引清零。Unauthorized → NeedsRepair 并清除 authToken。
B2 候选与探测（SyncLink 编排层）：并行启动 ①lastGood ②UDP 探测 ③NsdManager ④手动地址 ⑤hosts；
   5 s 内无成功且在 Wi-Fi → 启动 /24 扫描（排除本机，并发 32，connect 400 ms，端口 [已存 port] + 48443..48447，
   距上次扫描 < 5 min 则跳过）。每个候选 GET /api/v1/status（pinned，2.5 s），deviceId 必须等于已配对 deviceId，
   首个成功者胜出，取消其余。成功后持久化 lastGoodHost + port。
B3 UDP 探测：DatagramSocket(broadcast=true)，向 255.255.255.255:48450 及当前子网定向广播各发 "MRDN?v1"，
   接收 1.5 s；期间持有 WifiManager.MulticastLock。Manifest 新增 CHANGE_WIFI_MULTICAST_STATE（normal 权限）。
B4 SyncWebSocketClient：只连 LinkState.Online 给出的 host:port；删除 hostIdx 轮询；ping 20 s，45 s 无 pong 发 WsClosed。
B5 生命周期：ProcessLifecycleOwner ON_START→Foreground；ON_STOP 60 s 后→Background（关闭 WS、停止发现）。
   ConnectivityManager.NetworkCallback → NetworkAvailable/NetworkLost。
B6 Planner.kt：删除 syncConnected、syncError、discoveredHost 字段；新增只读 linkState: LinkState（由 SyncLink 提供）。
   所有 UI 改读 linkState，经 LinkCopy.kt 词典映射文案（见交付物 1.4）。原始异常仅 Log.w(TAG, ...)。
B7 SyncPairingSheet.kt：一级只显示设备卡 / 扫码按钮 / 解除连接；静态地址输入框移至「高级 › 手动指定电脑地址」；
   删除证书指纹文本。配对 URI 解析兼容旧端口字段。
B8 PairedDesktop 结构兼容：新增 lastGoodHost: String?、lastPort: Int?（AndroidKeyStore 加密存储格式向后兼容，缺字段取 null）。

【C. 测试断言】
桌面 Vitest（新增 src/tests/sync-link.test.ts 或扩展 device-sync.test.ts）：
 - 预占 48443 时服务选中 48444，且重启后 lastPort 复用 48444
 - UDP 应答器：可信来源收到 JSON 含 port；不可信来源（如 8.8.8.8 模拟）无回复；回复不含 cert/token
 - /api/v1/status 含 port 与 protocol:1
 - 生产配置路径下传 port 未定义时不会落到 0
Android 单测（新增 LinkMachineTest.kt）：
 - Unpaired --Paired--> Searching --ProbeOk--> Connecting --WsOpen--> Online
 - Online --WsClosed--> Offline(NOT_FOUND, now+0) ；连续失败 nextRetry 序列 = 0,2,4,8,16,30,30 秒
 - Offline --NetworkAvailable--> Searching 且退避清零
 - 任意状态 --Unauthorized--> NeedsRepair；NeedsRepair 只能经 Paired 离开
 - 不存在同时“在线+报错”的状态（类型层面保证：Online 不携带 error 字段）
 - 子网扫描候选生成：192.168.71.0/24 生成 253 个地址（排除 .0/.255/本机）
 - LinkCopy 全部文案不含禁用词（遍历断言）

【D. 真机验收（DoD）】
1 桌面连续重启 10 次：手机每次 ≤ 5 s 回到「已连上」，日志中端口恒为同一值
2 Windows 防火墙阻断 UDP 5353：≤ 10 s 仍连上（经 UDP 48450 或扫描）
3 手机飞行模式开→关：Wi-Fi 恢复后 ≤ 5 s 连上
4 电脑端解除连接：手机 ≤ 5 s 进入「需要重新连接电脑」，不再循环报错
5 手机任一界面截图禁用词扫描 0 命中
6 git diff 不含 brouter-core/、*.brf、usesCleartextTraffic 变更

【E. 交付物】改动文件清单、两端测试计数、上述 6 项验收记录、docs/interop/android-changelog.md 新条目
```
