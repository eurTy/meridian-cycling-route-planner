# Windows 接入 Meridian Android 0.3 的路书交换说明

本接口交换一个本地文件，无需共享账号、登录凭据、数据库或离线地图。Android 代码位于 `app/src/main/java/cn/meridian/pocket/Portable*.kt`。Windows 的 `.gpkg`、配置和路网目录保持原样。本次交付仅包含 Android 实现与桌面接入约定。字段定义以 [meridian-v1.md](meridian-v1.md) 为准。

## 建议的桌面调用边界

在 Windows 主进程提供两个独立的纯函数。文件选择、保存、冲突提示和安全复验由调用方处理。读取函数不自动重算、不触发搜索或网络请求，解析失败时不覆盖当前项目。

```ts
type Provenance = {
  documentId: string
  revision: number
  manifestHash: string
  parentManifestSha256: string | null
}
type OpenResult<T> = {
  route: T
  origin: Provenance
  readOnly: string | null
}
interface MeridianExchange<T> {
  read(bytes: Uint8Array): OpenResult<T>
  write(route: T, origin?: Provenance): Uint8Array
}
```

Android 对应调用为 `Portable.read(input)`、`Portable.write(board)` 和 `Portable.bounds(board)`。输入流生命周期由调用方管理。MIME 为 `application/vnd.meridian.route+zip`，后缀为 `.meridian`。承载工具可能把它标记为 ZIP 或普通二进制文件，应同时验证后缀与内部格式。

## 写出时的映射

| 桌面领域值 | v1 写法 |
| --- | --- |
| 路书名、正式途经点 | `route.name`、`waypoints`。经度在前，使用 WGS-84 度坐标。标签、行政地名仅用于展示 |
| 每段策略 | `legs[].mode` 为 `cycle-main`、`cycle-low-climb`、`cycle-shortest` 之一 |
| 拖线改道点 | `via` 中有序的 `{id,role:"bend",ll}` |
| 合并前保留的路点 | `via` 中的 `merged-stop`，逐一映射到 `mergedBreaks` 的实际轨迹点下标。不可用距离百分比或另一条轨迹的下标替代 |
| 选中路线与备选 | `selected` 为单个 ID，`alternatives` 为 ID 数组。每个引用对应 `tracks/{id}.json` |
| 高程和范围 | `positions` 保留所有点，第三个值是米或 JSON null。`parts` 按闭区间共享边界。未知坡度设 `gradeUnknown: true`，不能将缺测高程补零 |
| 来源与桥隧 | `source` 支持 `local-brouter`、`online-brouter`、`amap`、`ferry`、`direct`。可选 `structure` 支持 `bridge`、`tunnel`、`ferry`、`direct`，结构切换时拆分 part |
| 风险与提示 | 保留 `risks` 和 `audit`。导入方不能据此认定可骑。`cues[].track` 和零基 `index` 引用完整轨迹；重新规划后重投影，不能静默迁移至无关道路 |

Android 输出每个可见路点间一段。每条轨迹的 `positions`、`parts`、`risks`、`audit` 按规范独立写入，另以可选字段 `mode`、`via` 和 `mergedBreaks` 保留同段备选独有的策略与改道点。桌面应优先读取当前选中段的 `legs` 信息，在切换备选时再应用对应轨迹的扩展字段。缺省时继承本段策略与改道点，按目标几何重新匹配合并点。要表示备选没有改道点，显式写空数组。

Android 当前只有全局骑行策略，备选按各段相同序号组合，缺失段沿用主线。为了继续在手机上编辑，优先提供同策略、同来源、最多两条全程备选的路书。相邻段应共享完全相同的端点，手机端只容许不超过 2 m 的数值偏移；同一个接点高程矛盾时按未知处理。桥隧段与其余道路要保持真实几何。超 250 km 的路线需要由多个合法子段组成，单个未经分割的超限方案将被拒绝。合并点在手机内部作为受保护的正式点参与匹配，写出时还原对应切点。

## 文件完整性与版本

1. 使用 UTF-8 JSON，数值必须有限，ID 用 1–96 个英文字母、数字、下划线或短横线。先准备各成员字节，再用原始未压缩字节的长度与 SHA-256 小写十六进制值生成清单。清单不自列，预览图若存在必须声明。ZIP 使用普通 DEFLATE，每个成员都是普通文件，避免显式目录、链接、加密和 ZIP64。
2. 手机读入上限为压缩包 16 MiB、展开累计 32 MiB、单条目 8 MiB、清单 2 MiB、4096 个 ZIP 成员、全包 15 万个轨迹点。接收方还应检查 UTF-8、版本、坐标系、点序、路点引用、分段与部件覆盖、合并边界和提示下标。禁止将 ZIP 路径直接拼接到文件系统。摘要仅用于检查内容完整性。
3. 新路书生成 UUID，初始 `revision = 1`、`parentManifestSha256 = null`。编辑已导入的路书时保留文档 ID、版本加一，父摘要取上次收到的 `manifest.json` 原始字节的 SHA-256。不要重排或重序列化后再算父摘要。
4. 同 ID 同摘要可去重。同 ID 不同摘要、父摘要与现有版本不匹配时，保留两个副本，用户选定后再另存。先完整验证，在临时文件完成写入，再原子替换目标或提交指针。
5. 采用明确的序列化字段白名单。不得写入本机 Key、隐私区、地名缓存、日志、设备标识、绝对文件路径或瓦片。分享前向用户展示路线范围，提醒文件含真实位置。保存文件本身不授予通行许可。

## 兼容边界与联调

Android 对未知版本、损坏文件、非法范围和断裂路线报错，保留原件。含无法表达的多策略、混合来源、过多备选、手绘连接、避让区、未知安全属性或显式风险的文件按只读处理。需在原端保留完整文件，确认通行条件并收敛为手机支持的规划形式后再交换。

执行 `./gradlew :app:testDebugUnitTest --tests cn.meridian.pocket.PortableTest` 后，通过 `app/build/portable/river.meridian` 可拿到使用真实本地 BRouter 求解的南昌样本。Windows 导入应显示 3 个正式路点、1 个改道点、1 条原线备选和完整海拔。将备选切为主线后改道点应消失；恢复原线后应再次出现。再次导出后核对文档 ID 相同、revision 增一及父摘要正确。还应测试带 null 高程的高德轨迹、跨 250 km 合并分段、损坏条目、未知版本以及桌面和手机同时编辑的冲突场景。

## 用 Node 独立核对已知测试样本

在具备 `jszip` 的开发环境中运行以下 CommonJS 片段，参数为上述 `river.meridian` 路径。此示例仅校验开发时生成的可信样本；生产导入仍需执行前述成员、资源限额和数据约束检查。当前固定瓦片的预期结果为主线 313 点、1 个改道点，备选 233 点、0 个改道点，两条轨迹均无高程缺失。每次生成都会使用新的文档 ID。

```js
const fs = require("node:fs")
const assert = require("node:assert/strict")
const crypto = require("node:crypto")
const JSZip = require("jszip")

async function verify(file) {
  const archive = await JSZip.loadAsync(fs.readFileSync(file), { checkCRC32: true })
  const manifest = JSON.parse(await archive.file("manifest.json").async("string"))
  assert.equal(manifest.format, "meridian")
  assert.equal(manifest.version, 1)
  assert.equal(manifest.entries.length + 1, Object.keys(archive.files).length)
  const objects = new Map()
  for (const entry of manifest.entries) {
    const bytes = await archive.file(entry.path).async("nodebuffer")
    assert.equal(bytes.length, entry.bytes)
    assert.equal(crypto.createHash("sha256").update(bytes).digest("hex"), entry.sha256)
    objects.set(entry.path, JSON.parse(bytes))
  }
  const route = objects.get("route.json")
  assert.equal(route.waypoints.length, 3)
  for (const slot of [0, 1]) {
    const parts = route.legs.map(leg => {
      const id = slot === 0 ? leg.selected : leg.alternatives[0]
      return objects.get("tracks/" + id + ".json")
    })
    assert.deepEqual(parts[0].positions.at(-1), parts[1].positions[0])
    const line = parts[0].positions.concat(parts[1].positions.slice(1))
    const bends = parts.flatMap(part => part.via)
    assert.equal(line.length, slot === 0 ? 313 : 233)
    assert.equal(bends.length, slot === 0 ? 1 : 0)
    assert(line.every(point => Number.isFinite(point[2])))
    console.log({ slot, nodes: line.length, bends: bends.length })
  }
}

verify(process.argv[2]).catch(error => {
  console.error(error)
  process.exitCode = 1
})
```
