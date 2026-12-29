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

    val vector=vm.basemap in setOf(BasemapId.OSM,BasemapId.CYCLOSM,BasemapId.STRAVA_HEATMAP)
    Sheet("图层", { vm.showLayersSheet=false }) {
        Text("本次地图",color=c.ink,fontWeight=FontWeight.SemiBold)
        Text(when {
            vm.onlineMap -> "临时切换，默认地图可在设置中更改"
            vm.data.isolated -> "导入路线仅使用本机地图，可在离线准备中允许联网"
            else -> "当前仅显示已缓存的底图，联网可用后应用所选图层"
        },color=c.muted,fontSize=12.sp)
        if (!vm.onlineMap && vm.current!=null)
            LineAction("沿线地图与路网","离线准备"){vm.showLayersSheet=false;vm.showOfflineDetails=true}
        Spacer(Modifier.height(12.dp))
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
                                .clickable { vm.temporaryBasemap(bm) }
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


        HorizontalDivider(Modifier.padding(vertical=12.dp),color=c.rule)
        @Composable fun Toggle(title:String,checked:Boolean,enabled:Boolean=true,onChange:(Boolean)->Unit){
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=enabled){onChange(!checked)},
                verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f),color=if(enabled)c.ink else c.muted,fontSize=14.sp)
                Switch(checked,onChange,enabled=enabled)
            }
        }
        Toggle("地形阴影",vm.hillshade,vector){vm.temporaryOverlays(it,vm.showContours,vm.showAlternatives,vm.showHeatmap)}
        Toggle("等高线",vm.showContours,vector){vm.temporaryOverlays(vm.hillshade,it,vm.showAlternatives,vm.showHeatmap)}
        if(!vector) Text("标准、骑行与热力底图支持地形",fontSize=12.sp,color=c.muted)
        else if(vm.showContours)Text("放大到山地附近查看，联网时显示",fontSize=12.sp,color=c.muted)
        Toggle("备选路线",vm.showAlternatives){vm.temporaryOverlays(vm.hillshade,vm.showContours,it,vm.showHeatmap)}
        if(vm.heatmapTileUrl.isNotBlank())Toggle("骑行热力",vm.showHeatmap){
            vm.temporaryOverlays(vm.hillshade,vm.showContours,vm.showAlternatives,it)
        }
    }
}
