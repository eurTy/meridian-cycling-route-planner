# .meridian v1 路书交换规范

Android 0.3.0 已实现 v1 读写。桌面端适配范围、兼容性边界与对照样本见 [Windows 接入说明](desktop-v1.md)。首要目标是离线打开后保留用户已经选中的走向和编辑意图。打开文件本身不触发重算。

## 容器

扩展名为 `.meridian`，容器为 ZIP，名称采用 UTF-8，JSON 采用 UTF-8 无 BOM。建议 MIME 类型为 `application/vnd.meridian.route+zip`。解压根目录包含以下内容。

| 条目 | 格式与含义 |
| --- | --- |
| manifest.json | 必选，标识格式、文档、修订和条目完整性 |
| route.json | 必选，路点、分段、约束、骑行策略、选中路径、路点提示 |
| tracks/{id}.json | 必选，每条几何一个 JSON，ZIP DEFLATE 压缩，避免再次压缩 |
| preview.webp | 可选，仅用于本地预览，不作为几何依据 |

### manifest.json

```json
{
  "format": "meridian",
  "version": 1,
  "documentId": "078aabf7-aba2-4464-aa6d-f84e470cd402",
  "revision": 1,
  "parentManifestSha256": null,
  "crs": "EPSG:4326",
  "positionOrder": "lon,lat,eleM",
  "createdBy": "Meridian/0.2",
  "entries": [
    {"path":"route.json","bytes":1234,"sha256":"<64 lowercase hex>"},
    {"path":"tracks/t1.json","bytes":2345,"sha256":"<64 lowercase hex>"}
  ]
}
```

长度和摘要均按**解压后的原始字节**计算。示例的摘要与长度是占位值。manifest 自身不列入 entries，父版本摘要指上一次导入的 manifest 原始字节。此校验仅检查内容一致性。文档 ID 不变且父版本不同的副本按分支并列保存，用户决定取舍，不静默覆盖。

### route.json

```json
{
  "name":"赣江两岸",
  "waypoints":[
    {"id":"a","ll":[115.84,28.654],"label":"赣江南大道","region":"南昌 · 红谷滩区"},
    {"id":"b","ll":[115.8983,28.685],"label":"八一大道","region":"南昌 · 东湖区"}
  ],
  "avoid":[],
  "legs":[
    {"id":"ab","from":"a","to":"b","mode":"cycle-main",
     "via":[{"id":"p1","role":"bend","ll":[115.8647,28.696]}],
     "selected":"t1","alternatives":[],"mergedBreaks":[]}
  ],
  "cues":[{"id":"w1","kind":"water","track":"t1","index":1,"text":"补水"}]
}
```

- 经纬度数值单位为度，经度在 [-180,180]，纬度在 [-90,90]。保存 WGS-84。显示切换 GCJ-02 只发生在提供方适配层。地名只作显示，不能用地名替代坐标。
- waypoints 为用户可见且必须到达的有序点。相邻点只关联一个同方向 leg。引用必须存在，ID 在其命名空间内唯一。
- mode 首期支持 `cycle-main`、`cycle-low-climb`、`cycle-shortest`。via 按沿路线次序，`bend` 可被调整或清除，`merged-stop` 是合并保留点，不能按折返尖刺删除。avoid 条目含 id、ll、radiusM。cues 绑定轨迹索引，坐标随轨迹变动后要重新匹配。
- selected 必须存在，alternatives 可保存原线以供恢复。mergedBreaks 是选中路径上的索引，严格递增且不含首尾。与 merged-stop 一一对应。切换几何时按目标路径重新验证切点，缺失时回退为只读待拆分。不能套用另一条几何的索引。
- 每次独立骑行求解限 250 km。已完成的同策略长段合并后可以超出此值，但必须依据可信边界逐段重算实际距离，验证接续、顺序和总长。截取显示用简化线不能成为导出或校验依据。

### tracks/t1.json

```json
{
  "id":"t1",
  "positions":[[115.84,28.654,18.25],[115.8647,28.696,null],[115.8983,28.685,27]],
  "parts":[{"first":0,"last":2,"source":"local-brouter","profile":"cycling-main-road","gradeUnknown":true}],
  "risks":[],
  "audit":"partial"
}
```

此处三个坐标只演示编码。正式写入必须逐点保留完整路线，严禁把端点或路点列表当作真实道路。高程以米为单位，缺测为 null。parts 用闭区间，相邻范围共享一个端点，覆盖全部边。gradeUnknown 标记未知坡度，已知顶点高程可以保留。source 必须区分本地、在线、高德、实际渡线与手绘连接。risks 保留明确禁行、禁携车轮渡等证据所在范围。audit 为 complete、partial 或 unknown。导入外来文件不授予通行许可，导航导出前按本机规则复验。里程、爬升和坡度从完整几何重新统计，历史统计仅作参考。

## 读取与验证顺序

1. 拒绝越级目录、绝对路径、反斜线、符号链接、重复路径、加密 ZIP 和未声明成员。建议第一版限制最多 4,096 个成员，清单不超过 2 MiB，流式解压累计不超过 256 MiB。超出时明确提示，保留原件。
2. 检查格式版本、摘要、引用、数值有限性、点序、索引、分段连续性和未知高程。遇到未知主版本拒绝写回，遇到无法理解的策略或安全字段只读预览。
3. 通过后先写临时文件，再提交项目版本指针，失败回滚。断网打开不得自动改变选线。未解算的编辑状态只能作为草稿，不伪造连线。
4. 不写入高德 Key、隐私区定义、搜索历史、请求日志、个人绝对路径、离线瓦片或设备标识。路线本身含位置，分享前展示范围。可分享裁剪后的 GPX 副本。
5. 验收覆盖跨端往返三次、2D 缺高程、跨 250 km 合并、回退原线、损坏条目、未知版本及双端编辑冲突。
