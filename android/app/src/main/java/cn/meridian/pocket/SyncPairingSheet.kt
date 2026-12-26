package cn.meridian.pocket

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight Camera2 + ZXing QR scanner dialog.
 * Gracefully handles missing camera hardware or denied permission via manual pairing-code fallback.
 */
@Composable
internal fun QrScannerDialog(
    onResult: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraError by remember { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (!ok) cameraError = "未授予相机权限，可使用下方手动配对码绑定"
    }
    LaunchedEffect(Unit) {
        if (!granted) launcher.launch(Manifest.permission.CAMERA)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (granted && cameraError.isEmpty()) {
                Camera2QrPreview(
                    context = context,
                    onCode = onResult,
                    onError = { cameraError = it }
                )
                Box(
                    Modifier
                        .size(220.dp)
                        .align(Alignment.Center)
                        .border(2.dp, Color(0xFF10B981), RoundedCornerShape(16.dp))
                )
                Text(
                    "对准电脑端「连接手机」二维码",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(top = 270.dp)
                )
            } else {
                Text(
                    cameraError.ifBlank { "正在请求相机权限…" },
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp)
                )
            }
            GlassIconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(20.dp)
            ) {
                Mark("close", Color.White, 18)
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2QrPreview(
    context: Context,
    onCode: (String) -> Unit,
    onError: (String) -> Unit
) {
    val found = remember { AtomicBoolean(false) }
    val reader = remember {
        MultiFormatReader().apply {
            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
        }
    }
    val handlerThread = remember { HandlerThread("MeridianQr").apply { start() } }
    val handler = remember(handlerThread) { Handler(handlerThread.looper) }
    var deviceRef by remember { mutableStateOf<CameraDevice?>(null) }
    var imageReaderRef by remember { mutableStateOf<ImageReader?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { deviceRef?.close() }
            runCatching { imageReaderRef?.close() }
            runCatching { handlerThread.quitSafely() }
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        runCatching {
                            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                            val camId = cm.cameraIdList.firstOrNull { id ->
                                cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                            } ?: cm.cameraIdList.firstOrNull() ?: error("未检测到可用摄像头")
                            val imgReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2).also { ir ->
                                imageReaderRef = ir
                                ir.setOnImageAvailableListener({ r ->
                                    val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                                    try {
                                        if (found.get()) return@setOnImageAvailableListener
                                        val plane = img.planes[0]
                                        val bytes = ByteArray(plane.buffer.remaining())
                                        plane.buffer.get(bytes)
                                        val src = PlanarYUVLuminanceSource(
                                            bytes, plane.rowStride, img.height, 0, 0, img.width, img.height, false
                                        )
                                        val res = runCatching {
                                            reader.decodeWithState(BinaryBitmap(HybridBinarizer(src)))
                                        }.getOrNull()
                                        reader.reset()
                                        if (res != null && found.compareAndSet(false, true)) {
                                            post { onCode(res.text) }
                                        }
                                    } finally {
                                        img.close()
                                    }
                                }, handler)
                            }
                            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                                override fun onOpened(camera: CameraDevice) {
                                    deviceRef = camera
                                    val previewSurface = Surface(st.apply { setDefaultBufferSize(640, 480) })
                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(previewSurface)
                                        addTarget(imgReader.surface)
                                    }
                                    @Suppress("DEPRECATION")
                                    camera.createCaptureSession(listOf(previewSurface, imgReader.surface), object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: CameraCaptureSession) {
                                            runCatching { session.setRepeatingRequest(req.build(), null, handler) }
                                        }
                                        override fun onConfigureFailed(session: CameraCaptureSession) {
                                            post { onError("相机初始化失败，请使用手动配对码") }
                                        }
                                    }, handler)
                                }
                                override fun onDisconnected(camera: CameraDevice) { camera.close() }
                                override fun onError(camera: CameraDevice, error: Int) {
                                    camera.close()
                                    post { onError("无法打开相机，请使用手动配对码") }
                                }
                            }, handler)
                        }.onFailure {
                            post { onError(it.message ?: "无法使用相机，请使用手动配对码") }
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        }
    )
}

/** Device Sync & Pairing sheet driven by a single [LinkState] truth with zero jargon. */
@Composable
internal fun DeviceSyncSheet(vm: Planner) {
    val c = Skin.current
    val g = Glass.current
    val paired = vm.pairedDesktop
    val state = vm.linkState
    var showScanner by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var manualUri by remember { mutableStateOf("") }
    var staticAddr by remember(paired?.staticHost) { mutableStateOf(paired?.staticHost.orEmpty()) }
    var localErr by remember { mutableStateOf("") }

    if (showScanner) {
        QrScannerDialog(
            onResult = { uri ->
                showScanner = false
                manualUri = uri
                vm.pairWithUri(uri)
            },
            onDismiss = { showScanner = false }
        )
    }

    Sheet("连接电脑", { vm.showSyncSheet = false }, opaque = true) {
        val notice = localErr.ifBlank { vm.syncNotice }
        if (notice.isNotBlank()) {
            Text(notice, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        }

        if (paired != null) {
            val dotColor = when {
                LinkCopy.isConnectedDot(state) -> c.green
                LinkCopy.isWarningDot(state) -> Color(0xFFF59E0B)
                else -> c.muted.copy(alpha = 0.5f)
            }
            val needsRepair = state is LinkState.NeedsRepair
            val timeText = if (paired.lastSyncMs > 0L) {
                SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(paired.lastSyncMs))
            } else "尚未同步"

            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(Modifier.size(9.dp).background(dotColor, CircleShape))
                    Column(Modifier.weight(1f)) {
                        Text(paired.name, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            LinkCopy.label(state, paired.name),
                            color = if (LinkCopy.isConnectedDot(state)) c.green else if (needsRepair) Color(0xFFD97706) else c.muted,
                            fontSize = 12.sp
                        )
                        Text("上次同步 $timeText", color = c.muted, fontSize = 11.sp, style = TabularStyle)
                    }
                    if (LinkCopy.isBusy(state) || vm.syncBusy) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = c.green, strokeWidth = 2.dp)
                    }
                }

                if (needsRepair) {
                    Button(
                        enabled = !vm.syncBusy,
                        onClick = { localErr = ""; showScanner = true },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) { Text("扫码重新连接", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold) }
                } else {
                    Button(
                        enabled = !vm.syncBusy && LinkCopy.isConnectedDot(state),
                        onClick = { vm.syncNow() },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) { Text(if (vm.syncBusy) "正在同步…" else "立即同步", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold) }
                }

                HorizontalDivider(color = g.hairline, thickness = 1.dp)

                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "高级 › 手动指定电脑地址",
                        color = c.muted,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text(if (showAdvanced) "收起" else "展开", color = c.muted, fontSize = 11.5.sp)
                }

                if (showAdvanced) {
                    OutlinedTextField(
                        value = staticAddr,
                        onValueChange = { staticAddr = it.trim() },
                        label = { Text("电脑地址（可选）", fontSize = 12.sp) },
                        placeholder = { Text("例如 192.168.1.10 或 192.168.1.10:48443", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            vm.updateStaticSyncHost(staticAddr)
                            localErr = ""
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(40.dp)
                    ) { Text("保存地址", fontSize = 12.5.sp) }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { vm.unpairDesktop() }) {
                        Text("解除连接", color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "打开电脑端 Meridian 点「连接手机」，扫一下即可自动同步路线。",
                    color = c.muted,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
                Button(
                    enabled = !vm.syncBusy,
                    onClick = { localErr = ""; showScanner = true },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                ) {
                    Text("扫码连接电脑", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                HorizontalDivider(color = g.hairline, thickness = 1.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("无法扫码？手动粘贴连接链接", color = c.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(if (showAdvanced) "收起" else "展开", color = c.muted, fontSize = 11.5.sp)
                }
                if (showAdvanced) {
                    OutlinedTextField(
                        value = manualUri,
                        onValueChange = { manualUri = it; localErr = "" },
                        label = { Text("粘贴连接链接", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        enabled = !vm.syncBusy && manualUri.isNotBlank(),
                        onClick = {
                            if (SyncProtocol.parsePairingUri(manualUri) == null) {
                                localErr = "连接链接格式无效，请在电脑端重新复制"
                            } else {
                                localErr = ""
                                vm.pairWithUri(manualUri)
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) {
                        Text(if (vm.syncBusy) "正在连接…" else "立即连接", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

/** Unified "我的路书" sheet showing synced/pending/conflict/local books + import external file. */
@Composable
internal fun MyBooksSheet(vm: Planner, openBookFile: () -> Unit, openGpxFile: () -> Unit) {
    val c = Skin.current
    val g = Glass.current
    LaunchedEffect(Unit) { vm.refreshMyBooks() }

    Sheet("我的路线", { vm.showMyBooks = false }, opaque = true) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .background(g.slotBg, RoundedCornerShape(9.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(7.dp))
                        .background(g.emeraldFill),
                    contentAlignment = Alignment.Center
                ) {
                    Text("我的路线", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(7.dp))
                        .clickable {
                            vm.showMyBooks = false
                            vm.showRidesSheet = true
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text("骑行记录", fontSize = 12.sp, color = c.ink.copy(alpha = 0.78f), maxLines = 1)
                }
            }
            Text(
                "导入",
                color = c.green,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { vm.showMyBooks = false; openBookFile() }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
        Text(
            vm.pairedDesktop?.let {
                val dot = if (LinkCopy.isConnectedDot(vm.linkState)) "●" else "○"
                "$dot ${LinkCopy.label(vm.linkState, it.name)}"
            } ?: "未连接电脑",
            color = if (LinkCopy.isConnectedDot(vm.linkState)) c.green else c.muted,
            fontSize = 11.5.sp,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable { vm.showMyBooks = false; vm.showSyncSheet = true }
                .padding(bottom = 8.dp)
        )
        HorizontalDivider(color = g.hairline, thickness = 1.dp)

        if (vm.myBooks.isEmpty()) {
            Text(
                "暂无已保存路线。连接电脑后自动同步，或点击右上角导入路线文件。",
                color = c.muted,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(vertical = 18.dp)
            )
        } else {
            vm.myBooks.forEachIndexed { idx, row ->
                if (idx > 0) HorizontalDivider(color = g.hairline, thickness = 1.dp)
                val (badgeLabel, badgeColor) = when (row.syncState) {
                    "synced" -> "已同步" to c.green
                    "pending" -> "待同步" to Color(0xFFF59E0B)
                    "conflict" -> "冲突分支" to Color(0xFFDC2626)
                    else -> "仅本机" to c.muted
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            vm.showMyBooks = false
                            vm.openMyBook(row)
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                row.title.ifBlank { "未命名路线" },
                                color = c.ink,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Text(
                                badgeLabel,
                                color = badgeColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .background(badgeColor.copy(alpha = 0.14f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                        Text(
                            String.format(Locale.US, "%.2f km · %d 路点 · r%d", row.distanceM / 1000.0, row.waypointCount, row.revision),
                            color = c.muted,
                            fontSize = 11.sp,
                            style = TabularStyle
                        )
                    }
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable { vm.deleteMyBook(row.documentId) },
                        contentAlignment = Alignment.Center
                    ) { Mark("trash", c.muted, 14) }
                }
            }
        }
    }
}
