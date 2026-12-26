package cn.meridian.pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MapLayersSheet(vm: Planner) {
    val c = Skin.current
    var customUrl by remember(vm.customTileUrl) { mutableStateOf(vm.customTileUrl) }
    var heatmapUrl by remember(vm.heatmapTileUrl) { mutableStateOf(vm.heatmapTileUrl) }
    var customError by remember { mutableStateOf("") }
    var heatmapError by remember { mutableStateOf("") }

    Sheet("底图与图层", { vm.showLayersSheet = false }) {
        val pairs = BasemapId.entries.chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in pairs) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (bm in row) {
                        val active = vm.basemap == bm
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) c.pale else c.panel.copy(alpha = 0.72f),
                            border = BorderStroke(
                                if (active) 1.5.dp else 1.dp,
                                if (active) c.green else c.rule
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 66.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { vm.selectBasemap(bm) }
                        ) {
                            Column(
                                Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        bm.shortTitle,
                                        color = if (active) c.green else c.ink,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                                Text(
                                    bm.subtitle,
                                    color = c.muted,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        if (vm.basemap == BasemapId.CUSTOM) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = customUrl,
                onValueChange = { customUrl = it; customError = "" },
                label = { Text("自定义底图地址", fontSize = 12.sp) },
                placeholder = { Text("https://example.com/{z}/{x}/{y}.png", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (customError.isNotEmpty()) {
                Text(customError, color = MaterialTheme.colorScheme.error, fontSize = 11.5.sp)
            }
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    val trimmed = customUrl.trim()
                    if (trimmed.isNotEmpty() && !MapStyles.isValidHttpsXyzUrl(trimmed)) {
                        customError = "请输入包含 {z}/{x}/{y} 的有效安全地址"
                    } else {
                        vm.updateCustomTileUrl(trimmed)
                    }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
            ) {
                Text("应用自定义底图", fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = c.rule)
        Spacer(Modifier.height(8.dp))

        LayerToggleRow("显示备选虚线", "在地图上展示可点击切换的备选路线", vm.showAlternatives) {
            vm.updateShowAlternatives(it)
        }
        LayerToggleRow("地形阴影叠加", "骑行地图下叠加山体阴影", vm.showContours) {
            vm.updateShowContours(it)
        }
        LayerToggleRow("骑行热图叠加", "叠加自定义热力图层地址", vm.showHeatmap) {
            vm.updateShowHeatmap(it)
        }
        if (vm.showHeatmap) {
            OutlinedTextField(
                value = heatmapUrl,
                onValueChange = { heatmapUrl = it; heatmapError = "" },
                label = { Text("热图图层地址（可选）", fontSize = 12.sp) },
                placeholder = { Text("https://…/{z}/{x}/{y}.png", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (heatmapError.isNotEmpty()) {
                Text(heatmapError, color = MaterialTheme.colorScheme.error, fontSize = 11.5.sp)
            }
            TextButton(
                onClick = {
                    val trimmed = heatmapUrl.trim()
                    if (trimmed.isNotEmpty() && !MapStyles.isValidHttpsXyzUrl(trimmed)) {
                        heatmapError = "请输入包含 {z}/{x}/{y} 的有效安全地址"
                    } else {
                        vm.updateHeatmapTileUrl(trimmed)
                    }
                },
                modifier = Modifier.align(Alignment.End)
            ) { Text("保存热图源", fontSize = 12.5.sp) }
        }

        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = c.rule)
        LineAction(
            name = "离线数据",
            action = "管理",
            detail = "已用 ${bytesLabel(vm.library.usageBytes)} / ${tileLimitLabel(vm.library.limitMiB)} · 共 ${vm.library.sizes.size} 份"
        ) {
            vm.showLayersSheet = false
            vm.library.tab = if (vm.data.plan.pins.isEmpty()) 1 else 0
            vm.library.visible = true
        }
    }
}

@Composable
private fun LayerToggleRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = Skin.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable { onChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = c.muted, fontSize = 11.5.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
