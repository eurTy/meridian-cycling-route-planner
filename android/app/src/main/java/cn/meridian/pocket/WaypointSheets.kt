package cn.meridian.pocket

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.*

@Composable internal fun PinSheet(vm:Planner,native:NativeMap,openBook:()->Unit,openGpx:()->Unit={}){
    val plan=vm.data.plan
    var name by remember{mutableStateOf(plan.title)}
    Sheet("路点与路线",{vm.showPins=false}){
        Row(verticalAlignment=Alignment.CenterVertically){
            OutlinedTextField(name,{name=it.take(48)},Modifier.weight(1f),singleLine=true,label={Text("路线名称")})
            TextButton(enabled=vm.readOnly==null,onClick={vm.rename(name);vm.showPins=false}){Text("保存")}
        }
        LineAction("打开 .meridian 路书","导入"){vm.showPins=false;openBook()}
        LineAction("导入 GPX 轨迹","导入"){vm.showPins=false;openGpx()}
        LineAction("已保留的本机副本","查看"){vm.showPins=false;vm.listCopies()}
        HorizontalDivider()
        var index=0
        var editingLeg by remember { mutableStateOf<Int?>(null) }
        val lastVisibleIndex=plan.pins.indexOfLast { !it.shape }
        plan.pins.forEachIndexed{i,p->
            val address=vm.places[bucket(p.point)]
            val title=p.label.ifBlank{address?.title?:p.point.pair()}
            val legIdx=if(!p.shape) plan.pins.subList(0, i).count { !it.shape } else -1
            val number=when{p.shape->"改"; i==0->"起";i==plan.pins.lastIndex->"终";else->(++index).toString()}
            Row(Modifier.fillMaxWidth().heightIn(min=54.dp),verticalAlignment=Alignment.CenterVertically){
                Text(number,color=Skin.current.green,fontWeight=FontWeight.Bold,modifier=Modifier.width(26.dp))
                Column(Modifier.weight(1f).clickable{native.center(p.point);vm.showPins=false}.padding(vertical=6.dp)) {
                    Text(title,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(plan.portable?.regions?.get(p.point.pair())?:address?.subtitle?.takeIf{it.isNotBlank()} ?: if(title==p.point.pair())"WGS-84" else p.point.pair(),
                        color=Skin.current.muted,fontSize=12.sp,maxLines=2)
                }
                if(vm.canEdit && p.shape)TextButton(onClick={vm.changePin(i,true)}){Text("转途经")}
                if(vm.canEdit)TextButton(onClick={vm.changePin(i,false)}){Text("删除")}
            }
            if(!p.shape && i<lastVisibleIndex && legIdx in 0 until plan.legCount){
                val legMode=plan.modeOf(legIdx)
                Row(Modifier.fillMaxWidth().padding(start=26.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically){
                    TextButton(enabled=vm.canEdit && !vm.editing,onClick={editingLeg=if(editingLeg==legIdx) null else legIdx},
                        contentPadding=PaddingValues(horizontal=8.dp,vertical=2.dp)){
                        Text("第 ${legIdx+1} 段 · ${legMode.title} ▾",color=Skin.current.green,fontSize=12.sp)
                    }
                    if(editingLeg==legIdx){
                        for(s in Strategy.entries){
                            TextButton(onClick={editingLeg=null;vm.legStrategy(legIdx,s)},
                                contentPadding=PaddingValues(horizontal=6.dp,vertical=2.dp)){
                                Text(s.title,fontSize=11.sp,
                                    fontWeight=if(s==legMode) FontWeight.Bold else FontWeight.Normal,
                                    color=if(s==legMode) Skin.current.green else Skin.current.muted)
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider()
        vm.data.amap?.let{LineAction((if(it.line.source==Provider.AMAP)"高德骑行" else "路网备选")+" · "+it.line.km+" km",if(vm.readOnly==null)"切换" else "只读",if(it.line.complete)"" else "高程不完整"){vm.swap(it)}}
        vm.data.other?.let{LineAction((if(it.line.source==Provider.AMAP)"高德骑行" else "路网备选")+" · "+it.line.km+" km",if(vm.readOnly==null)"切换" else "只读"){vm.swap(it)}}
        if(vm.review.isNotBlank())Text("桥隧走向 · "+vm.review,Modifier.padding(8.dp),fontSize=12.sp,color=Skin.current.muted)
        LineAction("添加地点","搜索"){vm.showPins=false;vm.showSearch=true}
        if(vm.canEdit && plan.pins.size>=2)LineAction("保持路点重新算路","重算"){vm.showPins=false;vm.retry()}
        LineAction("新建空白路线","新建"){vm.reset()}
        LineAction("赣江两岸示例","加载"){vm.demo()}
    }
}
@Composable internal fun PlaceSheet(vm:Planner){
    val hit=vm.pending?:return
    Sheet(hit.label.ifBlank{"所选位置"},{vm.pending=null}){
        Text(hit.point.pair()+"  ·  WGS-84",color=Skin.current.muted,fontSize=13.sp)
        LineAction("设为起点","起"){vm.place(0)}
        if(vm.data.plan.pins.isNotEmpty()){
            if(vm.data.plan.pins.size>1)LineAction("插入途经点","＋"){vm.place(1)}
            LineAction("设为终点","终"){vm.place(2)}
            if(vm.data.plan.pins.size>1)LineAction("从终点继续延伸","＋"){vm.place(3)}
        }
    }
}
@Composable internal fun GuideSheet(vm:Planner){
    val i=vm.selectedPin
    val p=vm.data.plan.pins.getOrNull(i)?:return
    Sheet("改道点",{vm.selectedPin=-1}){
        Text(p.point.pair(),color=Skin.current.muted)
        LineAction("转为正式途经点","保留"){vm.changePin(i,true)}
        LineAction("删除此改道点","删除"){vm.changePin(i,false)}
    }
}
@Composable internal fun SearchSheet(vm:Planner,native:NativeMap){
    var query by remember{mutableStateOf("")}
    var tried by remember{mutableStateOf(false)}
    Sheet("搜索地点",vm::cancelSearch){
        Row(verticalAlignment=Alignment.CenterVertically){
            OutlinedTextField(query,{query=it;tried=false},Modifier.weight(1f),singleLine=true,label={Text("地名或经度,纬度")})
            TextButton(enabled=query.isNotBlank(),onClick={tried=true;vm.search(query)}){Text("搜索")}
        }
        Text(if(vm.privateMode||vm.policy.strict||!vm.network)"本地检索 · 南昌地标与 WGS-84 坐标" else "支持 WGS-84 坐标，如 115.882,28.686",
            color=Skin.current.muted,fontSize=12.sp,modifier=Modifier.padding(vertical=9.dp))
        if(vm.searching)LinearProgressIndicator(Modifier.fillMaxWidth())
        else if(tried&&vm.results.isEmpty())Text("没有结果，请换一个关键词或直接输入坐标")
        else for(r in if(tried)vm.results else DemoNames.all.take(5)){
            LineAction(r.label,"选点",r.detail.ifBlank{r.point.pair()}){
                vm.cancelSearch();native.center(r.point);vm.pending=r
            }
        }
    }
}
