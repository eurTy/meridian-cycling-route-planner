package cn.meridian.pocket

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PublicCopyTest {
    private val banned = listOf(
        ".meridian", ".rd5", "RD5", "MiB", "WGS-84", "GCJ-02", "BRouter",
        "引擎", "路书", "重算", "证书", "指纹", "SHA", "IP", "端口", "token", "mDNS",
        "HTTP", "Exception", "failed", "走廊", "瓦片"
    )

    private val literal = Regex("\"((?:\\\\.|[^\"\\\\])*)\"")
    private val interpolation = Regex("""\$\{[^}]*}|\$[A-Za-z_]\w*""")
    private val log = Regex("""\bLog\.[a-z]\(""")

    private fun internalValue(file: String, code: String, value: String): Boolean {
        if (value == "SHA-256" && "MessageDigest.getInstance(" in code) return true
        return when (file) {
            "Assets.kt" -> value == ".rd5" && "endsWith(" in code
            "Segments.kt" -> value == ".rd5" && "abs(south)" in code || code.startsWith("private val rd5Name = Regex(")
            "SegmentsStore.kt" -> value == "limitMiB" && ("obj.get(" in code || "addProperty(" in code)
            "RideInbox.kt" -> value == "failed" && "store.setSyncState(" in code
            "Storage.kt" -> value == ".meridian" && "File(booksFolder," in code
            "SyncClient.kt" -> value == "application/vnd.meridian.route+zip" && ".toMediaType()" in code
            "RouteLibraryWriter.kt" -> code.startsWith("private val internalFile = Regex(") ||
                code.startsWith("private val technicalError = Regex(") || code.startsWith(".replace(")
            else -> false
        }
    }

    @Test fun scanAllClientScreensAndStatusProducers() {
        val root = File("src/main/java")
        val files = root.walkTopDown().filter { it.extension == "kt" || it.extension == "java" }.toList()
        val names = files.map { it.name }.toSet()
        assertTrue(names.containsAll(setOf("PortableReader.kt", "Planner.kt", "MainActivity.kt", "UI.kt",
            "OfflineModels.kt", "SegmentsSheet.kt", "HomeTabScreen.kt", "MapTabScreen.kt", "SettingsSheet.kt")))
        val findings = mutableListOf<String>()
        for (file in files) {
            file.readLines().forEachIndexed { index, raw ->
                val code = raw.trim().substringBefore("; //")
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) return@forEachIndexed
                val beforeLog = code.take(log.find(code)?.range?.first ?: code.length)
                for (match in literal.findAll(beforeLog)) {
                    val value = interpolation.replace(match.groupValues[1], "")
                    if (internalValue(file.name, code, value)) continue
                    val term = banned.firstOrNull { value.contains(it) } ?: continue
                    findings += file.name + ":" + (index + 1) + " · " + term
                }
            }
        }
        assertTrue(findings.joinToString("\n"), findings.isEmpty())
    }

    @Test fun dynamicStatusErrorsAndOfflineAreasAreHumanReadable() {
        val labels = banned.map { publicNotice("遇到" + it + "异常") } +
            listOf(offlineAreaLabel("E115_N25.rd5"), offlineAreaLabel("W5_S10.rd5"),
                offlineAreaLabel("prewarm"), bytesLabel(512L * 1024 * 1024)) +
            SUPPORTED_TILE_LIMITS_MIB.map(::tileLimitLabel) +
            OfflineStateKind.entries.map { OfflineCopy.label(OfflineRouteState(it, 54)) } +
            Strategy.entries.map { it.title }
        for (label in labels) {
            for (term in banned) assertFalse(label + " · " + term, label.contains(term))
        }
        assertEquals("115–120°E · 25–30°N", offlineAreaLabel("E115_N25.rd5"))
        assertEquals("0–5°W · 5–10°S", offlineAreaLabel("W5_S10.rd5"))
        assertEquals("暂时无法完成，请检查连接后重试", publicNotice("网络Exception异常"))
        assertEquals("还需 35 MB", publicNotice("还需 35 MiB"))
        assertEquals("当前路线已可离线使用", publicNotice("当前路线已可离线使用"))
    }
}
