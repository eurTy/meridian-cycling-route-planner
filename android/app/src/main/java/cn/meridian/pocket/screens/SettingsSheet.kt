package cn.meridian.pocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** L3 Settings hierarchy crafted with single-CTA restraint, 16dp alignment, and zero jargon. */
@Composable
internal fun SettingsTabScreen(vm: Planner, native: NativeMap, selectLayout: (WorkspaceLayout) -> Unit) {
    val layout = LocalWorkspace.current
    val offline=vm.policy.strict
    var keyDraft by remember { mutableStateOf("") }
    var backup by remember(vm.policy.backup) { mutableStateOf(vm.policy.backup) }
    var removeKey by remember { mutableStateOf(false) }
    var zones by remember(vm.policy.zones) { mutableStateOf(vm.policy.zones.orEmpty()) }
    var radius by remember { mutableStateOf("1000") }
    var error by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val c = Skin.current
    val g = Glass.current
    val muted = c.muted
    val haptics = LocalHapticFeedback.current

    val roadBytes = vm.library.usageBytes
    val mapBytes = vm.offlinePreparer.cachedMapBytes
    val totalUsedBytes = roadBytes + mapBytes
    val limitBytes = vm.library.limitMiB.toLong() * 1024L * 1024L
    val usageRatio by animateFloatAsState(
        targetValue = storageFraction(roadBytes, limitBytes),
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "storageRatio"
    )


    val scroll=rememberScrollState()
    var offlineY by remember { mutableIntStateOf(-1) }
    var staticAddr by remember(vm.pairedDesktop?.staticHost){ mutableStateOf(vm.pairedDesktop?.staticHost.orEmpty()) }
    var mapMenu by remember { mutableStateOf(false) }
    var xyz by remember { mutableStateOf(vm.customTileUrl) }
    var heatUrl by remember { mutableStateOf(vm.heatmapTileUrl) }
    LaunchedEffect(offlineY,vm.storageRequested) {
        if(vm.storageRequested && offlineY>=0) {
            scroll.scrollTo(offlineY)
            vm.storageRequested=false
        }
    }
    Column(Modifier.fillMaxSize().background(c.panel).verticalScroll(scroll).padding(16.dp,8.dp,16.dp,42.dp)){
        Text("设置",fontSize=25.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(bottom=10.dp))
        if (workspaceEntryEnabled) LayoutPicker(selectLayout)
        @Composable fun ComputerSettings() {
            ConfigGroup("连接电脑","desktop"){
                LineAction(vm.pairedDesktop?.name ?: "扫码连接电脑",
                    if(vm.pairedDesktop!=null) "管理" else "连接",
                    vm.pairedDesktop?.let { LinkCopy.label(vm.linkState,it.name) } ?: "自动同步路线和历史骑行") { vm.showSyncSheet=true }
            }
        }
        @Composable fun OfflineSettings() {
            ConfigGroup("离线与存储","disk",Modifier.onGloballyPositioned { offlineY=it.positionInParent().y.toInt() }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("路网空间", color = c.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(
                        "${bytesLabel(roadBytes)} / ${tileLimitLabel(vm.library.limitMiB)}",
                        color = muted,
                        fontSize = 12.sp,
                        style = TabularStyle
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(g.slotBg)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(usageRatio)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (usageRatio > 0.9f) Color(0xFFD97706) else c.green)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp)
                    .height(42.dp)
                    .background(g.slotBg, RoundedCornerShape(8.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                for (cap in SUPPORTED_TILE_LIMITS_MIB) {
                    val selected = vm.library.limitMiB == cap
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) c.green else Color.Transparent)
                            .clickable {
                                if (!selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.library.setLimitMiB(cap, requiredTiles(vm.data.plan.points).toSet())
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            tileLimitLabel(cap),
                            fontSize = 11.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else c.ink.copy(alpha = 0.8f),
                            style = TabularStyle
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("底图缓存", color = c.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text("${bytesLabel(mapBytes)} / ${OFFLINE_MAP_LIMIT_BYTES / 1048576} MB",
                    color = muted, fontSize = 12.sp, style = TabularStyle)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Wi-Fi 下自动准备路网", Modifier.weight(1f), fontSize = 13.5.sp, color = c.ink)
                Switch(checked = vm.autoPrewarmWifi, onCheckedChange = { vm.updateAutoPrewarmWifi(it) })
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("离线模式", Modifier.weight(1f), fontSize = 13.5.sp, color = c.ink)
                Switch(checked = offline, onCheckedChange = {
                    vm.updatePolicy(vm.policy.copy(strict=it), null)
                })
            }
            if (vm.data.plan.legCount > 0) {
                LineAction("当前路线离线数据", vm.offlineState.caption) { vm.showOfflineDetails = true }
            }
            if (vm.data.isolated && vm.readOnly == null) {
                LineAction("此路线已关闭联网", "允许联网") { vm.enableBookNetwork() }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "管理离线数据",
                    color = c.ink,
                    fontSize = 13.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            vm.library.tab = if (vm.data.plan.pins.isEmpty()) 1 else 0
                            vm.library.visible = true
                        }
                        .padding(vertical = 8.dp)
                )
                Text(
                    "清理缓存",
                    color = if (totalUsedBytes > 0L) MaterialTheme.colorScheme.error else muted.copy(alpha = 0.45f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = totalUsedBytes > 0L) { confirmClear = true }
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                )
            }

            }
        }
        @Composable fun MapSettings() {
            ConfigGroup("地图与显示","map"){
                Box {
                    LineAction("默认底图",vm.defaultBasemap.title+"  ▾"){mapMenu=true}
                    DropdownMenu(expanded=mapMenu,onDismissRequest={mapMenu=false}){
                        BasemapId.entries.forEach{ base->
                            DropdownMenuItem(text={Text(base.title)},onClick={vm.selectBasemap(base);mapMenu=false})
                        }
                    }
                }
                SettingSwitch("夜间模式",vm.dark){ if(it!=vm.dark)vm.toggleTheme() }
                SettingSwitch("地形阴影",vm.defaultShading,vm::updateHillshade)
                SettingSwitch("等高线",vm.defaultContours,vm::updateShowContours)
            }
        }
        when (layout) {
            WorkspaceLayout.ATLAS, WorkspaceLayout.ROADBOOK, WorkspaceLayout.SUMMIT -> {
                MapSettings()
                ComputerSettings()
                OfflineSettings()
            }
            WorkspaceLayout.EXPEDITION -> {
                OfflineSettings()
                MapSettings()
                ComputerSettings()
            }
            else -> {
                ComputerSettings()
                OfflineSettings()
                MapSettings()
            }
        }
        ConfigGroup("Strava", "activity") { StravaSettings(vm.strava) }
        ConfigGroup("码表与高级","settings"){
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                Text("默认导出",Modifier.weight(1f),fontSize=14.sp)
                listOf("fit","gpx").forEach { ext ->
                    FilterChip(selected=vm.exportFormat==ext,onClick={vm.updateExportFormat(ext)},label={Text(ext.uppercase())})
                    Spacer(Modifier.width(6.dp))
                }
            }
            SettingSwitch("桌面键鼠模式",vm.desktopInputMode,vm::updateDesktopInputMode)
            LineAction("隐私区与高级设置",if(showAdvanced)"收起" else "展开","地图地址、服务配置与诊断日志"){showAdvanced=!showAdvanced}
            if(showAdvanced) Column(Modifier.padding(horizontal=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(vm.pairedDesktop!=null) {
                    OutlinedTextField(staticAddr,{staticAddr=it.trim()},Modifier.fillMaxWidth(),singleLine=true,label={Text("手动指定电脑地址")})
                    TextButton(onClick={vm.updateStaticSyncHost(staticAddr)}){Text("保存电脑地址")}
                }
                OutlinedTextField(xyz,{xyz=it},Modifier.fillMaxWidth(),label={Text("自定义底图地址")},singleLine=true)
                OutlinedTextField(heatUrl,{heatUrl=it},Modifier.fillMaxWidth(),label={Text("热力图地址")},singleLine=true)
                Text("隐私保护区", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                zones.forEachIndexed { i, z ->
                    LineAction("区域 ${i + 1} · ${z.meters.toInt()} m", "移除", z.center.pair()) {
                        zones = zones.filterIndexed { j, _ -> i != j }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        radius, { radius = it }, Modifier.weight(1f), label = { Text("半径 / 米") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    TextButton(onClick = {
                        val m = radius.toIntOrNull()
                        val p = native.target()
                        if (m == null || m !in 1..200000 || p == null) error = "请输入 1–200000 米"
                        else { zones = zones + Zone(p, m.toDouble()); error = "" }
                    }) { Text("以中心添加") }
                }
                OutlinedTextField(
                    keyDraft, { keyDraft = it; removeKey = false }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("高德服务密钥（可选）") },
                    placeholder = { Text(if (vm.hasKey) "已保存，留空保持" else "启用高德骑行备选") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
                if (vm.hasKey) {
                    TextButton(onClick = { removeKey = !removeKey; keyDraft = "" }) {
                        Text(if (removeKey) "保存时移除 · 撤销" else "移除密钥")
                    }
                }
                OutlinedTextField(
                    backup, { backup = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("备用算路地址") },
                    placeholder = { Text("安全连接地址") }
                )
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                Button(
                    onClick = {
                        val u = backup.trim().trimEnd('/')
                        if (u.isNotEmpty() && !validNode(u)) error = "请输入有效安全地址"
                        else if(listOf(xyz,heatUrl).any { it.isNotBlank() && !MapStyles.isValidHttpsXyzUrl(it.trim()) })error="请检查地图地址"
                        else {
                            if(xyz.trim()!=vm.customTileUrl)vm.updateCustomTileUrl(xyz)
                            if(heatUrl.trim()!=vm.heatmapTileUrl)vm.updateHeatmapTileUrl(heatUrl)
                            vm.updatePolicy(Policy(offline, zones, u), if (removeKey) "" else keyDraft.trim().ifBlank { null })
                            keyDraft="";removeKey=false;error=""
                        }
                    },
                    enabled=vm.initialized && !vm.working && vm.policy.zones!=null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    shape = shape
                ) { Text("保存高级设置") }

                Text("诊断日志",fontWeight=FontWeight.SemiBold)
                vm.events.ifEmpty { listOf("本次使用暂无记录") }.forEach { Text(it,fontSize=12.sp,color=muted) }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = g.glassStrongBg.copy(alpha = 1f),
            title = { Text("清理离线缓存？", fontWeight = FontWeight.Bold) },
            text = { Text("将保留当前路线与最近 3 条常用路线，其余离线数据会在需要时重新准备。") },
            confirmButton = {
                TextButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.clearAllOfflineData()
                    confirmClear = false
                    vm.message = "已清理非必要离线缓存"
                }) { Text("清理", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            }
        )
    }
}

@Composable private fun ConfigGroup(label:String,icon:String,modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    val c=Skin.current
    val classic = LocalWorkspace.current == WorkspaceLayout.CLASSIC
    val block = if (classic) Modifier.clip(RoundedCornerShape(16.dp)).background(c.paper)
        else Modifier.background(c.paper)
    Column(modifier.fillMaxWidth().padding(bottom=if (classic) 9.dp else 16.dp).then(block).padding(8.dp,10.dp,8.dp,2.dp)){
        Row(Modifier.padding(start=5.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically){
            Mark(icon,c.green,19)
            Spacer(Modifier.width(7.dp))
            Text(label,fontWeight=FontWeight.Bold,fontSize=15.sp)
        }
        content()
    }
}
@Composable private fun SettingSwitch(label:String,value:Boolean,update:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
        Text(label,Modifier.weight(1f),fontSize=14.sp)
        Switch(checked=value,onCheckedChange=update)
    }
}
