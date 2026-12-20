# Meridian · 子午线　Android 0.4.0 开发版

[跨端互通](../docs/interop/semantics.md) · [开发与验证历史](../docs/interop/android-changelog.md) · [迁移和试验资料](../process/meridian-migration/README.md)

Android Studio 可单独打开本目录。完整测试还需仓库根目录的 `docs/interop/fixtures/`。可选择起终点和多个途经点，比较路线、用准星改道，并把当前路线交给系统保存或分享。默认联网时优先使用在线 BRouter。想全程在本机规划，可以先开启飞行模式，再进应用打开「严格离线」。启动和规划无需账号或设备定位权限。

## 安装与首次使用

1. 选择支持 `arm64-v8a` 的 Android 8.0（API 26）及以上测试设备。按下文构建后安装 `app/build/outputs/apk/release/app-release.apk`，第一次可在独立模拟器测试。源码仓库没有附带已签名的正式安装包。
2. 包名为 `cn.meridian.pocket`，versionCode 为 4。未提供 `MERIDIAN_KEYSTORE_PATH` 时 release 构建回落到调试签名。换机后默认签名可能不同，先从原手机导出路书并核对签名兼容性，不要直接卸载旧应用。
3. 新安装从空白规划开始，覆盖安装会尝试恢复本机草稿。旧内置示例按标题及点列识别并清空，同标题同点列的改动应先导出。空白规划允许联网时尝试从 `ipwho.is` 获取大致位置，失败时回落上海。左上角状态胶囊打开「算路与隐私」。需要从首次启动就禁止联网时，请先开启飞行模式并关闭 Wi-Fi，再启用「严格离线」并保存。
4. 使用高德时，手动填入自己的高德 Web 服务 Key，点「保存设置」。留空可保留已有配置，点「移除已存 Key」并保存可清除。备用节点填写自有 HTTPS BRouter 根地址，需支持自定义脚本。面板会给出高德服务最近的成功时间或错误类别，日志不记录 Key。

## 试用路线

| 操作 | 预期结果 |
| --- | --- |
| 点路线名或右侧列表，选择新建。用搜索设置红谷滩区为起点、东湖区为终点 | 离线也能使用本地地标。也可以输入 WGS-84 的 `经度,纬度`，例如 `115.882,28.686` |
| 长按地图，点「插入途经点」 | 按已有路线上的投影顺序插入。还可替换起终点或从终点继续延伸 |
| 点底部当前策略 | 可选大路优先、最小爬坡和最近距离。策略可能在同一道路上收敛 |
| 点「改道」后平移地图，停在可骑道路上 | 绿色预览与旧线叠加，显示距离差、爬升差和两条海拔曲线。高程不完整时未知项留空，避免把缺失值当作 0 |
| 点「采用改道」，再改一次 | 正式重算后保留前一条主线作虚线备选。点绿色圆点可删除或转成正式途经点。隐藏改道点造成明显原路折返时自动清理 |
| 点虚线、差值牌或「换线」 | 备选成为主线。点「撤销」回退。进程内最多保留 20 次操作，重启时恢复最近草稿 |
| 横划海拔图，点右上角取景框，再点太阳或月亮 | 地图光标跟随海拔位置，取景框重新容纳路线，主题选择在重启后保留 |
| 点「导出」 | 保存 .meridian / GPX / FIT 或通过系统分享。文件名如 `赣江两岸-14.9km-1213.fit`，日期使用手机本地时间 |

FIT 为骑行 Course，按虚拟 5 m/s 构造时间轴。起点、正式途经点和终点写入基础路点提示。隐藏点影响轨迹但不单独播报。尚未接入逐路口导航。GPX 和 FIT 都使用 WGS-84，接收方会看到所选路线的坐标。通过 [FileProvider](https://developer.android.com/training/secure-file-sharing/setup-sharing) 分享时，仅为所选文件授予临时读取权限。

## 联网与隐私

- 在线优先覆盖已有瓦片的区域。BRouter 先尝试 `https://brouter.de/brouter`，再尝试配置的备用节点。自定义 BRF 按节点与脚本摘要复用。有可用本地路网时，上传脚本最多 4.5 秒，算路最多 3 秒。缺路网时两者各 10 秒。以上为单次请求上限。允许联网的冷启动后台预热脚本，脚本就绪后并行求解基准和策略候选。上传或算路失败都会尝试已配置的备用节点。一次正式求解最多 6 次在线路线请求。403、429 和超时会触发冷却。
- 第一步返回 BRouter 的 3D 主线。第二步并行补充高德骑行备选、桥隧走向比较和地名。高德骑行请求间隔至少 1050 ms。对缺乏证据的桥隧保留未知，走向相符也不能代替现场通行标识。只有连通的高德方案会作为可选 2D 轨迹，选择后不会填造海拔。国内有 Key 时高德网关负责 WGS-84 与 GCJ-02 转换，地图、算路模型和导出统一使用 WGS-84。
- 联网时 BRouter 会收到路点，高德在启用且适用时收到查询点。地名搜索和逆地理可使用 Photon。搜索词可能发送给地名服务。在线底图会向 OpenFreeMap 请求当前视野的基础矢量数据。
- 平移地图至目标中心，左上角打开设置，填入半径并点「以地图中心添加」，保存后生效。启用任一隐私区就会关闭外部底图。路径输入点含隐藏改道点、准星目标等命中隐私区时仅走本地。路线返回后再次按几何检查，限制后续外发。隐私配置读取异常时关闭联网，重新保存后恢复。严格离线模式在应用内停用联网算路、外部地图、在线搜索、复核和逆地理。
- 约 75 m 的位置桶用于 [Room](https://developer.android.com/training/data-storage/room) 地名缓存，最多保留 3000 条。当前规划和地名存放在应用本机数据库，草稿过大时优先保留主线及路点。Web 服务 Key 用 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 中的 AES 密钥加密，口令、隐私区及桌面端设置均不随安装包分发。
- 预览优先取投影前后各约 6 km 的局部路段，锚点在桥隧或未知高程处就向外延伸。本机预览派发最小间隔约 170 ms，缺图时可在允许联网的前提下改用约 350 ms 的在线预览。实际等待时间另含路网求解。确认后再正式重算。

## 走出测试区

1. 点左上角状态胶囊，选择「离线路网 → 管理」，按当前路线或地图视野列出 5° × 5° 路网，已缓存页可查看体积和移除文件。没有路网且在线失败时会显示缺失的文件名。路线靠近图块边缘或需要绕行时可能还需相邻图块。
2. 选择「下载」，等待校验安装完成。中途暂停可重新点下载，服务器支持续传且版本不变时会从断点继续。可在电脑从 [BRouter 官方目录](https://brouter.de/brouter/segments4/) 下载文件再传到手机，保留标准文件名，用「导入 .rd5」选择。应用检查文件名、标签版本、索引和数据完整性后才替换旧文件。缓存文件与手机上的下载原件独立。
3. 出发前联网浏览所需区域和缩放层级。MapLibre 结合 96 MiB HTTP 磁盘缓存保存看过的区域，缓存可能被淘汰。标准包保留南昌小范围底图，未预装任何路网。地图负责显示，`.rd5` 负责本地算路。即使没有背景地图，路网齐全时也可重算。
4. 在管理页点「重新算路」验证。要验证完全离线，请先开启飞行模式并关闭 Wi-Fi。关掉网络后，底图只能读取已有本地数据，路网管理器仍可导入文件。

## 交换路书

- 点「导出」保存或分享 `.meridian`。文件包含实际路线和点位，请只发给信任的接收人。成员的 SHA-256 摘要用于检测损坏，文件内容未加密，也不提供身份认证。包内不携带高德密钥、备用节点、隐私区或地图缓存。
- 在系统文件管理器选择用 Meridian 打开，或从应用内路点列表或算路设置选择「打开 .meridian 路书 → 导入」。聊天软件没有提供打开方式时，先保存到手机。确认前可以查看摘要，当前规划会留作本机副本。
- 导入按原轨迹恢复，保持本地隔离。如需在线算路，手动点设置中的「允许联网」，仍受严格离线和隐私区限制。离线修改前请备齐路网。可继续切线、改道、另存路书或导出 GPX / FIT。无法无损编辑的文件会标注只读，保留原件。与桌面交换前请查看 [v1 范围和示例](docs/desktop-v1.md)。

## 独立构建与核验

用 Android Studio 单独打开本目录。JDK 17、SDK 36、Gradle Wrapper 8.13、Android Gradle Plugin 8.13.2、Kotlin 2.1.21。首次构建需要下载依赖，之后可在本机依赖完整时加 `--offline`。

```powershell
.\gradlew.bat :brouter-core:verifyCore :app:testDebugUnitTest :app:assembleRelease
```

标准包默认不带 `.rd5`，开发时可加 `-PincludeDemo=true` 打入测试瓦片 `E115_N25.rd5`。产物在 `app/build/outputs/apk/release/app-release.apk`。构建使用本目录的资源和代码；跨端测试另需仓库的样例路书。独立源包不含本机测试证书，其他机器签出的 APK 可能无法覆盖这一份。

| 文件 | 实现与验证 |
| --- | --- |
| `:brouter-core` | BRouter 1.7.10 的 119 个核心类，保留 Windows 桥隧补丁。按 `upstream.json` 核验 JAR 和 14 个补丁类的摘要 |
| `RoutingCoordinator.kt`、`Planner.kt`、`Engine.kt` | 门禁、超时与回退、单线程调度、终止旧求解、回包版本检查 |
| `Domain.kt`、`Roads.kt`、`StructureProfile.kt` | 策略候选、本机路段属性、桥隧高程、折返识别和局部拼接 |
| `AmapGateway.kt`、`Storage.kt`、`MeridianDb.java` | 坐标、候选、走向比较、双层行政地名、加密配置和本机草稿 |
| `UI.kt`、`Theme.kt`、`MapOverlay.kt`、`RoutePanel.kt`、`RoutingSettings.kt`、`WaypointSheets.kt` | Compose 主屏、主题、预览与海拔、路点和设置 |
| `NativeMap.kt`、`Segments*.kt`、`RoadLibrary.kt` | MapLibre、地图视野、瓦片下载、离线校验和管理面板 |
| `Portable*.kt`、`BookDialogs.kt`、`RouteFiles.kt` | 路书读写、导入确认、GPX 和 FIT |
| `golden/windows-v1.1.0.json` | 从 Windows 版本提取的 4 组高程、12 组策略和 4 组折返样本。JVM 测试只读取此固定文件 |
| `tools/check-apks.cjs`、`tools/check-fit.mjs`、`tools/check-preview-colors.ps1` | 可选的本地审计。按交付目录结构放入 APK 和测试凭据，运行 Node 或 PowerShell 脚本。前两项分别需要 jszip 与桌面只读对照资源、Garmin FIT SDK。字色校验使用 1080 × 2400 模拟器截图 |
| `docs/meridian-v1.md`、`docs/desktop-v1.md`、`tools/check-books.cjs` | 交换规范、Windows 接口约定、样本摘要与版本链复核 |

地图数据 © OpenStreetMap contributors，遵守 ODbL。来源见 `app/src/main/assets/NOTICE.txt` 与 `BRouter-LICENSE.txt`。相关文档包括 [MapLibre Native Android](https://maplibre.org/maplibre-native/android/api/)、[高德逆地理编码](https://lbs.amap.com/api/webservice/guide/api/georegeo) 和 [Garmin FIT Course](https://developer.garmin.com/fit/file-types/course/)。
