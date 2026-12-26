package cn.meridian.pocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
internal fun About(vm: Planner, native: NativeMap, openBook: () -> Unit) {
    var offline by remember { mutableStateOf(vm.policy.strict) }
    var keyDraft by remember { mutableStateOf("") }
    var backup by remember { mutableStateOf(vm.policy.backup) }
    var removeKey by remember { mutableStateOf(false) }
    var zones by remember { mutableStateOf(vm.policy.zones.orEmpty()) }
    var radius by remember { mutableStateOf("1000") }
    var error by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val c = Skin.current
    val g = Glass.current
    val muted = c.muted
    val haptics = LocalHapticFeedback.current

    val totalUsedBytes = vm.library.usageBytes + vm.offlinePreparer.cachedMapBytes
    val limitBytes = vm.library.limitMiB.toLong() * 1024L * 1024L + OFFLINE_MAP_LIMIT_BYTES
    val usageRatio by animateFloatAsState(
        targetValue = (totalUsedBytes.toFloat() / limitBytes.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "storageRatio"
    )

    Sheet("设置", { vm.about = false }, opaque = true) {
        // 1. 连接电脑 & 我的路线
        LineAction(
            "连接电脑",
            if (vm.pairedDesktop != null) LinkCopy.statusShort(vm.linkState) else "连接",
            vm.pairedDesktop?.let { LinkCopy.label(vm.linkState, it.name) } ?: "扫码连接电脑，自动同步路线"
        ) {
            vm.about = false
            vm.showSyncSheet = true
        }
        LineAction("我的路线", "查看", "已保存 ${vm.myBooks.size} 条路线") {
            vm.about = false
            vm.showMyBooks = true
        }
        LineAction("骑行记录", "查看", if (vm.rides.isEmpty()) "导入骑行轨迹，自动同步电脑足迹" else "已保存 ${vm.rides.size} 条骑行记录") {
            vm.about = false
            vm.showRidesSheet = true
        }
        HorizontalDivider(color = g.hairline, thickness = 1.dp)

        // 2. 离线与存储（无嵌套卡片、单行平滑空间条）
        Spacer(Modifier.height(10.dp))
        Text("离线与存储", color = muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 8.dp))
        Spacer(Modifier.height(6.dp))

        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("已用空间", color = c.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text(
                    "${bytesLabel(totalUsedBytes)} / ${tileLimitLabel(vm.library.limitMiB)}",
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
                .height(34.dp)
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
                        .background(if (selected) g.emeraldFill else Color.Transparent)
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
                        color = if (selected) Color.White else c.ink.copy(alpha = 0.8f),
                        style = TabularStyle
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Wi-Fi 下自动准备离线", Modifier.weight(1f), fontSize = 13.5.sp, color = c.ink)
            Switch(checked = vm.autoPrewarmWifi, onCheckedChange = { vm.updateAutoPrewarmWifi(it) })
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("离线模式", Modifier.weight(1f), fontSize = 13.5.sp, color = c.ink)
            Switch(checked = offline, onCheckedChange = {
                offline = it
                vm.updatePolicy(Policy(it, zones, backup.trim().trimEnd('/')), null)
            })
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
                        vm.about = false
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
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = g.hairline, thickness = 1.dp)

        // 3. 地图（夜间模式移入此处）
        Spacer(Modifier.height(10.dp))
        Text("地图", color = muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 8.dp))
        LineAction("底图选择", vm.basemap.shortTitle, vm.basemap.subtitle) {
            vm.about = false
            vm.showLayersSheet = true
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("夜间模式", Modifier.weight(1f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Switch(checked = vm.dark, onCheckedChange = { if (it != vm.dark) vm.toggleTheme() })
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("地形阴影", Modifier.weight(1f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Switch(checked = vm.showContours, onCheckedChange = { vm.updateShowContours(it) })
        }
        HorizontalDivider(color = g.hairline, thickness = 1.dp)

        // 4. 高级（默认折叠）
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { showAdvanced = !showAdvanced }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("高级", Modifier.weight(1f), color = muted, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Mark(if (showAdvanced) "chevronUp" else "chevronDown", muted, 16)
        }
        if (showAdvanced) {
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("桌面键鼠模式", fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                        Text("模拟器或外接键鼠：显示缩放与全图按钮，支持双击设起点", color = muted, fontSize = 11.5.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = vm.desktopInputMode, onCheckedChange = { vm.updateDesktopInputMode(it) })
                }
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
                    placeholder = { Text("https://…") }
                )
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                Button(
                    onClick = {
                        val u = backup.trim().trimEnd('/')
                        if (u.isNotEmpty() && !validNode(u)) error = "请输入有效安全地址"
                        else vm.updatePolicy(Policy(offline, zones, u), if (removeKey) "" else keyDraft.trim().ifBlank { null })
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    shape = shape
                ) { Text("保存高级设置") }
                if (BuildConfig.DEBUG) {
                    TextButton(onClick = vm::benchmark, enabled = !vm.working && !vm.editing) {
                        Text("运行离线性能测试")
                    }
                }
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
