# Meridian · 子午线骑行路线规划 · 换机接续

[项目首页](../README.md) · [项目交接](PROJECT_HANDOVER.md) · [加密原件恢复](https://github.com/eurTy/meridian-cycling-route-planner/tree/migration/encrypted-20261220)

Windows 已发布版为 [v1.2.0](https://github.com/eurTy/meridian-cycling-route-planner/releases/tag/v1.2.0)。当前 `main` 还包括局域网传输改动与 Android 0.4.0 开发版。它们分别有各自的构建入口。此前的[交接记录](PROJECT_HANDOVER.md)保留了需求演进和取舍，最新工程位置见下表。

## 第一次打开

| 目标 | 入口 | 第一项检查 |
| --- | --- | --- |
| Windows 桌面开发 | [开发与测试](../docs/development.zh-CN.md)、[使用手册](../docs/guide.zh-CN.md) | 在仓库根目录装依赖，先跑类型检查、测试，再启动开发版 |
| Android 开发 | [安卓安装与示例](../android/README.md)、[路由核心](../android/brouter-core/) | 用 Android Studio 打开 `android/`，保留上级目录的互通试例 |
| 互传路书 | [互通规则](../docs/interop/semantics.md)、[测试文件](../docs/interop/fixtures/) | 先在隔离网络中核对路线、途经点、海拔与导出内容 |
| 追溯旧版本 | [迁移与实验说明](meridian-migration/README.md)、[安卓变更史](../docs/interop/android-changelog.md) | 从独立目录恢复 0.1–0.3，保留 0.4.0 主工作区 |

在 Windows 上按开发说明准备 Node.js 20 或更新版本、npm 和 JDK 17。首次安装需要访问依赖仓库。下列 PowerShell 命令从新目录开始。

```powershell
git clone --single-branch --branch main https://github.com/eurTy/meridian-cycling-route-planner.git
Set-Location meridian-cycling-route-planner
npm ci
npm run typecheck
npm test
npm run build:brouter
npm run dev
```

关闭桌面开发进程后，在同一仓库根目录继续安卓检查。设置 `ANDROID_HOME`，按安卓说明安装 SDK。当前版本需使用仓库附带的路由核心、样本和署名文件。

```powershell
Set-Location android
.\gradlew.bat --no-daemon :brouter-core:verifyCore :app:testDebugUnitTest :app:assembleRelease
```

## 配置与数据

恢复工程时在仓库外查看旧配置，按当前机器更新路径和服务地址。在无独立签名配置时，Android 的发行构建使用调试签名。原设备覆盖安装前先导出路书、核验证书。桌面地图、下载缓存、应用内历史和手机草稿需使用应用提供的导出功能单独核对。不要把个人轨迹、服务密钥或本机环境文件提交到公开仓库。

## 验证范围

桌面端两个 TypeScript 工程通过类型检查，59 个测试文件的 795 项用例通过。安卓 0.4.0 的 79 项单元测试和路由核心检查通过。旧三版源码逐文件复核。上述结果没有覆盖全新操作系统的依赖安装、真实手机间的传输和长距离户外实测。

## 原件恢复

使用新目录单独克隆加密分支。按该分支的 `README.md` 和线下保存的恢复工具操作。解压目标应在 Git 仓库外，密钥单独保管。日常构建不需要恢复全部原件。
