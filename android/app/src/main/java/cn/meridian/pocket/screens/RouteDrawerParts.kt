package cn.meridian.pocket

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.*

import androidx.compose.ui.draw.rotate

@Composable
internal fun MapMore(vm:Planner,native:NativeMap,expanded:Boolean,toggle:(Boolean)->Unit,clear:()->Unit) {
    var opened by remember{mutableStateOf(false)}
    val c=Skin.current
    val plan=vm.data.plan
    Box {
        if(vm.mapEditing || LocalWorkspace.current != WorkspaceLayout.CLASSIC)
            DrawingTool("更多路线操作","more"){opened=true}
        else OutlinedButton(onClick={opened=true},contentPadding=PaddingValues(horizontal=12.dp),modifier=Modifier.heightIn(min=44.dp),
            border=BorderStroke(1.dp,c.rule)){
            Mark("more",c.ink,16)
            Text(" 更多",color=c.ink,fontWeight=FontWeight.Medium,fontSize=13.sp)
        }
        DropdownMenu(expanded=opened,onDismissRequest={opened=false}){
            @Composable fun Item(label:String,key:String,enabled:Boolean=true,action:()->Unit){
                DropdownMenuItem(text={Text(label)},leadingIcon={Mark(key,c.muted,17)},enabled=enabled,
                    onClick={opened=false;action()})
            }
            if(!vm.mapEditing){
                Item(if(expanded)"收起详情" else "路线详情","list"){toggle(!expanded)}
                Item("查看全线","fitRoute"){toggle(false);native.fit()}
            }
            if(!vm.desktopInputMode)Item("全屏看图","fullscreen"){vm.immersiveMap=true}
            Item("更改名称","pencil",vm.readOnly==null){vm.renamingTitle=true}
            if(vm.data.other!=null || vm.data.amap!=null) Item("切换备选线","swap",vm.readOnly==null && !vm.working){vm.swap()}
            if(vm.mapEditing){
                HorizontalDivider(color=c.rule)
                Item("重做","redo",vm.canRedo){vm.redo()}
                Item("反转起终点","reverse",vm.canEdit && plan.visible.size>=2 && !vm.working){vm.reverseRoute()}
                Item("清空路线","trash",vm.canEdit && plan.pins.isNotEmpty() && !vm.working,clear)
            }
        }
    }
    if(vm.renamingTitle){
        var name by remember(plan.title){mutableStateOf(plan.title)}
        AlertDialog(
            onDismissRequest={vm.renamingTitle=false},
            title={Text("更改名称")},
            text={OutlinedTextField(value=name,onValueChange={name=it.take(48)},singleLine=true,label={Text("路线名称")})},
            confirmButton={TextButton(onClick={vm.rename(name);vm.renamingTitle=false},enabled=name.isNotBlank()){Text("保存")}},
            dismissButton={TextButton(onClick={vm.renamingTitle=false}){Text("取消")}}
        )
    }
}

@Composable
internal fun RouteFigures(track:Track,small:Boolean){
    val c=Skin.current
    val g=Glass.current
    val metrics=listOf(
        ("${track.km} km") to "总里程",track.riseText(true) to if(track.partialElevation)"已知爬升" else "累计爬升",
        track.fallText(true) to if(track.partialElevation)"已知下降" else "累计下降",track.steepCount.toString() to "陡坡总数"
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow=maxWidth<334.dp
        val font=if(narrow)12.5.sp else 14.sp
        Row(Modifier.fillMaxWidth().padding(vertical=if(small)2.dp else 4.dp),
            verticalAlignment=Alignment.CenterVertically) {
            metrics.forEachIndexed { i,(value,label) ->
                if(i>0) Box(Modifier.height(28.dp).width(1.dp).background(g.keyEdge))
                Column(Modifier.weight(when(i){0->1.15f;3->.66f;else->1f})
                    .padding(start=if(i==0)0.dp else if(narrow)6.dp else 10.dp)){
                    Text(value,fontSize=font,fontWeight=FontWeight.Bold,color=c.ink,style=TabularStyle,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(label,fontSize=10.5.sp,color=c.muted,maxLines=1)
                }
            }
        }
    }
}

@Composable
internal fun ElevationRibbon(track:Track,height:Dp, showRange:Boolean = true){
    val c=Skin.current
    val profile=track.profile
    val samples=profile.samples
    if(samples.isEmpty()){
        Text("暂无海拔数据",Modifier.fillMaxWidth().padding(vertical=4.dp),fontSize=12.sp,color=c.muted)
        return
    }
    val lo=profile.minHeight
    val hi=profile.maxHeight
    val spread=(hi-lo).coerceAtLeast(1.0)
    val description=if(track.partialElevation)"部分估算" else "${lo.roundToInt()}–${hi.roundToInt()} m"
    val orange = when {
        LocalWorkspace.current == WorkspaceLayout.SUMMIT -> c.orange
        c.isDark -> Color(0xfff9ad5f)
        else -> Color(0xffdf8739)
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(4.dp)){
        Canvas(Modifier.weight(1f).height(height).semantics{contentDescription="海拔趋势，$description"}){
            val h=size.height-5.dp.toPx()
            val stroke=1.6.dp.toPx()
            val step=PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),3.dp.toPx()))
            fun point(sample:ElevationSample)=Offset((sample.fraction*size.width).toFloat(),
                size.height-2.dp.toPx()-((sample.height-lo)/spread).toFloat()*h)
            val shape=Path().apply {
                moveTo(0f,size.height)
                for(s in samples){val p=point(s);lineTo(p.x,p.y)}
                lineTo(size.width,size.height)
                close()
            }
            drawPath(shape,Brush.verticalGradient(listOf(orange.copy(.26f),c.green.copy(.10f),Color.Transparent)))
            for(k in 0..2){
                val y=size.height-2.dp.toPx()-k*h/2
                drawLine(c.muted.copy(.24f),Offset(0f,y),Offset(size.width,y),.7.dp.toPx(),pathEffect=step)
            }
            var prev=samples.first()
            for(i in 1 until samples.size){
                val sample=samples[i]
                val shade=when {
                    sample.gap || prev.gap -> c.muted
                    (sample.height-lo)/spread>.64 || (sample.gradePct ?: 0.0)>=5.0 -> orange
                    else->c.green
                }
                drawLine(shade,point(prev),point(sample),stroke,StrokeCap.Round)
                prev=sample
            }
        }
        if (showRange) Text(description,color=c.muted,fontSize=10.sp,maxLines=1,style=TabularStyle)
    }
}

@Composable
internal fun PeekTextAction(label: String, tint: Color, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(8.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = tint, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
    }
}
