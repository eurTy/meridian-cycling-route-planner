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
import androidx.compose.ui.unit.*
import kotlin.math.*

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType

@Composable internal fun About(vm:Planner,native:NativeMap,openBook:()->Unit){
    var offline by remember{mutableStateOf(vm.policy.strict)}
    var value by remember{mutableStateOf("")}
    var backup by remember{mutableStateOf(vm.policy.backup)}
    var remove by remember{mutableStateOf(false)}
    var zones by remember{mutableStateOf(vm.policy.zones.orEmpty())}
    var radius by remember{mutableStateOf("1000")}
    var error by remember{mutableStateOf("")}
    val muted=Skin.current.muted
    Sheet("算路与隐私",{vm.about=false}){
        Text("Meridian 0.3.0   ·   "+vm.status,color=Skin.current.green,fontSize=13.sp)
        LineAction("离线路网","管理","已缓存 "+vm.library.sizes.size+" 块 · "+bytesLabel(vm.library.sizes.values.sum())){
            vm.library.tab=if(vm.data.plan.pins.isEmpty())1 else 0
            vm.library.visible=true
        }
        LineAction("打开 .meridian 路书","导入"){vm.about=false;openBook()}
        if(vm.data.isolated && vm.readOnly==null)LineAction("导入时已关闭外发","允许联网","仍遵守隐私区和严格离线设置"){vm.enableBookNetwork()}
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("严格离线",Modifier.weight(1f),fontWeight=FontWeight.Medium)
            Switch(checked=offline,onCheckedChange={offline=it})
        }
        Text(if(vm.policy.zones==null)"隐私配置不可读，本机已关闭联网。请重新设置后保存。" else
            "离线或命中隐私区时仅使用本机路网。隐私区启用后自动停用外部底图。",fontSize=12.sp,color=muted)
        Spacer(Modifier.height(10.dp))
        Text("隐私区",fontWeight=FontWeight.Bold)
        zones.forEachIndexed{i,z->LineAction("区域 "+(i+1)+" · "+z.meters.toInt()+" m","移除",z.center.pair()){zones=zones.filterIndexed {j,_->i!=j}}}
        Row(verticalAlignment=Alignment.CenterVertically){
            OutlinedTextField(radius,{radius=it},Modifier.weight(1f),label={Text("半径 / 米")},singleLine=true,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            TextButton(onClick={
                val m=radius.toIntOrNull()
                val p=native.target()
                if(m==null||m !in 1..200000 || p==null)error="请输入 1–200000 米"
                else {zones=zones+Zone(p,m.toDouble());error=""}
            }){Text("以地图中心添加")}
        }
        Text(native.target()?.pair().orEmpty(),fontSize=12.sp,color=muted)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value,{value=it;remove=false},Modifier.fillMaxWidth(),singleLine=true,
            label={Text("高德 Web 服务 Key（可选）")},placeholder={Text(if(vm.hasKey)"已加密保存，留空保持" else "启用骑行备选与复核")},
            visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
        if(vm.hasKey){
            val h=vm.amapHealth
            val stamp=h.lastSuccessAt?.let{java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.CHINA).format(java.util.Date(it))}
            Text("高德 · "+h.message+(stamp?.let{"　上次成功 "+it}?:""),color=muted,fontSize=12.sp)
        }
        if(vm.hasKey)TextButton(onClick={remove=!remove;value=""}){Text(if(remove)"保存时移除 Key · 撤销" else "移除已存 Key")}
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(backup,{backup=it},Modifier.fillMaxWidth(),singleLine=true,label={Text("备用 BRouter 地址（HTTPS）")},
            placeholder={Text("https://…/brouter")})
        Text("主节点 brouter.de。在线求解会发送路点，联网搜索会发送查询词。",Modifier.padding(vertical=7.dp),fontSize=12.sp,color=muted)
        if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
        Button(onClick={
            val u=backup.trim().trimEnd('/')
            if(u.isNotEmpty()&&!validNode(u))error="备用节点需使用不含凭据和查询参数的 HTTPS 地址"
            else vm.updatePolicy(Policy(offline,zones,u),if(remove)"" else value.trim().ifBlank{null})
        },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=shape){Text("保存设置")}

        if(vm.failure.isNotBlank())Text("最近回退 · "+vm.failure,color=muted,fontSize=12.sp)
        if(BuildConfig.DEBUG)TextButton(onClick=vm::benchmark,enabled=!vm.working&&!vm.editing){Text("运行离线性能测试")}
        Text("MapLibre Native · BRouter 1.7.10\n© OpenStreetMap contributors · ODbL · OpenFreeMap",fontSize=12.sp,color=muted)
    }
}
