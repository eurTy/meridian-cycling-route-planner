# Android 路由核心的源码对应关系

Android 0.4.0 使用 [BRouter v1.7.10](https://github.com/abrensch/brouter/tree/v1.7.10)。[MIT 许可和署名](../../app/src/main/assets/BRouter-LICENSE.txt)适用于本目录内取自上游并修改的 Java 代码。[资源授权](../../app/src/main/assets/NOTICE.txt)列出了地图、路网和边界来源。Gradle Wrapper 8.13 的 [LICENSE](../../third-party/gradle/LICENSE) 和 [NOTICE](../../third-party/gradle/NOTICE) 独立存放。

[upstream.json](../upstream.json) 固定了桌面提交 `8f681a19bcab8a6463f8aefb1e23c0469323e75b`、核心 JAR 和 14 个修改类的摘要。上游发行包中 105 个类原样进入 Android JAR。其余 14 个类由本目录八个 Java 源文件编译而来。

- `BRouterStructureGrades.java` 来自上述桌面提交，比当前桌面分支早。该快照还没有后续排除 `bridge=no` 的逻辑。
- 另外七个文件由[桌面补丁脚本](../../../scripts/brouter-structure-patch.mjs)按 `upstreamSources` 中的七个 SHA-256 校对原始源文件后生成。源文件覆盖路由上下文、搜索、路径、节点缓存与压缩数据访问。
- 日常 Android 构建读取 `libs/brouter-1.7.10-meridian.jar`。本目录在编译源集之外，供复核和后续受控升级。Gradle 的 `verifyCore` 检查数量和类名，摘要复核由下方脚本执行。

从仓库根目录执行。第一条命令只需要 Python 3.9+，第二条还需要本地已有的上游 1.7.10 发行 ZIP 和 JDK 17。两条命令都不会联网。

```powershell
python android/tools/verify_inputs.py
python android/tools/verify_inputs.py --distribution dist/.brouter-assets/brouter-1.7.10.zip
```

第二条会先核对发行 ZIP 的 SHA-256，再从中提取 `brouter-1.7.10-ro.jar` 到临时目录，重编译八个文件并逐类核对。本次迁移采用 JDK 17.0.21.1，119 个类全部一致。

**复现编码的限制**　旧 Windows 构建以 JDK 17 默认的 GBK 读取 UTF-8 文件。核验脚本显式使用 `-encoding GBK` 复现原有二进制。改用 UTF-8 后，`RoutingEngine.java` 中解析坡度标签时的度号字面量对应不同字节码。历史核心可能处理不了带 ° 的坡度值。后续升级请单独增加带百分号、度号与纯数字的坡度测试，并更新 JAR、摘要和回归结果。直接用新版桌面产物执行 `tools/sync-inputs.cjs` 会覆盖当前引擎、路网、策略和摘要。
