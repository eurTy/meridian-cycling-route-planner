package cn.meridian.pocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
internal fun HomeTabScreen(
    vm: Planner,
    onConnect: () -> Unit,
    onManage: () -> Unit,
    onNewRoute: () -> Unit,
    onPreviewRide: (MeridianDb.RideRow) -> Unit,
    onImport: () -> Unit,
    onStop: (Place) -> Unit
) {
    val layout = LocalWorkspace.current
    val classic = layout == WorkspaceLayout.CLASSIC
    val c = Skin.current
    val haptics = LocalHapticFeedback.current
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var order by rememberSaveable { mutableStateOf(LibraryOrder.RECENT) }
    var delete by remember { mutableStateOf<MeridianDb.BookRow?>(null) }
    val installed = vm.library.sizes.keys
    val offline = vm.offlineState
    val pinPending = classic || layout == WorkspaceLayout.RELAY
    val index = remember(pinPending, vm.myBooks, vm.rides, search, filter, installed, offline.routeKey, offline.kind, vm.incomingHandoff, order) {
        libraryIndex(vm.myBooks, vm.rides, filter, search, installed, offline, vm.incomingHandoff, order, pinPending)
    }
    val list = rememberLazyListState()
    var lastFilter by rememberSaveable { mutableStateOf("") }
    // LazyColumn preserves the previous first item by key when a panel is inserted above it.
    LaunchedEffect(layout, filter, search, order, index.handoff?.documentId, vm.initialized) {
        val current = "${layout.id}|${vm.initialized}|$filter|$search|$order|" + index.handoff?.documentId.orEmpty()
        if (lastFilter != current) list.scrollToItem(0)
        lastFilter = current
    }
    val export: (MeridianDb.BookRow) -> Unit = {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        vm.exportLibraryRow(it)
    }
    val open = vm.data.plan.portable.takeIf { !classic && vm.routeSaved && vm.current != null && !vm.working }
    val showFocus = !classic && filter == LibraryFilter.ALL && search.isBlank() && vm.initialized &&
        (layout == WorkspaceLayout.RELAY || order == LibraryOrder.RECENT)
    val featured = remember(index, open?.documentId, open?.manifestHash, layout, showFocus) {
        if (!showFocus || layout == WorkspaceLayout.RELAY || open == null) null
        else index.routes.firstOrNull { it.isOpenRevision(open.documentId, open.manifestHash) }
    }
    val otherRows = remember(index, featured) {
        if (featured == null) index.routes else index.routes.filterNot { it === featured }
    }
    val chooseFilter: (LibraryFilter) -> Unit = {
        if (filter != it) {
            filter = it
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    LibraryBackdrop {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(Modifier.fillMaxWidth().background(c.paper).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!classic) {
                    Mark("logo", c.green, 26)
                    Spacer(Modifier.width(6.dp))
                }
                Text("Meridian", fontSize = 21.sp, color = c.ink, fontWeight = FontWeight.Bold, letterSpacing = (-.7).sp)
                if (classic) Text("子午线", Modifier.padding(start = 5.dp), color = c.ink, fontSize = 18.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = .3.sp)
                Spacer(Modifier.width(7.dp))
                if (classic) LibraryLink(vm, onConnect, Modifier.weight(1f))
                else {
                    Spacer(Modifier.weight(1f))
                    if (layout != WorkspaceLayout.RELAY) {
                        IconButton(onClick = onConnect, modifier = Modifier.semantics {
                            contentDescription = "连接电脑，" + LinkCopy.statusShort(vm.linkState)
                        }) {
                            Mark("desktop", if (LinkCopy.isConnectedDot(vm.linkState)) c.green else c.muted, 20)
                        }
                    }
                    LibraryAction("新建路线", onNewRoute, icon = "plus")
                }
            }
            HomeSearch(search, { search = it }, order) { order = it }
            HorizontalDivider(color = Glass.current.hairline)
            LazyColumn(
                state = list, modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(if (classic) 11.dp else 6.dp)
            ) {
                val focus = index.focus
                val incoming = index.handoff
                if (!classic) item("filters") { FilterBar(filter, index.counts, chooseFilter) }
                if (showFocus) item("workspace-" + layout.id) {
                    LibraryFocus(vm, onManage, onImport, onStop)
                    if (featured != null) {
                        val ready = featured.offlineAvailable(installed, offline)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("当前路线", Modifier.weight(1f), color = c.muted, fontSize = 13.sp)
                            LibraryAction("发给码表", { export(featured) }, icon = "send")
                            EntryMenu(featured.title, { delete = featured }, prepare = if (ready) null else ({
                                vm.prepareCurrentOffline()
                                vm.showOfflineDetails = true
                            }))
                        }
                        HorizontalDivider(color = c.rule)
                    }
                }
                if (classic && (focus != null || incoming != null)) item("highlights") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (focus?.syncState == "pending") "待同步" else "来自电脑",
                            Modifier.weight(1f), color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        LibraryAction("新建路线", onNewRoute, icon = "plus")
                    }
                }
                if (focus != null) item("featured-" + focus.documentId) {
                    val view = { if (incoming != null) vm.acceptHandoff() else vm.openLibraryRow(focus) }
                    RouteTile(focus, true, installed, offline, view, { export(focus) }, { delete = focus },
                        { vm.openLibraryRow(focus,prepareOffline=true) })
                } else if (incoming != null) item("incoming-" + incoming.documentId) {
                    LibraryCard(focus = true, modifier = Modifier.clickable { vm.acceptHandoff() }) {
                        Text("电脑发来新路线", color = c.green, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(incoming.title, Modifier.padding(vertical = 8.dp), style = TabularStyle, color = c.ink,
                            fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        LibraryAction("接收并查看", vm::acceptHandoff, primary = true)
                    }
                }
                if (classic) item("filters") { FilterBar(filter, index.counts, chooseFilter) }
                if (classic && filter != LibraryFilter.RIDES && focus == null && incoming == null) item("routes") {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("路线", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(index.routes.size.toString(),
                            Modifier.padding(start = 7.dp).weight(1f), color = c.muted, style = TabularStyle, fontSize = 13.sp)
                        LibraryAction("新建路线", onNewRoute, icon = "plus")
                    }
                }
                items(otherRows, key = { "route-" + it.documentId }, contentType = { "route" }) { row ->
                    RouteTile(row, false, installed, offline, {
                        if (row.isOpenRevision(open?.documentId, open?.manifestHash)) vm.navigate(AppTab.MAP)
                        else vm.openLibraryRow(row)
                    }, { export(row) }, { delete = row }, { vm.openLibraryRow(row, prepareOffline = true) })
                }
                if (index.rides.isNotEmpty()) {
                    item("history") {
                        Text("历史骑行", Modifier.padding(top = 5.dp), color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                    items(index.rides, key = { "ride-" + it.id }, contentType = { "ride" }) { ride ->
                        RideListRow(ride, onPreview = { onPreviewRide(ride) })
                    }
                }
                if (index.routes.isEmpty() && index.rides.isEmpty() && focus == null && incoming == null && vm.initialized) {
                    item("empty") {
                        when {
                            search.isNotBlank() -> LibraryNoResults("没找到相关内容", "换个路线名称或城市试试", "search")
                            filter == LibraryFilter.RIDES -> LibraryNoResults("还没有骑行记录", "到「记录」导入一次骑行，轨迹会出现在这里。", "flag")
                            filter == LibraryFilter.COMPUTER -> LibraryNoResults("暂无电脑同步路线", "连接电脑后，你在电脑规划的路线会出现在这里。", "swap")
                            filter == LibraryFilter.OFFLINE -> LibraryNoResults("暂无离线路线", "在地图页打开一条路线，即可准备离线数据。", "layers")
                            classic -> LibraryNoResults("从一条路线开始", "新建路线，或连接电脑，把已经规划好的路线带在身边。")
                            else -> Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("还没有保存的路线", Modifier.weight(1f), color = c.muted, fontSize = 14.sp)
                                if (layout != WorkspaceLayout.RELAY) LibraryAction("导入文件", onImport, icon = "folder")
                            }
                        }
                    }
                }
            }
            if (classic || layout == WorkspaceLayout.EXPEDITION) OfflineFooter(vm, onManage)
        }
    }
    delete?.let { row ->
        AlertDialog(
            onDismissRequest = { delete = null },
            containerColor = c.paper,
            title = { Text("删除这条路线？", color = c.ink) },
            text = {
                val message = if (row.syncState == "isolated") "这会移除保存在本机的副本。" else "删除操作会在下次同步时传到电脑。"
                Text(message, color = c.muted)
            },
            confirmButton = { TextButton(onClick = { vm.deleteMyBook(row.documentId); delete = null }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text("取消", color = c.muted) } }
        )
    }
}

/** The route library shares one action menu. The leading information follows the current task. */
@Composable
private fun LibraryEntry(
    row: MeridianDb.BookRow, km: String, climb: String, ends: String, date: String, readyLabel: String,
    ready: Boolean, view: () -> Unit, export: () -> Unit, remove: () -> Unit, prepare: (() -> Unit)?
) {
    val c = Skin.current
    val layout = LocalWorkspace.current
    val title = row.title.ifBlank { "未命名路线" }
    val sections = (row.waypointCount - 1).coerceAtLeast(0)
    val sync = when (row.syncState) {
        "synced" -> "已同步"
        "pending" -> "待同步"
        "conflict" -> "保留副本"
        else -> "仅本机"
    }
    val secondary = when (layout) {
        WorkspaceLayout.ROADBOOK -> listOf(ends, "$km km")
        WorkspaceLayout.SUMMIT -> listOf("$km km", climb, if (row.steepCount > 0) "陡坡 ${row.steepCount} 处" else "")
        WorkspaceLayout.EXPEDITION -> listOf("$km km", readyLabel.ifBlank { "查看离线准备" })
        WorkspaceLayout.RELAY -> listOf(sync, "$km km", date)
        else -> listOf("$km km", climb, readyLabel)
    }.filter(String::isNotBlank).joinToString("  ·  ")
    Row(Modifier.fillMaxWidth().heightIn(min = 74.dp).clickable(onClickLabel = "打开路线", onClick = view),
        verticalAlignment = Alignment.CenterVertically) {
        when (layout) {
            WorkspaceLayout.ATLAS -> {
                if (row.miniature.size >= 4) MiniatureTrack(row.miniature, Modifier.size(58.dp))
                else Box(Modifier.size(58.dp), contentAlignment = Alignment.Center) { Mark("map", c.muted, 24) }
                Spacer(Modifier.width(12.dp))
            }
            WorkspaceLayout.ROADBOOK -> Column(Modifier.width(46.dp), horizontalAlignment = Alignment.Start) {
                Text(sections.toString(), color = c.green, style = TabularStyle, fontWeight = FontWeight.Bold, fontSize = 21.sp)
                Text("分段", color = c.muted, fontSize = 11.sp)
            }
            WorkspaceLayout.EXPEDITION -> {
                Mark(if (ready) "check" else "layers", if (ready) c.green else c.muted, 21)
                Spacer(Modifier.width(12.dp))
            }
            WorkspaceLayout.RELAY -> {
                Mark(when (row.syncState) {
                    "pending" -> "swap"
                    "synced" -> "desktop"
                    "conflict" -> "warning"
                    else -> "folder"
                }, if (row.syncState == "pending") c.green else c.muted, 20)
                Spacer(Modifier.width(12.dp))
            }
            else -> Unit
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(secondary, color = if (layout == WorkspaceLayout.SUMMIT) c.green else c.muted,
                style = TabularStyle, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (layout == WorkspaceLayout.SUMMIT && row.miniature.size >= 4) {
            MiniatureTrack(row.miniature, Modifier.padding(start = 8.dp).size(48.dp))
        }
        EntryMenu(title, remove, export, prepare.takeUnless { ready })
    }
    HorizontalDivider(color = c.rule)
}

@Composable
private fun EntryMenu(
    title: String, remove: () -> Unit, export: (() -> Unit)? = null, prepare: (() -> Unit)? = null
) {
    val c = Skin.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.semantics {
            contentDescription = "更多路线操作，$title"
        }) { Mark("more", c.muted, 19) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = c.paper) {
            if (export != null) DropdownMenuItem(text = { Text("发给码表", color = c.ink) }, leadingIcon = { Mark("send", c.green) },
                onClick = { expanded = false; export() })
            if (prepare != null) DropdownMenuItem(text = { Text("离线准备", color = c.ink) },
                leadingIcon = { Mark("layers", c.green) }, onClick = { expanded = false; prepare() })
            if (prepare != null || export != null) HorizontalDivider(color = c.rule)
            DropdownMenuItem(text = { Text("删除路线", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Mark("trash", MaterialTheme.colorScheme.error) }, onClick = { expanded = false; remove() })
        }
    }
}

@Composable
private fun HomeSearch(query: String, update: (String) -> Unit, order: LibraryOrder, sort: (LibraryOrder) -> Unit) {
    val c = Skin.current
    val focus = LocalFocusManager.current
    val shape = RoundedCornerShape(9.dp)
    var menu by remember { mutableStateOf(false) }
    BasicTextField(
        value = query, onValueChange = update,
        modifier = Modifier.fillMaxWidth().background(c.paper).padding(start = 16.dp, end = 16.dp, bottom = 12.dp).clip(shape)
            .background(c.panel.copy(alpha = .76f)).border(.85.dp, Glass.current.hairline, shape)
            .semantics { contentDescription = "搜索路线、城市、骑行记录" },
        textStyle = TabularStyle.copy(color = c.ink, fontSize = 15.sp),
        singleLine = true, cursorBrush = SolidColor(c.green),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })
    ) { field ->
        Row(Modifier.heightIn(min = 40.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark("search", c.muted, 19)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (query.isEmpty()) Text("搜索路线、城市、骑行记录", color = c.muted,
                    fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                field()
            }
            if (query.isNotEmpty()) IconButton(onClick = { update("") }, modifier = Modifier.semantics { contentDescription = "清空搜索" }) {
                Mark("close", c.muted, 17)
            } else Box {
                Box(Modifier.size(48.dp).clip(CircleShape).clickable { menu = true }
                    .semantics { contentDescription = "调整排序" }, contentAlignment = Alignment.Center) {
                    Mark("settings", if (order == LibraryOrder.RECENT) c.muted else c.green, 18)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = c.paper) {
                    for (choice in LibraryOrder.entries) DropdownMenuItem(
                        text = { Text(choice.title, color = if (order == choice) c.green else c.ink) },
                        onClick = { menu = false; sort(choice) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterBar(active: LibraryFilter, counts: Map<LibraryFilter,Int>, select: (LibraryFilter) -> Unit) {
    val c = Skin.current
    val g = Glass.current
    if (LocalWorkspace.current != WorkspaceLayout.CLASSIC) {
        val layout = LocalWorkspace.current
        val priority = when (layout) {
            WorkspaceLayout.EXPEDITION -> LibraryFilter.OFFLINE
            WorkspaceLayout.RELAY -> LibraryFilter.COMPUTER
            WorkspaceLayout.SUMMIT -> LibraryFilter.RIDES
            else -> null
        }
        val tabs = remember(priority) { (listOfNotNull(LibraryFilter.ALL, priority) + LibraryFilter.entries).distinct() }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            tabs.forEach { entry ->
                val chosen = active == entry
                Column(Modifier.clickable { select(entry) }.heightIn(min = 48.dp)) {
                    Box(Modifier.heightIn(min = 45.dp), contentAlignment = Alignment.Center) {
                        Text("${entry.title} ${counts.getValue(entry)}", color = if (chosen) c.green else c.muted,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium, fontSize = 14.sp,
                            style = TabularStyle)
                    }
                    Box(Modifier.width(24.dp).height(3.dp).background(if (chosen) c.green else Color.Transparent))
                }
            }
        }
        return
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        for (entry in LibraryFilter.entries) {
            val chosen = entry == active
            val fill by animateColorAsState(if (chosen) c.green.copy(alpha = .14f) else c.paper.copy(alpha = .74f),
                animationSpec = spring(dampingRatio = .87f, stiffness = 580f), label = "libraryFilter")
            Box(Modifier.clip(CircleShape).clickable { select(entry) }.padding(vertical = 3.dp)) {
                Text(entry.title + " (" + counts.getValue(entry) + ")", style = TabularStyle, color = if (chosen) c.green else c.ink,
                    modifier = Modifier.background(fill, CircleShape)
                        .border(.8.dp, if (chosen) c.green.copy(alpha = .45f) else g.hairline, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    fontSize = 12.sp, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun RouteTile(
    row: MeridianDb.BookRow, focus: Boolean, installed: Set<String>, offline: OfflineRouteState,
    view: () -> Unit, export: () -> Unit, remove: () -> Unit, prepare:(()->Unit)?=null
) {
    val c = Skin.current
    val layout = LocalWorkspace.current
    val offlineReady = row.offlineAvailable(installed, offline)
    val active = row.offlineKey.isNotBlank() && offline.routeKey == row.offlineKey
    val pending = row.syncState == "pending"
    val readyLabel = when {
        offlineReady -> "离线可用"
        active && offline.kind != OfflineStateKind.IDLE -> offline.caption
        else -> ""
    }
    var menu by remember { mutableStateOf(false) }
    val km = remember(row.distanceM) { String.format(Locale.US, "%.2f", row.distanceM / 1000) }
    val climb = row.ascentM?.let { (if (row.partialElevation) "已知 " else "") + (if (it > 0) "+" else "") + it.toInt() + " m" } ?: "—"
    val ends = listOf(row.startLabel, row.endLabel).filter { it.isNotBlank() }.joinToString(" → ")
    val date = remember(row.updatedAtMs) { updatedLabel(row.updatedAtMs) }
    if (!focus && layout != WorkspaceLayout.CLASSIC) {
        LibraryEntry(row, km, climb, ends, date, readyLabel, offlineReady, view, export, remove, prepare)
        return
    }
    val banner: (@Composable RowScope.() -> Unit)? = if (!focus || (layout == WorkspaceLayout.RELAY && pending)) null else {
        {
            Mark(if (pending) "swap" else "check", c.green, 16)
            val stamp = if (date.isEmpty()) "" else "（$date）"
            Text(if (pending) "有本地改动待同步" else "电脑最新同步$stamp",
                Modifier.weight(1f).padding(start = 5.dp), style = TabularStyle,
                color = c.green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (readyLabel.isNotEmpty()) Text(readyLabel, color = c.muted, fontSize = 12.sp, style = TabularStyle)
        }
    }
    LibraryCard(focus, Modifier.clickable(onClick = view), banner) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(row.title.ifBlank { "未命名路线" }, color = c.ink, fontSize = if (focus) 18.sp else 16.sp,
                    fontWeight = FontWeight.Bold, style = TabularStyle, maxLines = if (focus) 2 else 1, overflow = TextOverflow.Ellipsis)
                val sections = (row.waypointCount - 1).coerceAtLeast(0)
                val subtitle = if (ends.isBlank()) "$sections 段" else "$ends  ·  $sections 段"
                if (focus || layout == WorkspaceLayout.ROADBOOK) Text(subtitle, color = c.muted, fontSize = 12.sp, style = TabularStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val details = when {
                    layout == WorkspaceLayout.SUMMIT -> "爬升 $climb  ·  $km km"
                    focus || date.isBlank() -> "$km km  ·  $climb"
                    else -> "$km km  ·  $climb  ·  $date"
                }
                Text(details, color = if (focus) c.ink else c.muted, fontSize = if (focus) 15.sp else 13.sp,
                    style = TabularStyle, fontWeight = if (focus) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            MiniatureTrack(row.miniature, Modifier.size(if (focus) 66.dp else 56.dp))
        }
        Spacer(Modifier.height(if (focus) 8.dp else 4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (focus) LibraryAction("查看路线", view, primary = true)
            else {
                val status = when (row.syncState) {
                    "synced" -> "电脑同步"
                    "pending" -> "待同步"
                    "conflict" -> "保留副本"
                    else -> "仅本机"
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (readyLabel.isNotBlank()) Row(
                        Modifier.background(if (offlineReady) c.pale else c.panel, CircleShape)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (offlineReady) Mark("check", c.green, 12)
                        Text(readyLabel, color = if (offlineReady) c.green else c.muted,
                            style = TabularStyle, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(status, Modifier.background(c.panel, CircleShape).padding(horizontal = 7.dp, vertical = 3.dp),
                        color = c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (focus) {
                if(!offlineReady && prepare!=null) TextButton(onClick=prepare,contentPadding=PaddingValues(horizontal=5.dp)){
                    Text("离线准备",fontSize=12.sp)
                }
                Spacer(Modifier.weight(1f))
            }
            LibraryAction("发给码表", export, icon = if(focus) null else "send")
            Box {
                Box(Modifier.size(40.dp).clip(CircleShape).clickable { menu = true }
                    .semantics { contentDescription = "更多路线操作" }, contentAlignment = Alignment.Center) {
                    Mark("more", c.muted, 17)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = c.paper) {
                    DropdownMenuItem(text = { Text("删除路线", color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; remove() })
                }
            }
        }
    }
}

@Composable
private fun OfflineFooter(vm: Planner, onManage: () -> Unit) {
    val c = Skin.current
    val lib = vm.library
    val portion = storageFraction(lib.usageBytes, lib.limitMiB * 1048576L)
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(c.paper.copy(alpha = .85f)).clickable(onClick = onManage)
        .padding(horizontal = 18.dp, vertical = 9.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val label = if (vm.autoPrewarmWifi) "Wi-Fi 自动准备已开启" else "Wi-Fi 自动准备已关闭"
            Text("路网 " + bytesLabel(lib.usageBytes) + " / " + tileLimitLabel(lib.limitMiB) +
                "  ·  底图 " + bytesLabel(vm.offlinePreparer.cachedMapBytes) + "\n" + label,
                Modifier.weight(1f), style = TabularStyle, color = c.muted, fontSize = 11.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Mark("settings", c.green, 14)
            Text("管理", color = c.green, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(7.dp))
        Box(Modifier.fillMaxWidth().height(3.dp).background(Glass.current.slotBg, CircleShape)) {
            Box(Modifier.fillMaxWidth(portion).fillMaxHeight().background(c.green, CircleShape))
        }
    }
}
