# Meridian 五套界面的体验评审

**评审问题**　同一条路线、同一组数据，骑手换个界面后，能更快做出哪一个决定？

适用于桌面规划和 Android 随行。以下是设计依据与复测脚本。竞品依据为公开操作说明与配图，未登录第三方账户。Meridian 观察来自改版前的项目源码与本地模拟器实拍。下文的验收目标须用新版逐项验证。

## 先看骑手的任务

| 界面 | 最先回答的问题 | 第一眼应看到 | 主动收起的内容 | 能识别这套布局的挑战任务 |
| --- | --- | --- | --- | --- |
| 山野地图 · atlas | 眼前这段路怎么走？ | 连续的真实路网、路线走向和最近路点 | 逐段统计和低频设置 | 横屏改道，辨认下一个转弯，再恢复全线。地图不能因工具展开而失去当前路口 |
| 分段行程 · roadbook | 这个补给点排在第几段？ | 有序路点、当前段及相邻段 | 全程分析和传输选项 | 在环线回程插入一站，定位它，撤销一次，确认前后两个路点仍在原位 |
| 爬坡分析 · summit | 最费力的一段在哪里？ | 起伏、距离、爬升数据和所选区间 | 常驻设备管理与大段路点详情 | 沿剖面找最高点，在地图看对应道路，再检查附近一段缺失高程的表现 |
| 离线远行 · expedition | 断网后能看地图、能改线吗？ | 现有覆盖、未完成项和下一步 | 普通浏览时的详细性能指标 | 只有路网时识别缺图，准备、暂停、继续，离线重开后平移并改线 |
| 跨端接力 · relay | 电脑改的路线到哪台设备了？ | 路线身份、来源、设备与传输结果 | 与交接无关的编辑工具 | 识别同名路书的新旧副本，检查手机接收结果，打开 FIT 或 GPX 交接，再取消返回 |

五套分别改变主要信息的位置、默认展开的内容和最短操作路径。未选中的功能仍应可达。切换布局不应重置路线、悄悄重算、联网或改变通行偏好。把五套界面转为灰度，隐藏方案名，再看能否凭首屏和首个动作分清五种用途。

## 从成熟产品取什么

### 山野地图

[Organic Maps 的操作说明](https://organicmaps.app/faq/map/how-to-create-a-route/)把地名搜索、收藏和地图选点收束到对同一地点的操作。[官方配图](https://organicmaps.app/)和 [F-Droid 的 Android 截图](https://f-droid.org/packages/app.organicmaps/)可以对照搜索、地图和底部路线摘要的关系。Meridian 可以让地图点选与搜索结果共用一个「设起点、插入、延伸」操作层。不要为看全线、进入全屏各放一个相同的四角图标。未获得定位信息时也不要显示虚构的当前位置。

### 分段行程

[komoot 桌面规划](https://support.komoot.com/hc/en-us/articles/10194270667034-Plan-routes-on-the-website)区分地图插点和列表补点，[Android 路线规划](https://support.komoot.com/hc/en-us/articles/11223871075738-New-Route-Planner-on-Android)提供路点列表重排。[设计师的图解案例](https://www.charliemcculloch.com/case-studies/komoot)记录了一个值得复测的歧义，离家很近的补给点，骑手可能只想在回程经过。案例里的插点方案处于原型阶段，不能当作已上线功能。

Meridian 可在列表中显示插入位置，在地图上预览将改变的两段。对已有长途路书，正式途经点、隐藏改道点和接道位置要分得清。若接道偏移很大，让用户能定位并重新选择，不能只把图钉移到线上掩盖偏差。

### 爬坡分析

[Ride with GPS 的路线与剖面图示](https://ridewithgps.com/route-planner)把道路与地形放在同一任务里。[手机操作图解](https://support.ridewithgps.com/hc/en-us/articles/4415456909339-Mobile-Route-Planner)展示了拉起剖面、沿图拖动，以及移动地图对准目标再确认改线的过程。Meridian 应沿用桌面「悬停只读数、按住才联动地图」的习惯。手机应区分在抽屉把手上纵向展开、在剖面上横向读数和在地图里移动准星。手指松开或操作取消后都应停止跟随。

### 离线远行

[komoot 离线说明](https://support.komoot.com/hc/en-us/articles/10356476920986-Download-routes-and-maps-for-offline-use)区分单条路线与区域覆盖，并建议断网重开验证。[Strava 离线说明](https://support.strava.com/en-us/articles/17699138-how-do-i-use-strava-offline)明确区分网页端保存和手机端下载。[Strava 的路线选择与保存配图](https://stories.strava.com/articles/find-new-routes-near-you)可用于比较路线列表、创建和行前查看分别需要哪些信息。

Meridian 的底图和路网可分别缺失。页面应直接说清「有图能看」「有路网能算」「当前全程已准备」的区别。手机不应把电脑传来的轨迹或一屏已绘出的街道当作全线离线就绪。公共底图达到批次上限时显示可主动继续的操作。

### 跨端接力

[Garmin Connect 官方操作](https://support.garmin.com/en-US/?faq=C4mcn2I4cGAL7vkq3qTCMA)区分选中目标设备、发出传输请求及后续设备同步。[GPX 导入及设备发送图解](https://marcushellberg.com/fenix-6-navigation-how-to-load-a-gpx-file/)可帮助识别第三方 App 接手前后的边界，旧版菜单位置不作为当前规范。

Meridian 应把「保存到手机」「交给其他 App 打开」「传到已连接的电脑」分开。没有设备回执时，不宣称码表已经收到。无匹配 App 时保留文件保存入口。导入、分享取消、连接中断均应回到原路线。

## 改版前最容易误读的位置

以下图片文件在工作区的 `dist/mobile-ux/offline-fix/`，仅作为本地验收记录。源码链接指向负责相应行为的入口。

| 观察样本 | 风险 | 复核位置 |
| --- | --- | --- |
| `acceptance-prefix-small.png` | 正在规划第 3/4 段时，272.09 km 同时出现在标题和指标行。需要标明这是上次结果，避免用户把它当成新线 | [路线摘要](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawer.kt) · [指标](../../android/app/src/main/java/cn/meridian/pocket/screens/RouteDrawerParts.kt) |
| `acceptance-choice-small.png` | 顶部「注意 36 处」与「0 处陡坡」可以同时成立。前者统计未忽略的风险，后者只数陡坡。两项应各有清楚的名称和查看路径 | [地图状态与工具](../../android/app/src/main/java/cn/meridian/pocket/screens/MapTabScreen.kt) · [桌面风险与接道](../../src/renderer/src/components/PlannerSidebar.tsx) |
| `acceptance-edit-small.png`、`acceptance-portrait-small.png` | 横屏绘制需要更多横向地图，竖屏仍需底部导航。额外的加减缩放与全图入口只出现在桌面输入模式，需分开测 | [编辑工具](../../android/app/src/main/java/cn/meridian/pocket/screens/DrawingToolbar.kt) · [导航](../../android/app/src/main/java/cn/meridian/pocket/screens/Navigation.kt) |
| `gate2-map-data-small.png`、`acceptance-550-small.png` | 前一条路线两项已校验，另一条路线当前视野有底图但仍待 Wi-Fi。切换时要说明准备范围随路线变化 | [离线详情](../../android/app/src/main/java/cn/meridian/pocket/OfflineDetails.kt) · [底图检测](../../android/app/src/main/java/cn/meridian/pocket/MapOverlay.kt) |
| `acceptance-550-small.png` | 「发给码表」打开系统交接流程。统计、分享与已连接设备是三个不同的状态 | [手机交接](../../android/app/src/main/java/cn/meridian/pocket/screens/ExportSheet.kt) · [记录与待同步](../../android/app/src/main/java/cn/meridian/pocket/screens/RidesSheet.kt) |

## 每套都要走一遍的复测

使用同一路书、视野、字体倍率和缓存状态作横向比较。建议用上海经平湖、嘉兴、杭州至绍兴的五站样本，再补一个环线和一个未完成的导入草稿。不要用单一静态截图替代实际操作。

| 编号 | 操作 | 通过条件 |
| --- | --- | --- |
| 01 | 空库启动，搜索地点，在地图放起终点 | 可区分新建、导入、继续上次。搜索收起后没有残留遮罩，路点编号可辨认 |
| 02 | 打开五站路书，改一个路点，等后台比较 | 有旧线时能识别上次结果与本轮进度。不会自行换线，无法把临时前缀导出为成品 |
| 03 | 切三策略再切回，换界面方案，再撤销一次 | 路线、偏好与方案各自独立。相同输入复用已有结果，撤销回退点位编辑 |
| 04 | 放大环线，拖线或用准星改道，再取消一次 | 调整区间可辨认，取消回原线。原路折返与无法接通的提示各有对应动作 |
| 05 | 打开风险、查看坡度、移开指针或中断手势 | 能区分全风险与陡坡、区间均坡与峰值、缺失和真实零值。松手后地图停止跟随 |
| 06 | 有路网无底图、仅缓存当前视野、沿线双项就绪三种状态分别关网重开 | 有图时能看道路与地名，缺图时提示原因和下一步。未授权的导入路线不能为补图自动联网 |
| 07 | 下载中暂停、退到后台、重入，另测无 Wi-Fi 和下一批 | 已验证的数量保留，等待、暂停和中断原因可辨，进度依据实际资源或字节数 |
| 08 | 同名路线双端交接，取消一次，再测没有目标 App 的情况 | 能识别来源与正确路线，取消无数据损失，保留本机保存路径，无假成功 |
| 09 | 手机竖屏和横屏分别编辑，再开系统大字体，桌面缩放至 125% 与 150% | 竖屏底部导航可用，横屏绘制收起。窄屏能触达确认、取消和恢复。比例尺、标签、地图署名与路点互不遮住 |
| 10 | 浅色地形图、深色图面及明暗交界处，用键盘或辅助功能完成选择并退出 | 选中、焦点、错误和进度不单靠颜色。关闭弹层后回到原入口。减弱动态效果时也能理解状态变化 |

触控评审按 [Android 无障碍建议](https://developer.android.com/guide/topics/ui/accessibility/apps)检查常用按钮的实际有效区域，目标至少 48 × 48 dp。可缩小绘制图标，需同时检查相邻热区是否重叠。正文对比度以 [WCAG 2.2 文字对比](https://www.w3.org/WAI/WCAG22/Understanding/contrast-minimum.html)为依据，普通文字目标至少 4.5∶1，大字至少 3∶1。透明悬浮层应在实际叠加地图后的明暗样本上复核。

每个场景记录设备、方案、截图、操作次数、是否需要返回重试和结果。先排除误导完成、丢路线、误联网、遮挡关键操作的方案，再比较各自擅长任务的用时与操作成本。没有采集的结果标为待测。
