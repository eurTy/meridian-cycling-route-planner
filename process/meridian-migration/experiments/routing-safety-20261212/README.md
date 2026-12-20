# 桥隧与路网缓存实验留存数据

[返回 2026 年 12 月 12 日复测报告](../../../../docs/test-plan/results/2026-12-12-routing-safety.md) · [迁移方法](../../README.md)

迁移时，原报告中的 12 处链接指向开发机 `dist/` 下的 11 个文件。这些原件已经缺失。下面的数据从当时保留下来的命令输出中按字段摘录，保留测量单位、用例名和请求次序，省略请求地址、凭据、精确位置、进程号与本机路径。这里没有重跑 2026 年 12 月 12 日的联网实验。

## 如何比较

| 场景 | 上一轮 | 本轮 |
| --- | --- | --- |
| 东海，开启高德复核 | 公网优先，6,445 米，15,959 毫秒 | 命中随包路网，5,903 米，3,356 毫秒 |
| 钟鼓山，开启高德复核 | 公网优先，2,011 米，1,763 毫秒 | 命中随包路网，3,447 米，823 毫秒 |
| 东海，禁用外网 | 6,445 米，222 毫秒 | 5,903 米，258 毫秒 |
| 钟鼓山，禁用外网 | 2,011 米，73 毫秒 | 3,447 米，162 毫秒 |

两轮各含九组结果。两组 `amap-direct` 为单独请求的服务对照，不能直接当成已选主线。`elapsedMs` 表示整段请求的墙钟耗时，`totalMs` 是单个请求的耗时，`headersMs` 是等到响应头的时间。并发请求的时间不能相加替代整段耗时。空字段表示当时的摘录未包含该值。各轮测试的网络、进程热身与缓存状态不同，只适合解释当次现象。

### 历史文件对照表

| 旧出处 | 当前可检查的内容 |
| --- | --- |
| `brouter-live-retest/tunnel-live-raw.json` | [上一轮九组结果](baseline.json)，保留主线距离、顶点数、洞内采样偏移和可见的复核结果 |
| `brouter-live-retest/tunnel-live.stdout.log` | [上一轮 41 次请求](baseline-requests.csv)，按用例和发起次序记录 |
| `routing-safety-cache/tunnel-live-raw.json` | [缓存优先九组结果](cache-first.json)，含主线、服务对照、缺图回退与重算 |
| `routing-safety-cache/tunnel-live.stdout.log` | [本轮 12 次请求](request-timings.csv)，台州首次 403 为注入结果，后续路网下载返回 200 |
| `routing-safety-cache/first-run-with-berlin.json` | [柏林失败记录](berlin-probe.json)，两次策略上传成功，算路请求返回 400，下载瓦片后本地仍未连通 |
| `routing-safety-cache/windows-cache.jsonl` | [Windows 占用与回收摘要](windows-cache.json)，含 LRU 前后字节数、延迟回收量及两次持锁时间。完整文件哈希未留存 |
| `routing-safety-cache/routing-core.patch` 与 `iteration.patch` | [补丁规模](validation.json)，保留校验时的文件数和字节数。两个补丁的正文均缺失 |
| `routing-safety-cache/vitest.json` 与 `route-audit.json` | [测试通过数](validation.json)，分别为 291 和 152。逐用例报告已缺失 |
| `routing-safety-cache/provider-integration.json` | 原始集成日志缺失，见[当时验收结论](../../../../docs/test-plan/results/2026-12-12-routing-safety.md#验收和审查) |

### 可复核的细节

- 在上一轮请求表中过滤 `donghai/public-first-with-amap`，可见 3 次策略上传、19 次 BRouter 请求和 3 次高德请求。本轮 `donghai/cache-first-with-amap` 只留下 3 次高德请求。
- `locked-lru-deferred` 到 `locked-lru-completed` 的占用量由 463,593,672 字节降到 450,887,680 字节，差值等于 `E120_N25.rd5` 的 12,705,992 字节。该实验与普通 LRU 限额实验分开计量。
- 旧坐标与详细轨迹没有收录。若需验证当前版本的缓存行为，可从[Windows 文件占用测试](../../../../e2e/brouter-cache-eviction.e2e.mjs)和[单元测试](../../../../src/tests/brouter-tiles.test.ts)查看现有断言，运行前先阅读[开发说明](../../../../docs/development.zh-CN.md)。
