package cn.meridian.pocket

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class CyclingAppSpec(
    val packageName: String,
    val label: String,
    val isStravaWebOnly: Boolean = false
)

enum class ExportAction { VIEW, SEND }

data class ExportIntentCandidate(
    val action: ExportAction,
    val mime: String
)

/** Pure Kotlin dispatch & discovery routing logic (zero android.* dependencies). */
object ExportDispatch {
    fun candidateChain(ext: String): List<ExportIntentCandidate> = when (ext.trim().trimStart('.').lowercase()) {
        "fit" -> listOf(
            ExportIntentCandidate(ExportAction.VIEW, "application/vnd.ant.fit"),
            ExportIntentCandidate(ExportAction.VIEW, "application/octet-stream"),
            ExportIntentCandidate(ExportAction.VIEW, "*/*"),
            ExportIntentCandidate(ExportAction.SEND, "application/vnd.ant.fit"),
            ExportIntentCandidate(ExportAction.SEND, "application/octet-stream")
        )
        "gpx" -> listOf(
            ExportIntentCandidate(ExportAction.VIEW, "application/gpx+xml"),
            ExportIntentCandidate(ExportAction.VIEW, "application/xml"),
            ExportIntentCandidate(ExportAction.VIEW, "text/xml"),
            ExportIntentCandidate(ExportAction.VIEW, "application/octet-stream"),
            ExportIntentCandidate(ExportAction.VIEW, "*/*"),
            ExportIntentCandidate(ExportAction.SEND, "application/gpx+xml"),
            ExportIntentCandidate(ExportAction.SEND, "application/octet-stream")
        )
        else -> listOf(
            ExportIntentCandidate(ExportAction.VIEW, "application/octet-stream"),
            ExportIntentCandidate(ExportAction.SEND, "application/octet-stream")
        )
    }

    fun selectTarget(
        ext: String,
        canHandle: (ExportIntentCandidate) -> Boolean
    ): ExportIntentCandidate? = candidateChain(ext).firstOrNull(canHandle)

    fun mergeDiscoveredPackages(
        knownInstalled: List<String>,
        viewHandlers: List<String>,
        sendHandlers: List<String>,
        selfPackage: String
    ): List<String> {
        val seen = LinkedHashSet<String>()
        for (pkg in knownInstalled + viewHandlers + sendHandlers) {
            val clean = pkg.trim()
            if (clean.isNotEmpty() && clean != selfPackage) {
                seen.add(clean)
            }
        }
        return seen.toList()
    }
}

/** Pure Kotlin catalog of supported bike computer / cycling apps (zero android.* dependencies). */
object ExportCatalog {
    const val SHEET_TITLE = "发给码表"
    const val SHEET_SUBTITLE = "选择你的码表 App，或保存到手机"
    const val STRAVA_TOAST = "路线已保存到下载首位，选择刚生成的 GPX 即可导入"
    const val STRAVA_IMPORT_URL = "https://www.strava.com/maps/create"
    const val OTHER_APP_LABEL = "其他 App"
    const val SAVE_TO_PHONE_LABEL = "保存到手机"

    val KNOWN_APPS: List<CyclingAppSpec> = listOf(
        CyclingAppSpec("com.igpsport.globalapp", "iGPSPORT"),
        CyclingAppSpec("com.igpsport.igpsportandroid", "iGPSPORT"),
        CyclingAppSpec("com.garmin.android.apps.connectmobile", "Garmin"),
        CyclingAppSpec("com.magene.utility", "迈金"),
        CyclingAppSpec("com.magene.onelap", "顽鹿"),
        CyclingAppSpec("com.onelap.utility", "顽鹿"),
        CyclingAppSpec("com.imxingzhe.app", "行者"),
        CyclingAppSpec("im.xingzhe", "行者"),
        CyclingAppSpec("com.blackbirdsport.app", "黑鸟"),
        CyclingAppSpec("com.blackbird.android", "黑鸟"),
        CyclingAppSpec("com.wahoofitness.fitness", "Wahoo"),
        CyclingAppSpec("com.wahoofitness.bolt", "ELEMNT"),
        CyclingAppSpec("com.brytonsport.active", "Bryton"),
        CyclingAppSpec("com.strava", "Strava", isStravaWebOnly = true)
    )

    private val byPackage = KNOWN_APPS.associateBy { it.packageName }

    fun specForPackage(pkg: String): CyclingAppSpec? = byPackage[pkg]
}

data class ExportRequest(
    val ext: String,
    val targetPackage: String? = null,
    val targetLabel: String? = null,
    val saveToDownloads: Boolean = false,
    val isStravaGuide: Boolean = false
)

private data class InstalledCyclingApp(
    val spec: CyclingAppSpec,
    val icon: Bitmap?
)

private fun drawableToBitmap(drawable: Drawable?, sizePx: Int = 112): Bitmap? {
    if (drawable == null) return null
    return runCatching {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(cv)
        bmp
    }.getOrNull()
}

private fun queryInstalledCyclingApps(
    pm: PackageManager,
    selfPackage: String,
    ext: String
): List<InstalledCyclingApp> {
    val knownInstalled = mutableListOf<String>()
    for (spec in ExportCatalog.KNOWN_APPS) {
        val ok = runCatching {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(spec.packageName, 0)
            true
        }.getOrDefault(false)
        if (ok) knownInstalled.add(spec.packageName)
    }

    val specificMime = if (ext.equals("fit", ignoreCase = true)) {
        "application/vnd.ant.fit"
    } else {
        "application/gpx+xml"
    }
    val sampleContentUri = Uri.parse("content://$selfPackage.files/probe.${ext.lowercase()}")

    @Suppress("DEPRECATION")
    val viewHandlers = runCatching {
        val viewIntent = Intent(Intent.ACTION_VIEW).setDataAndType(sampleContentUri, specificMime)
        pm.queryIntentActivities(viewIntent, 0).mapNotNull { it.activityInfo?.packageName }
    }.getOrDefault(emptyList())

    @Suppress("DEPRECATION")
    val sendHandlers = runCatching {
        val sendIntent = Intent(Intent.ACTION_SEND).setType(specificMime)
        pm.queryIntentActivities(sendIntent, 0).mapNotNull { it.activityInfo?.packageName }
    }.getOrDefault(emptyList())

    val mergedPackages = ExportDispatch.mergeDiscoveredPackages(
        knownInstalled = knownInstalled,
        viewHandlers = viewHandlers,
        sendHandlers = sendHandlers,
        selfPackage = selfPackage
    )

    val out = mutableListOf<InstalledCyclingApp>()
    val seenLabels = mutableSetOf<String>()
    for (pkg in mergedPackages) {
        val info = runCatching {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0)
        }.getOrNull() ?: continue
        val known = ExportCatalog.specForPackage(pkg)
        val label = known?.label ?: runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
        if (known != null && !seenLabels.add(known.label)) continue
        val icon = runCatching { drawableToBitmap(pm.getApplicationIcon(info)) }.getOrNull()
        out.add(
            InstalledCyclingApp(
                spec = known ?: CyclingAppSpec(pkg, label),
                icon = icon
            )
        )
    }
    return out
}

/** Dedicated one-tap "发给码表" sheet preferring ACTION_VIEW direct import and Strava web handoff. */
@Composable
internal fun ExportSheet(
    vm: Planner,
    onExport: (ExportRequest) -> Unit
) {
    val c = Skin.current
    val g = Glass.current
    val board = vm.exportBoard ?: vm.data
    val track = board.route ?: return
    val context = LocalContext.current
    var selectedExt by remember { mutableStateOf(vm.exportFormat) }

    val installed by produceState<List<InstalledCyclingApp>>(emptyList(),context,selectedExt) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            queryInstalledCyclingApps(context.packageManager, context.packageName, selectedExt)
        }
    }

    Sheet(ExportCatalog.SHEET_TITLE, { vm.sharing = false; vm.exportBoard=null }, opaque = true) {
        Text(
            ExportCatalog.SHEET_SUBTITLE,
            color = c.muted,
            fontSize = 12.5.sp
        )
        Spacer(Modifier.height(10.dp))

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                board.plan.title,
                color = c.ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                "${track.km} km" + if (track.hasElevation) " · "+track.riseText(true) else "",
                color = c.muted,
                fontSize = 12.sp,
                style = TabularStyle
            )
        }
        Spacer(Modifier.height(12.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(g.slotBg, RoundedCornerShape(9.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            for ((ext, label) in listOf("fit" to "FIT（码表推荐）", "gpx" to "GPX（通用）")) {
                val active = selectedExt == ext
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pressScale(interaction)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (active) g.emeraldFill else Color.Transparent)
                        .clickable(interactionSource = interaction, indication = null) { selectedExt = ext },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) Color.White else c.ink.copy(alpha = 0.8f)
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        if (installed.isNotEmpty()) {
            val rows = installed.chunked(4)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (row in rows) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (app in row) {
                            ExportAppTile(
                                label = app.spec.label,
                                iconBitmap = app.icon,
                                fallbackMark = "send",
                                modifier = Modifier.weight(1f)
                            ) {
                                vm.sharing = false
                                if (app.spec.isStravaWebOnly) {
                                    onExport(
                                        ExportRequest(
                                            ext = "gpx",
                                            targetPackage = app.spec.packageName,
                                            targetLabel = app.spec.label,
                                            saveToDownloads = true,
                                            isStravaGuide = true
                                        )
                                    )
                                } else {
                                    onExport(
                                        ExportRequest(
                                            ext = selectedExt,
                                            targetPackage = app.spec.packageName,
                                            targetLabel = app.spec.label,
                                            saveToDownloads = false
                                        )
                                    )
                                }
                            }
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        HorizontalDivider(color = g.hairline, thickness = 1.dp)
        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = {
                    vm.sharing = false
                    onExport(ExportRequest(ext = selectedExt, targetPackage = null, saveToDownloads = false))
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Text(ExportCatalog.OTHER_APP_LABEL, fontSize = 13.sp, maxLines = 1)
            }
            Button(
                onClick = {
                    vm.sharing = false
                    onExport(ExportRequest(ext = selectedExt, targetPackage = null, saveToDownloads = true))
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Text(ExportCatalog.SAVE_TO_PHONE_LABEL, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ExportAppTile(
    label: String,
    iconBitmap: Bitmap?,
    fallbackMark: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = Skin.current
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier
            .pressScale(interaction)
            .clip(RoundedCornerShape(10.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap.asImageBitmap(),
                contentDescription = label,
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
        } else {
            Box(
                Modifier
                    .size(46.dp)
                    .background(c.pale, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Mark(fallbackMark, c.green, 20)
            }
        }
        Text(
            label,
            color = c.ink,
            fontSize = 11.5.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
