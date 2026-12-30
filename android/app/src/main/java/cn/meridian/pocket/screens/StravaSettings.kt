package cn.meridian.pocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun StravaSettings(model: StravaModel) {
    var number by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!model.configured) {
            Text("可从已配对电脑接收应用配置，或直接填写个人 Strava 应用信息。授权回调域名设为 127.0.0.1。",
                color = Skin.current.muted, fontSize = 13.sp)
            OutlinedTextField(number, { number = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("应用编号（Client ID）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(secret, { secret = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("应用密钥（Client Secret）") }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        } else {
            Text(when {
                model.canUpload -> "Strava 已授权"
                model.connected -> "尚未获得上传权限，请重新授权。"
                else -> "应用已配置，请在浏览器中授权。"
            }, fontSize = 14.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !model.busy && (model.configured || number.isNotBlank() && secret.isNotBlank()), onClick = {
                model.authorize(if (model.configured) null else StravaApp(number, secret))
                secret = ""
            }) { Text(if (model.connected) "重新授权" else "连接 Strava") }
            if (model.configured) TextButton(enabled = !model.busy, onClick = model::disconnect) {
                Text(if (model.connected) "解除本机授权" else "移除配置")
            }
        }
        StravaNotice(model)
    }
}

@Composable
private fun StravaNotice(model: StravaModel) {
    if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (model.notice.isNotBlank()) Text(model.notice, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
}

@Composable
internal fun StravaRideControls(vm: Planner) {
    val model = vm.strava
    Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Strava", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Color(0xffda4304))
            TextButton(onClick = { vm.navigate(AppTab.SETTINGS) }) { Text(if (model.connected) "管理授权" else "连接 Strava") }
        }
        if (model.canUpload) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("自动同步新骑行", Modifier.weight(1f), fontSize = 14.sp, color = Skin.current.ink)
                Switch(model.automatic, model::automatic, enabled = !model.busy)
            }
            Text("上传原始记录，含起终点和时间。自动同步仅适用于新入库骑行。",
                color = Skin.current.muted, fontSize = 12.sp)
            TextButton(onClick = { model.sync(vm.rides, UploadMode.BATCH) }, enabled = !model.busy && vm.rides.isNotEmpty()) {
                Text("同步未上传记录")
            }
        }
        StravaNotice(model)
    }
}

@Composable
internal fun StravaRideAction(model: StravaModel, row: MeridianDb.RideRow) {
    if (!model.canUpload) return
    val context = LocalContext.current
    val item = model.status[row.rawSha256]
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val activityId = item?.activity
        if (activityId != null) {
            TextButton(onClick = { openInStravaOrBrowser(context, "$STRAVA_URL/activities/$activityId") }) {
                Text("已同步 · 查看", color = Color(0xfffc4c02), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        } else {
            val error = if (item?.sending == true) "上次提交结果未知，请先在 Strava 核对后再重试" else item?.error
            if (error != null) Text(error, Modifier.weight(1f), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            else Spacer(Modifier.weight(1f))
            TextButton(enabled = !model.busy, onClick = { model.sync(listOf(row), UploadMode.SINGLE) }) {
                Text(if (item?.upload != null) "查询同步状态" else "同步至 Strava")
            }
        }
    }
}
