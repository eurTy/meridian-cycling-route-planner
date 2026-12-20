# Meridian 换机开发与实验复核

本次归档在桌面 `1.2.0` 对应提交 `204fc9b9` 上叠加未发版的局域网传书功能，并从本机移动工程收录 [Android 0.4.0 开发版](../../android/README.md)。换机请克隆含本文的整个仓库。旧版 Release 源码包缺少这些后续改动。源码、实验归档和个人路书分别管理，迁移个人数据请使用应用导出功能。

## 从新电脑启动

### Windows 桌面

准备 Windows x64、Node.js 20 以上、npm 和 JDK 17。先查 [开发步骤](../../docs/development.zh-CN.md)，在仓库根目录执行以下命令。首次安装需要网络，构建会下载 BRouter、固定源文件与两块路网并生成 Java 运行环境。

```powershell
npm ci
npm run typecheck
npm test
npm run build:brouter
npm run dev
```

- 需要构建桌面产物时运行 `npm run build`，如需 Windows 安装包再运行 `npm run build:win`。首次运行前暂时留空地图服务凭据。需要自有服务时在本机配置，切勿把密钥写入测试用例。
- 局域网入口见 [lan-transfer.ts](../../src/main/io/lan-transfer.ts)、[测试](../../src/tests/lan-transfer.test.ts)与[互通约定](../../docs/interop/semantics.md)。从桌面打开一份示例路书，选「手机互传」，选择同一可信私网的网卡。由系统相机扫码，在手机浏览器中下载后交给 Android 打开。手机另存修改版，再从同一页面上传，在电脑上确认导入。HTTP 会话默认 180 秒，传输不加密。请勿分享二维码或在公共网络中传输实际路书。扫码无响应时先排查虚拟网卡、访客网络隔离、会话过期和防火墙配置。
- 路书示例在 [docs/interop/fixtures](../../docs/interop/fixtures/)。复测时对照导入后的段数、候选线路、隐藏途经点、高程和父版本摘要，核实原件未被覆盖。

### Android

用 Android Studio 打开仓库内的 `android/`，安装 SDK 36 与 JDK 17。配置本机 `ANDROID_HOME` 或让 Android Studio 创建本地 `local.properties`。SDK 位置、签名材料与应用设置需要在各自设备上配置。Gradle Wrapper 为 8.13，Android Gradle Plugin 为 8.13.2，Kotlin 为 2.1.21。SDK 与依赖首次获取需要联网。下列第一行是可选的 Python 3.9+ 离线输入校验。

```powershell
python android/tools/verify_inputs.py
Push-Location android
.\gradlew.bat :brouter-core:verifyCore :app:testDebugUnitTest :app:assembleRelease
Pop-Location
```

- 输出为 `android/app/build/outputs/apk/release/app-release.apk`，标准目标是 ARM64，最低 API 26。没有配置专用签名时，release 使用本机调试证书。新电脑生成的证书可能与旧版不同。请先导出旧设备路书并确认签名兼容性。无需覆盖旧版时可构建 `:app:assembleDebug`，应用 ID 会增加 `.debug` 后缀。
- 标准 APK 不嵌入路网。要在演示设备上测试南昌离线规划，可给构建命令追加 `-PincludeDemo=true`。`android/app/src/main/assets/segments4/E115_N25.rd5` 约 24.3 MiB，JVM 测试也会使用它。保留仓库中的原始字节和文件层级，含 `docs/interop/fixtures/` 与 `android/golden/windows-v1.1.0.json`。
- [历史变更](../../docs/interop/android-changelog.md)解释启动、草稿与定位行为。[路由源码说明](../../android/brouter-core/source/README.md)记录 MIT 许可、核心构建与旧版字符编码差异。日常构建不应刷新固定输入。

## 移动端历史快照

需要定位回归时，可在本次迁移提交的干净检出中运行下列命令。请为每个版本选择尚不存在的输出目录。脚本使用 Python 标准库，不访问网络，也不修改当前工程。

```powershell
python process/meridian-migration/restore_android.py 0.3.0 ../Meridian-Android-030
```

| 版本 | 归档内容 | 当时的 JVM 用例 |
| --- | --- | ---: |
| [0.1.0](history/0.1.0/验证报告.md) | 47 文件，南昌离线演示、性能与 FIT/GPX 对照 | 7 |
| [0.2.0](history/0.2.0/验证报告.md) | 57 文件，界面、日夜模式、策略与导出对照 | 41 |
| [0.3.0](history/0.3.0/验证报告.md) | 75 文件，联网回退、离线路网、跨端交换和修订链 | 71 |
| [0.4.0](history/0.4.0/test/) | 直接使用当前 `android/`，含独立验证过的 JAR 和策略输入 | 79 |

[sources.json](history/sources.json) 保存三份老源码包中的文件名和 SHA-256。[overrides.zip](history/overrides.zip) 只存放 53 份不同的文本内容，共用文件从当前 `android/` 读取。迁移时三个版本均逐文件恢复并对照原始 ZIP 验证。未来开发变更共享文件后，如复原时提示摘要不符，请回到本次迁移提交另建副本。复原的是源码树，原始压缩包时间戳和压缩方式未复刻。[交付件清单](history/artifacts.json) 标识旧源码、证据包与 APK 的原始大小和摘要。换机签名或工具链变化会改变新 APK 的摘要。

在已运行 `npm ci` 的仓库根目录，可独立验证 0.3.0 实验生成的路书与骑行课程。第一条核验 CRC、成员摘要和修订关系，第二条用 Garmin SDK 解码并与 GPX 比对。

```powershell
node android/tools/check-books.cjs process/meridian-migration/history/0.3.0/test
node android/tools/check-fit.mjs process/meridian-migration/history/0.3.0/test/edited
```

## 实验资料

历史脚本按当时的工作目录和依赖编写。复跑时按记录的提交建立独立副本，把所需子目录放回该副本的 `dist/` 下。先检查脚本的输入、依赖、联网行为和输出位置，保留归档中的原始结果不变。历史补丁之间有重叠，请先核对基线，避免重复应用到当前版本。

| 目的 | 入口与边界 |
| --- | --- |
| 复核桥隧选线与缓存 | [2026 年 12 月 12 日实测报告](../../docs/test-plan/results/2026-12-12-routing-safety.md)及[两轮计时与文件回收摘要](experiments/routing-safety-20261212/README.md)。原始补丁与完整运行日志已缺失。|
| 评审移动端原型 | [概念包](experiments/meridian-android/Meridian-Android-Concept.zip) 含可离线打开的设计方案、样机和 JVM 样例。[lab](experiments/meridian-android/lab/) 保留设计、绘制、数据与 20 个 OpenFreeMap 公开样例瓦片。`pack.cjs` 需要先补齐概念包中的说明、实验输出及预览图。|
| 复查高程、坡度和等高线 | [坡度报告与补丁](experiments/terrain-review-20261214/review.md)、[庐山样区说明](experiments/terrain-lushan-20261214/review.md)及[桌面试用报告](experiments/meridian-trial-20261214/试用与实测.md)。庐山样区需保留同目录所有资源，再在支持 WebGL 2 的浏览器中打开 `index.html`。|
| 分析桌面 1.1.5 | [用户体验分析](../../docs/analysis/Meridian-v1.1.5-用户体验深度分析.md)、[复核说明](experiments/analysis-v1.1.5/复核说明.md)、[策略对照](experiments/analysis-v1.1.5/strategies.csv)与同目录 `evidence/`、`probes/`。|
| 比较优化前后 | [桌面优化记录](experiments/opt-audit/meridian-optimizations.md)附策略分组 CSV、配对测量、增量补丁及测试脚本。[首轮评估](experiments/.opt-1216/assessment.zh-CN.md)和[复审修复](experiments/.opt-1216/recheck/verification.zh-CN.md)说明 1.1.6 的两轮差异。地图修订指标见 [delta.json](experiments/.patch-116-map/delta.json)。|
| 复查桌面交付件 | [1.2.0 打包校验](experiments/release-1.2.0/Meridian-1.2.0-verification.json)与[旧摘要](experiments/release-1.2.0/SHA256SUMS.txt)对应旧发行版，未包含本次新增互传改动。|

地图及路网含 © OpenStreetMap contributors 数据，遵守 [ODbL](https://www.openstreetmap.org/copyright)。公开样例瓦片来自 [OpenFreeMap](https://openfreemap.org/) 与 [OpenMapTiles](https://openmaptiles.org/)。庐山样例的 [MapLibre 许可证](experiments/terrain-lushan-20261214/MapLibre-LICENSE.txt)、[地形来源](https://registry.opendata.aws/terrain-tiles/)和[数据署名](https://github.com/tilezen/joerd/blob/master/docs/attribution.md)随样区保留。独立地形探针的 356 个旧 DEM 下载缓存仅记录[相对文件名及摘要](experiments/.terrain-real/fixtures.json)。文件名中的数字为缩放级别、列、行，可据此核对 Terrarium 格式的输入。`fetch-global.cjs` 仅覆盖全球抽样组。缺少历史地形切片时，可先使用合成等高线探针。

## 迁移核验范围

本次在隔离工作副本复用了本机依赖。桌面 Node 与 Web 类型检查通过，Vitest 59 个文件共 795 条用例通过，含局域网回环和路书交换。Android 离线核心检查与 79 条 JVM 用例通过，使用隔离测试签名完成了 release 构建。路书修订链及 FIT 读回复核通过。移交前另对照固定的上游包重编译了 14 个补丁类，并核对其余 105 个类。尚需在新电脑核验首次依赖下载、真实手机扫码与旧签名覆盖安装。

公开归档没有包含开发机的地图密钥、签名私钥、用户路书与数据库、浏览器及构建缓存、原始设备日志、个人工作区截图和可重新构建的安装程序。历史报告中保留原文件名以便核对。历史样例均用于软件回归，使用前请另行核实实际道路与通行条件。
