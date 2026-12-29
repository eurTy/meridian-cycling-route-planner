# Meridian Android 0.4.0 技术验证与模拟器深度测试报告

**报告日期**：2026-12-26  
**基线**：`beta/v1.2.0-beta.1` / `v1.2.0-beta.1` / `11c7d05`  
**范围**：Android 四页导航、电脑 ↔ 手机路线互传、手机端本地算路、离线模式、骑行记录导入、长路线压力样本、双主题界面、原生地图符号渲染与性能检查。  
**交付状态**　本地复验完成。圆标与提示气泡的视觉缺陷已修复，平移性能未达标。Beta.2 暂停，未推送或改动 Release，Windows 安装包保持原样。

## 1. 结论摘要

本次复核重点为离线与在线标记、样式切换、控件避让和真实平移。电脑互传、路线计算、GPX/FIT 导出与导入压力测试沿用上次记录。本次新增四项地图单测，复跑了完整自动化检查。

关键结论如下：

- Android 单元测试 **26 个测试类，205 项通过，0 失败，0 跳过**。
- Windows 桌面端 `npm run typecheck` 通过，Vitest **63 个文件，810 项通过**。
- `:brouter-core:verifyCore`、`:app:testDebugUnitTest`、`:app:assembleRelease`、`:app:lintVitalRelease` 全部通过。
- Release APK 通过载荷检查，包含 119 个核心类、14 个补丁哈希、3 份 BRF 和 3 份共用样式，不包含随包 RD5。
- 两台 Android 16 API 36 模拟器分别复测 SwiftShader 和宿主 GPU。三轮宿主 GPU 地图实际呈现帧间隔 P50 为 34.53–48.56 ms，P95 为 50.08–62.97 ms。仍有卡顿，详见第 6 节。
- 发现的问题已修复，包括中文地名缺失、提示气泡遮挡工具按钮、异步同步覆盖手机新修改、冲突分支写回原路线、1.5 m 高程阈值误计入、已有本地路网仍等待在线请求，以及路线准备任务超时后卡在进行中。
- 模拟器网络转发不等同于实体手机无线网络测试，实体手机扫码、真实热点、实体码表接收和完整离线底图范围仍需后续真机验收。

### Phase A 复核与纠正

原模拟器在离线旧草稿中丢失起终点。即便图层可见且查询命中两个路点，屏幕也可能没有圆标。另一台模拟器还重现了两条提示各显示两次。下表首行修复前取自已移除远程 sprite、尚未启用兼容渲染的中间构建。

| 场景 | 修复前 | 修复后 |
| --- | --- | --- |
| 原模拟器的 218.89 km 旧草稿 | [只有线和地名](../../dist/mobile-ux/phaseAB-original-pre.png) | [起终点和比例尺](../../dist/mobile-ux/phaseAB-fixed-original.png) |
| 两条提示的四点路线 | [两条提示出现四次](../../dist/mobile-ux/phaseAB-old-cached.png) | [各显示一次](../../dist/mobile-ux/phaseAB-final-air.png) |
| 首屏离线通知 | [原首页](../../dist/mobile-ux/phaseA-home-final.png) | [避开标题和搜索](../../dist/mobile-ux/phaseAB-cold-home.png) |

- 旧包的[受限网络日志](../../dist/mobile-ux/phaseAB-old-504-log.txt)中底图和 sprite 均有 504。另一次旧包即使出现 504 也能显示圆标，说明仅凭状态码无法归因。离线组装现在移除远程 sprite、重建空的应用数据源，组装异常时也补齐原生路线图层。系统允许底图显示和路书允许联网分别判断。未准备或不在缓存覆盖范围的区域可能只有路线和标记。
- 在原 SwiftShader 模拟器上，单独去掉 sprite、关闭底图符号或请求额外重绘都没能恢复圆标。图层查询命中两个路点，画面仍为空，符合 [MapLibre 已记录的模拟器符号异常](https://github.com/maplibre/maplibre-native/issues/3648)。实际 OpenGL 渲染器名称含 SwiftShader 时，改由 MapLibre 原生 ImageSource 和 RasterLayer 显示同一图标。坐标锚定在地图上，平移由 GL 执行，缩放或旋转结束后再校正图标大小和方向。此时对应的符号数据源置空，避免重叠。
- 硬件路径在样式就绪时注册固定圆标，动态编号和提示图标先注册再提交数据。原生缺图回调只补回本样式的本地图标。原生气泡和离线名称层从样式组装开始即隐藏，Compose 仅在静止时绘制避让文字。既有的按下拖动海拔图操作不变。
- 首页离线提示改在底部居中。地图按比例尺和版权文字的实测高度留出空间，至少 34 dp。未出线时可直接撤销、改点、清空或重试，展开后可以直接管理路点。保持三枚顶部胶囊和「发给码表」单一主按钮。
- 在线底图仍受网络、初始化、网络暂停、严格离线与隐私配置读取结果控制。隔离导入默认只用本地数据。本次联网复测只在独立模拟器内对合成测试路书启用了联网。

## 2. 视觉与交互验收截图

本轮采用四页导航。下表同时列出地图内的编辑和无可用路线两种状态。截图在本地验收目录。

| 页面 | 浅色 | 深色 |
| --- | --- | --- |
| 主页 | [浅色](../../dist/mobile-ux/phaseAB-home-light.png) | [深色](../../dist/mobile-ux/phaseAB-home-dark.png) |
| 地图 | [浅色](../../dist/mobile-ux/phaseAB-cached-light.png) | [深色](../../dist/mobile-ux/phaseAB-map-dark.png) |
| 编辑 | [浅色](../../dist/mobile-ux/phaseAB-edit-light.png) | [深色](../../dist/mobile-ux/phaseAB-edit-dark.png) |
| 算路失败 | [浅色](../../dist/mobile-ux/phaseAB-failed-light.png) · [展开](../../dist/mobile-ux/phaseAB-failed-expanded.png) | [深色](../../dist/mobile-ux/phaseAB-failed-dark.png) |
| 记录 | [浅色](../../dist/mobile-ux/phaseAB-records-light.png) | [深色](../../dist/mobile-ux/phaseAB-records-dark.png) |
| 设置 | [浅色](../../dist/mobile-ux/phaseAB-prefs-light.png) | [深色](../../dist/mobile-ux/phaseAB-prefs2.png) |

逐张检查了可见控件裁切、灰色容器嵌套、主按钮数量、文字对比、旧入口文案和遮挡。上表为本轮界面复测图，覆盖 1080 × 2400 竖屏，其他字体缩放、横屏和异形屏仍需实机复核。缺图失败样本没有本地路网。

### 最终构建的路点和气泡

最终 ARM64 包在宿主 GPU 模拟器上使用 16.82 km 四点样本。分别核查了[飞行模式缓存底图](../../dist/mobile-ux/phaseAB-final-air.png)、[在线 OSM](../../dist/mobile-ux/phaseAB-final-online.png)和[切到高德 GCJ-02 底图](../../dist/mobile-ux/phaseAB-final-gcj.png)。三个画面均显示起、1、2、终及两个提示圆标，两条气泡各一次。另有[高德海拔游标 16.25 km](../../dist/mobile-ux/phaseAB-final-cursor.png)及[原模拟器游标](../../dist/mobile-ux/phaseAB-textures-cursor.png)的交互记录。

| 宿主 GPU · 飞行模式 | SwiftShader · 218.89 km |
| --- | --- |
| ![四个路点和两个提示](../../dist/mobile-ux/phaseAB-final-air.png) | ![长线上的起终点](../../dist/mobile-ux/phaseAB-fixed-original.png) |

[最终包样式切换日志](../../dist/mobile-ux/phaseAB-release-final-log.txt)和[原模拟器 504 及纹理数量](../../dist/mobile-ux/phaseAB-swift-final-log.txt)只记录图层、状态与计时。原模拟器使用同源 Debug 构建，独立模拟器使用 ARM64 Release 构建。


### 同步、离线与长路线证据（沿用前轮记录）

![断网状态](../../dist/mobile-ux/air-map.png)

![恢复联网](../../dist/mobile-ux/air-online.png)

![骑行记录预览](../../dist/mobile-ux/tcx-verified.png)

![长路线打开](../../dist/mobile-ux/long-open.png)

这些截图对应的完整 HTML 报告位于 [report.html](../../dist/mobile-ux/report.html)。

## 3. 本轮修复内容

### 3.1 电脑与手机路线互传

同步层现在以文档 ID、版本号、清单哈希和父版本哈希共同判断写入是否仍然有效。手机正在编辑时，过期的桌面推送不会覆盖当前编辑结果。发现同一文档存在冲突时，远端内容写入独立的 `conflict_` 分支，不会复活被删除的提示点或隐藏改道点。

处理规则如下：

1. 发送前读取本地版本快照。
2. 写入事务中重新读取当前行并核对哈希、版本、删除状态和更新时间。
3. 不匹配时终止本次写入，保留用户当前内容。
4. 相同内容在重连时只补回同步确认，不重复下载和覆盖文件。
5. `isolated` 与 `conflict` 路线不进入普通同步清单。
6. 桌面删除保持单向语义，不反向删除手机本地内容。

以下示意代码概括版本检查逻辑。

```kotlin
data class BookSnapshot(
    val hash: String?,
    val revision: Int,
    val deleted: Boolean,
    val updatedAt: Long
)

internal fun BookSnapshot.checkCurrent(row: MeridianDb.BookRow?) {
    val current = bookSnapshot(row)
    if (hash != current.hash ||
        revision != current.revision ||
        deleted != current.deleted ||
        (deleted && updatedAt != current.updatedAt)
    ) {
        throw BookChanged()
    }
}
```

`LibrarySync` 在应用拉取、远端删除、冲突保留和同步确认四条路径上都使用这套版本门禁。对应测试为 `LibrarySyncTest`、`RouteLibraryWriterTest` 和 `SyncProtocolTest`。

### 3.2 手机端路线算法与高程统计

手机端没有修改三份 BRF 和 `brouter-core` 的核心搜索逻辑，继续复用桌面同源权重。此次优化集中在输入、缓存和统计边界：

- 已有本地 RD5 覆盖时优先本地候选，不再先等待在线请求。
- 途经点、避让点、隐私策略和路网版本纳入候选缓存键。
- 同一会话内的策略切换优先复用已有候选，记录到的缓存切换耗时为 3–13 ms，代表候选比较与展示时间，不把它误报成完整 BRouter 求解耗时。
- 保持单段 250 km 限制、隐私区和严格离线门禁。
- 旧历史轨迹的爬升统计改为严格 `> 1.5 m` 的峰谷结算。
- 缺失高程、独立轨迹段和未知区间会断开累计，不把未知段虚构成零爬升。
- 同一坐标的 GPX、TCX 和 FIT 统计口径保持一致，FIT 仅在格式量化时产生极小数值差异。

以下伪代码仅说明滞回门槛。

```kotlin
private const val BAND = 1.5

// 只有严格超过滞回带才结算新的峰谷。
if (abs(elevation - pivot) > BAND) {
    // 未知高程或分段断点不跨段累计。
    elevationAnalysis.add(point)
}
```

本轮混合轨迹样本由旧统计 78.75 m 修正为 77.25 m。相同坐标的 GPX 和 TCX 均为 77.25 m，FIT 经过格式量化后为 77.20 m。全缺测样本显示 `—`，不显示伪造的零值。

### 3.3 地图标注与拖动性能

平移时原生地图负责路线、路点、提示点和海拔游标。静止后，气泡和补充地名避开圆标、比例尺、版权文字、工具栏和浮卡。路点本身始终跟随地理坐标，不为避让控件更改位置。

标注查询逻辑示意见下方。

```kotlin
LaunchedEffect(style, native.labelGeneration, native.cameraMoving, vm.mapVisible) {
    if (native.cameraMoving || !vm.mapVisible) return@LaunchedEffect
    // 相机稳定后再查询可见名称与提示点。
    val visible = map.queryRenderedFeatures(viewport, *names)
    // 依据工具栏、比例尺和浮卡矩形过滤重叠位置。
}
```

地图缩放低于 12 时使用约 2,000 个概览点，并保留分段、轮渡和重要边界。详细视图与导出仍使用完整点列。

实际图层分工摘自 `MapRenderer.kt`。原生层不接收气泡图片，即使重新切换样式，仍由同一处绘制避让文字。

```kotlin
    fun bindOverlay(style:Style) {
        for (name in listOf("pin-start", "pin-end", "pin-cursor")) atlas.register(style, name)
        for (id in listOf("cue-bubbles","offline-pin-text"))
            style.getLayer(id)?.setProperties(visibility(Property.NONE))
        for(id in listOf("cues-layer","pins-layer","cursor-layer"))
            style.getLayer(id)?.setProperties(visibility(Property.VISIBLE))
    }
```

### 3.4 任务超时与离线准备

模拟器发现离线准备失败后可能长时间保持“进行中”。修复后：

- 连接超时 8 秒、读取超时 12 秒、任务总超时 90 秒。
- 25 秒没有进度时启动看门狗，自动停止并降级为非阻塞提示。
- 新的 `prewarm` 请求会取消旧任务，不再静默返回造成永久卡住。
- 超过 2° 的超大范围不自动下载海量矢量底图。
- 重算、取消、窗口失焦和重新打开路线都会复位离线准备状态。

## 4. 互传与路线实测记录（前轮留档，本次未重跑跨设备同步）

### 4.1 电脑到手机

两台 API 36 x86_64 模拟器通过 ADB 反向转发连接 Windows 同步服务，启用配对、TLS 固定和 WebSocket。三份路线分别核验 11、7、2 个版本，共 20 份版本记录通过桌面读取、文件摘要、清单摘要和父版本核验。

赣江样本最终内容为：

- 3 个正式点
- 1 个隐藏改道点
- 2 个提示点
- 2 条备选线
- 15,380.55 m
- 累计爬升 83 m
- 累计下降 73 m

### 4.2 手机到电脑

通过系统文件选择器分别导入两份不同时间的 TCX。每份约 16.82 km，电脑临时 GeoPackage 最终保留 2 条记录和 2 段轨迹。重复导入第一份时由手机端拦截，未新增重复记录。

### 4.3 离线与重启

第二台模拟器进入飞行模式后仍可完成本地改线，实测一次离线改线耗时 1,268 ms。强制重启后路线仍显示待同步。恢复联网后桌面收到新版本，待同步卡自动收起。

### 4.4 GPX、FIT 和长路线

混合只读路线保存到手机后，GPX 和 FIT 均为 313 个点，其中 202 个点带高程。最大坐标差为 `0.000000042°`，FIT CRC 通过，并包含 5 条课程提示。

218.89 km 长路线压力样本导入、显示和 GPX 再导出成功，12,001 个点全部保留，经纬度逐点差为 `0`。

对应检查脚本输出保存在 [export-check.txt](../../dist/mobile-ux/export-check.txt)，原始数据和导出文件保存在 [dist/mobile-ux](../../dist/mobile-ux/)。

## 5. 自动化测试与构建

### Android

| 项目 | 结果 |
| --- | --- |
| `:brouter-core:verifyCore` | 通过 |
| `:app:testDebugUnitTest` | 26 类，205 通过，0 失败，0 跳过 |
| `:app:assembleRelease` | 通过 |
| `:app:lintVitalRelease` | 通过 |
| `node android/tools/check-apks.cjs` | 通过 |
| 新增/拆分文件行数 | 均不超过 600 行 |
| `brouter-core` 与三份 BRF | 未修改 |
| `usesCleartextTraffic` | 仍为 `false` |

[各类单测计数](../../dist/mobile-ux/phaseAB-tests-final.json)取自本次 Gradle 测试结果 XML。另附[构建日志](../../dist/mobile-ux/phaseAB-gate-final.txt)、[桌面类型检查](../../dist/mobile-ux/phaseAB-desktop-types.txt)及[桌面单测](../../dist/mobile-ux/phaseAB-desktop-tests.txt)。

### Windows 桌面端

| 项目 | 结果 |
| --- | --- |
| `npm run typecheck` | 通过 |
| Vitest | 63 文件，810 项通过 |
| 桌面构建资源 | 已复核，版本 1.2.0，默认名称为「新建骑行路线」 |

## 6. 性能数据

### 6.1 前轮启动与内存数据

下表是前轮记录。本次平移复测的设备、方法和结果见 6.2。

| 指标 | 实测 |
| --- | --- |
| 宿主 GPU 冷启动 | 1,352 / 2,089 / 1,299 ms，中位 1,352 ms |
| 软件渲染冷启动 | 3,822 ms，一次性覆盖安装样本 |
| 点击路线到目标图层出现 | 586 ms，含后台读取 131 ms |
| 主页切回地图 | 141 / 194 / 198 ms，中位 194 ms |
| 首轮本地求解 | 3,437–5,611 ms，取决于缓存与样本 |
| 已缓存候选切换 | 3–13 ms，仅计候选计算和展示 |
| 连续平移后 TOTAL PSS | 170,689 KiB，约 166.7 MiB |
| 软件渲染长线打开导出面板 | 181,744 KiB，约 177.5 MiB |
| 内存目标 | 小于 350 MB，已满足 |

### 6.2 重新验证六次平移

**平移性能未通过。** 旧记录只有 22 个界面帧，不能证明地图实际移动。旧的 74/76 超时帧记录也没有可比的地图呈现时间。放弃用这两组数字宣称优化比例。原模拟器仍报告 GPU 4950 ms 桶，不能凭此推断地图完全停住。

新样本使用 Android 16 API 36，1080 × 2400，420 dpi，60 Hz，x86_64 模拟器运行 ARM64 包。宿主 GPU 为 RTX 3060 Laptop，飞行模式下使用已缓存的 OSM 底图。每轮注入六个不同方向的 760 ms 手势。计时轮仅在窗口外截图，另跑独立的逐次截图轮。

- **位移验证**　[起始图](../../dist/mobile-ux/phaseAB-FinalPan-0.png) → [第 1 次](../../dist/mobile-ux/phaseAB-FinalPan-1.png) → [第 2 次](../../dist/mobile-ux/phaseAB-FinalPan-2.png) → [第 3 次](../../dist/mobile-ux/phaseAB-FinalPan-3.png) → [第 4 次](../../dist/mobile-ux/phaseAB-FinalPan-4.png) → [第 5 次](../../dist/mobile-ux/phaseAB-FinalPan-5.png) → [第 6 次](../../dist/mobile-ux/phaseAB-FinalPan-6.png)。共识别 28/28 个圆标。起点每次位移约 88、109、106、81、101、72 px，四个圆标每次位移分量最大差 1 px。[逐点坐标](../../dist/mobile-ux/phaseAB-FinalPan-0-movement.json)可以复算。静帧能确认移动和停稳后的相对位置，无法证明手势中每帧都无拖影。
- **界面窗口**　重置后采集 `dumpsys gfxinfo framestats`，不把 Compose 窗口帧数当作地图帧数。三轮各 12 帧，Android 当前统计均为 12/12 卡顿，旧口径分别是 1/12、0/12、1/12。
- **地图画面**　对 MapLibre 独立 SurfaceView 的 BLAST 图层每约 840 ms 读取一次 `SurfaceFlinger --latency`，取第二列有效呈现时间，剔除开始前的记录和重复值，用设备 uptime 限定六次手势窗口。相邻呈现时间差取中位数与第 95 百分位（向上取整）。该指标包括显示调度和输入节奏，无法直接归因于单个线程。

| 场景 | 手势窗口 | 界面帧 P50 / P95 | 地图呈现帧数 | 地图间隔 P50 / P95 | 间隔 >25 ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Release 1](../../dist/mobile-ux/phaseAB-F1-summary.txt) | 4.73 s | 17 / 34 ms | 121 | 34.53 / 50.08 ms | 120/120 |
| [Release 2](../../dist/mobile-ux/phaseAB-F2-summary.txt) | 4.75 s | 17 / 19 ms | 104 | 48.56 / 62.97 ms | 103/103 |
| [Release 3](../../dist/mobile-ux/phaseAB-F3-summary.txt) | 4.70 s | 17 / 48 ms | 112 | 36.25 / 53.00 ms | 111/111 |
| [SwiftShader Debug 长线](../../dist/mobile-ux/phaseAB-Swift-summary.txt) | 4.86 s | 129 / 150 ms | 119 | 33.90 / 71.65 ms | 97/118 |

目标为 P50 ≤16 ms、P95 ≤25 ms。三个 Release 窗口均未同时满足。原模拟器另用 12,001 点、218.89 km 草稿验证[平移前](../../dist/mobile-ux/phaseAB-Swift-0.png)与[平移后](../../dist/mobile-ux/phaseAB-Swift-6.png)，界面帧仅 11 个，两个口径均为 11/11 卡顿。两种设备、包架构和路线负载不同，结果不宜直接比较，也不能外推到实体手机。

## 7. APK 与交付文件

| 文件 | 路径 | 大小 | SHA-256 |
| --- | --- | ---: | --- |
| Android ARM64 Release APK | [Meridian-Android-0.4.0-arm64-release.apk](../../dist/mobile-ux/delivery/Meridian-Android-0.4.0-arm64-release.apk) | 21,314,308 B | `c41630ca389a1dacb82adc37e74fd5f09e47442d506d641edecfc573e157860c` |
| Windows Setup | [Meridian-Setup-1.2.0.exe](../../dist/mobile-ux/delivery/Meridian-Setup-1.2.0.exe) | 155,350,121 B | `58f68851cf801e0173d243ff056d5dd40a725843a2d9d0e7e974c3bffdf09975` |
| Windows Portable | [Meridian-1.2.0-Portable.exe](../../dist/mobile-ux/delivery/Meridian-1.2.0-Portable.exe) | 142,077,363 B | `932e0efe9f2d202471c07be4fc740c80dd19d48d5499535d3e86456bda2fb1be` |
| 校验文件 | [SHA256SUMS.txt](../../dist/mobile-ux/delivery/SHA256SUMS.txt) | — | 见文件内容 |

本地 Release 构建沿用 Android Debug 测试证书，供验收留档。未使用正式发布证书。原有 Windows 校验值未变。

[本轮视觉复验证据包](../../dist/mobile-ux/Meridian-Android-0.4.0-visual-QA.zip)包含报告、变更日志、复测图片、四点样本、测试计数、采集脚本和原始时间。安装包单独存放。前轮的互传与导出记录仍保留在原验收目录。

## 8. 源码与日志索引

- [LibrarySync.kt](../../android/app/src/main/java/cn/meridian/pocket/LibrarySync.kt)：版本快照、事务校验、同步冲突隔离。
- [Planner.kt](../../android/app/src/main/java/cn/meridian/pocket/Planner.kt)：同步触发、过期请求防覆盖、本地候选优先。
- [Storage.kt](../../android/app/src/main/java/cn/meridian/pocket/Storage.kt)：Room 事务、同步清单、软删除和冲突分支。
- [RouteLibraryWriter.kt](../../android/app/src/main/java/cn/meridian/pocket/RouteLibraryWriter.kt)：路线版本写入、提示点和隐藏点保留。
- [TrackParser.kt](../../android/app/src/main/java/cn/meridian/pocket/TrackParser.kt)：流式 GPX/TCX 解析、缺失高程和长路线内存控制。
- [NativeMap.kt](../../android/app/src/main/java/cn/meridian/pocket/NativeMap.kt) 管理相机与地图生命周期。
- [MapStyleAssembly.kt](../../android/app/src/main/java/cn/meridian/pocket/MapStyleAssembly.kt) 处理离线样式和数据源还原。
- [MapRenderer.kt](../../android/app/src/main/java/cn/meridian/pocket/MapRenderer.kt) 注册路点、处理缺图并关闭重复文字层。
- [MapMarkerTextures.kt](../../android/app/src/main/java/cn/meridian/pocket/MapMarkerTextures.kt) 提供 SwiftShader 专用的 GL 纹理路径。
- [MapRenderTest.kt](../../android/app/src/test/java/cn/meridian/pocket/MapRenderTest.kt) 覆盖样式恢复、坐标、编号和渲染器选择。
- [MapLabels.kt](../../android/app/src/main/java/cn/meridian/pocket/MapLabels.kt)：中文地名读取、回退和控件矩形避让。
- [android-changelog.md](android-changelog.md) 记录了本次复验及先前交付。

## 9. 当前状态与下一步

本轮改动停留在本地待验收状态。当前分支仍为 `beta/v1.2.0-beta.1`，标签仍为 `v1.2.0-beta.1`，没有执行提交、推送或 Release 发布。APK 使用现有测试签名，Windows 包未签名。

当前阻断项是地图平移帧间隔。下一步需在同一设备、包、视口和路线下对照空底图、缓存矢量底图与完整叠加，结合帧时间线区分输入、渲染和模拟器呈现开销。复测时继续分开记录窗口和地图图层。

通过验收后，再根据用户指令进入实体设备扫码、同网互传、码表接收与真机拖动验证。

