package cn.meridian.pocket

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.gson.Gson
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val alias="meridian.amap.v1"
internal class SavedProfileIds(context: Context) : ProfileIds {
    // Only remote profile handles belong to this store. Never remove route books or RD5 files.
    private val prefs by lazy {
        val store = context.getSharedPreferences("routing-profiles", Context.MODE_PRIVATE)
        val version = context.assets.open("engine.txt").bufferedReader().use { sha(it.readText()) }
        if (store.getString("inputs", null) != version)
            store.edit().clear().putString("inputs", version).apply()
        store
    }
    override fun lookup(key: String): String? {
        val age = System.currentTimeMillis() - prefs.getLong("$key.time", 0L)
        return if (age in 0 until 24 * 3600_000L) prefs.getString(key, null) else null
    }
    override fun put(key: String, name: String?) {
        val edit = prefs.edit()
        if (name == null) edit.remove(key).remove("$key.time")
        else edit.putString(key, name).putLong("$key.time", System.currentTimeMillis())
        edit.apply()
    }
}

class Preferences(context:Context) {
    private val prefs=context.getSharedPreferences("meridian",Context.MODE_PRIVATE)
    private val gson=Gson()
    var dark:Boolean
        get()=prefs.getBoolean("dark",false)
        set(value){prefs.edit().putBoolean("dark",value).apply()}
    var hillshade:Boolean
        get()=prefs.getBoolean("hillshade",true)
        set(value){prefs.edit().putBoolean("hillshade",value).apply()}
    var exportFormat:String
        get()=prefs.getString("export_format","fit")?.takeIf { it=="gpx" } ?: "fit"
        set(value){prefs.edit().putString("export_format",value).apply()}
    var basemapId:BasemapId
        get()=BasemapId.fromId(prefs.getString("basemap_id",BasemapId.OSM.id))
        set(value){prefs.edit().putString("basemap_id",value.id).apply()}
    var customTileUrl:String
        get()=prefs.getString("custom_tile_url","").orEmpty()
        set(value){prefs.edit().putString("custom_tile_url",value.trim()).apply()}
    var heatmapTileUrl:String
        get()=prefs.getString("heatmap_tile_url","").orEmpty()
        set(value){prefs.edit().putString("heatmap_tile_url",value.trim()).apply()}
    var showAlternatives:Boolean
        get()=prefs.getBoolean("show_alternatives",true)
        set(value){prefs.edit().putBoolean("show_alternatives",value).apply()}
    var showContours:Boolean
        get()=prefs.getBoolean("show_contours",false)
        set(value){prefs.edit().putBoolean("show_contours",value).apply()}
    var showHeatmap:Boolean
        get()=prefs.getBoolean("show_heatmap",false)
        set(value){prefs.edit().putBoolean("show_heatmap",value).apply()}
    var desktopInputMode:Boolean
        get()=prefs.getBoolean("desktop_input_mode",DesktopPointerMath.isLikelyEmulator())
        set(value){prefs.edit().putBoolean("desktop_input_mode",value).apply()}
    var autoPrewarmWifi:Boolean
        get()=prefs.getBoolean("auto_prewarm_wifi",true)
        set(value){prefs.edit().putBoolean("auto_prewarm_wifi",value).apply()}
    fun readCachedStartupCity(nowMs:Long=System.currentTimeMillis()):Place? {
        val saved=prefs.getLong("ip_city_at",0L)
        if(saved<=0L || nowMs-saved>24L*60*60*1000)return null
        val lon=prefs.getFloat("ip_city_lon",Float.NaN).toDouble()
        val lat=prefs.getFloat("ip_city_lat",Float.NaN).toDouble()
        if(!lon.isFinite() || !lat.isFinite() || kotlin.math.abs(lon)>180.0 || kotlin.math.abs(lat)>85.05 || (lon==0.0 && lat==0.0))return null
        return Place(kotlin.math.round(lon*100.0)/100.0, kotlin.math.round(lat*100.0)/100.0)
    }
    fun writeCachedStartupCity(p:Place,nowMs:Long=System.currentTimeMillis()) {
        val lon=(kotlin.math.round(p.lon*100.0)/100.0).toFloat()
        val lat=(kotlin.math.round(p.lat*100.0)/100.0).toFloat()
        prefs.edit().putFloat("ip_city_lon",lon).putFloat("ip_city_lat",lat).putLong("ip_city_at",nowMs).apply()
    }
    fun clearCachedStartupCity() {
        prefs.edit().remove("ip_city_lon").remove("ip_city_lat").remove("ip_city_at").apply()
    }
    fun readPolicy():Policy=runCatching {
        val json=prefs.getString("gate",null)
        if(json==null && !File(contextDir,"policy.set").exists())return Policy()
        val obj=com.google.gson.JsonParser.parseString(requireNotNull(json)).asJsonObject
        require(obj["strict"].asJsonPrimitive.isBoolean && obj["zones"].isJsonArray)
        obj.getAsJsonArray("zones").forEach {
            val c=it.asJsonObject.getAsJsonObject("center")
            require(c["lon"].asJsonPrimitive.isNumber && c["lat"].asJsonPrimitive.isNumber)
        }
        gson.fromJson(json,Policy::class.java).also { p->
            require(p.zones!=null && p.zones.all(Zone::valid) && (p.backup.isEmpty()||validNode(p.backup)))
        }
    }.getOrElse {Policy(true,null)}
    private val contextDir=context.filesDir
    private fun key(create:Boolean):SecretKey {
        val keystore=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (keystore.getKey(alias,null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun readKey():String {
        val text=prefs.getString("amap",null)?:return ""
        val raw=Base64.decode(text,Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,raw.copyOfRange(0,12)))
        return String(cipher.doFinal(raw,12,raw.size-12),Charsets.UTF_8)
    }
    fun write(policy:Policy,replaceKey:String?) {
        require(policy.zones?.all(Zone::valid)==true)
        val edit=prefs.edit()
        if(replaceKey!=null){
            if(replaceKey.isBlank()) edit.remove("amap") else {
                val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE,key(true))
                val value=cipher.iv+cipher.doFinal(replaceKey.trim().toByteArray())
                edit.putString("amap",Base64.encodeToString(value,Base64.NO_WRAP))
            }
        }
        File(contextDir,"policy.set").createNewFile()
        check(edit.putString("gate",gson.toJson(policy)).commit())
    }
    fun readPairedDesktop():PairedDesktop?=runCatching {
        val text=prefs.getString("paired_desktop",null)?:return null
        val raw=Base64.decode(text,Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,raw.copyOfRange(0,12)))
        val json=String(cipher.doFinal(raw,12,raw.size-12),Charsets.UTF_8)
        gson.fromJson(json,PairedDesktop::class.java)?.takeIf {
            it.deviceId.isNotBlank() && it.certSha256.length==64 && it.authToken.isNotBlank() && it.port in 1..65535
        }
    }.getOrNull()
    fun writePairedDesktop(desktop:PairedDesktop?) {
        val edit=prefs.edit()
        if(desktop==null) edit.remove("paired_desktop")
        else {
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,key(true))
            val value=cipher.iv+cipher.doFinal(gson.toJson(desktop).toByteArray(Charsets.UTF_8))
            edit.putString("paired_desktop",Base64.encodeToString(value,Base64.NO_WRAP))
        }
        edit.commit()
    }
    fun readOrCreateDeviceId():String {
        val existing=prefs.getString("mobile_device_id",null)
        if(!existing.isNullOrBlank()) return existing
        val created="mob_"+java.util.UUID.randomUUID().toString().replace("-","").take(12)
        prefs.edit().putString("mobile_device_id",created).apply()
        return created
    }
}

internal object DraftCodec{
    private val gson=Gson()
    fun encode(board:Board):ByteArray=ByteArrayOutputStream().use{ out->
        GZIPOutputStream(out).bufferedWriter().use { gson.toJson(board,it) }
        out.toByteArray()
    }
    fun decode(bytes:ByteArray):Board{
        @Suppress("USELESS_CAST")
        fun cleanPlan(p:Plan)=Plan(
            pins=(p.pins as List<Pin>?).orEmpty(),
            title=(p.title as String?).orEmpty().ifBlank { "我的骑行路线" },
            mode=(p.mode as Strategy?) ?: Strategy.MAIN,
            portable=p.portable,
            legModes=p.legModes,
            avoid=(p.avoid as List<AvoidPoint>?).orEmpty(),
            cues=(p.cues as List<CuePoint>?).orEmpty(),
            directLegs=(p.directLegs as Set<Int>?).orEmpty(),
            dismissedRisks=(p.dismissedRisks as Set<String>?).orEmpty()
        )
        @Suppress("USELESS_CAST")
        fun verified(track:Track, plan:Plan):Track {
            val nodes=(track.nodes as List<Place>?).orEmpty()
            val unknown=(track.unknownEdges as Set<Int>?).orEmpty()
            val spans=(track.spans as List<Span>?).orEmpty()
            val roads=(track.roads as Roads?) ?: Roads()
            val src=(track.source as Provider?) ?: Provider.LOCAL
            val rawRisks=(track.risks as List<RouteRisk>?).orEmpty()
            fun restore(cuts: List<Int>?) = Track(nodes,track.via,unknown,src,spans,roads,cuts,
                originals = track.originals, legSources=track.legSources, extraRisks = rawRisks.filter {
                    it.imported || it.kind == "contraflow" || it.kind == "road-access" ||
                        it.access == "unverified" || it.access == "prohibited"
                })
            return try {
                restore(track.verifiedBreaks)
            } catch (e: LegTooLong) {
                // Older drafts may have lost the stop indices. Recover only real, ordered stops
                // on the stored geometry. Track validates each resulting distance again.
                val stops = plan.visible
                if (!track.verifiedBreaks.isNullOrEmpty() || stops.size < 3 || stops.size > 4096 ||
                    stops.size.toLong() * nodes.size > 50_000_000L) throw e
                val cuts = match(nodes, stops.map { it.point }).drop(1).dropLast(1).map {
                    if (it.fraction > .5) it.end else it.end - 1
                }
                restore(cuts).takeIf { it.verifiedStopIndices(plan) != null } ?: throw e
            }
        }
        val b=GZIPInputStream(bytes.inputStream()).bufferedReader().use { gson.fromJson(it,Board::class.java) }
        val safePlan=cleanPlan(b.plan)
        require(safePlan.points.all{it.lon in -180.0..180.0 && it.lat in -90.0..90.0})
        return b.copy(
            plan=safePlan,
            route=b.route?.let { verified(it,safePlan) },
            other=b.other?.let { choice -> cleanPlan(choice.plan).let { Choice(it,verified(choice.line,it)) } },
            amap=b.amap?.let { choice -> cleanPlan(choice.plan).let { Choice(it,verified(choice.line,it)) } }
        )
    }
}
object MeridianMigrations {
    const val CREATE_BOOKS_SQL = """
        CREATE TABLE IF NOT EXISTS books (
            documentId TEXT NOT NULL PRIMARY KEY,
            manifestSha256 TEXT NOT NULL,
            parentManifestSha256 TEXT,
            title TEXT NOT NULL,
            revision INTEGER NOT NULL,
            updatedAtMs INTEGER NOT NULL,
            distanceM REAL NOT NULL,
            waypointCount INTEGER NOT NULL,
            syncState TEXT NOT NULL,
            deleted INTEGER NOT NULL,
            filePath TEXT NOT NULL,
            conflictOf TEXT
        )
    """
    const val CREATE_RIDES_SQL = """
        CREATE TABLE IF NOT EXISTS rides (
            id TEXT NOT NULL PRIMARY KEY,
            rawSha256 TEXT NOT NULL,
            startTimeMs INTEGER NOT NULL,
            durationS INTEGER NOT NULL,
            distanceM REAL NOT NULL,
            ascentM REAL,
            sourceFormat TEXT NOT NULL,
            sourceApp TEXT,
            rawPath TEXT NOT NULL,
            previewPolyline TEXT NOT NULL,
            syncState TEXT NOT NULL,
            importedAtMs INTEGER NOT NULL,
            deletedAtMs INTEGER
        )
    """
    const val CREATE_RIDES_SHA_INDEX_SQL = """
        CREATE UNIQUE INDEX IF NOT EXISTS index_rides_rawSha256 ON rides (rawSha256)
    """
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(CREATE_BOOKS_SQL)
        }
    }
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(CREATE_RIDES_SQL)
            db.execSQL(CREATE_RIDES_SHA_INDEX_SQL)
        }
    }
    internal val ADD_SUMMARY_COLUMNS = buildList {
        add("ALTER TABLE books ADD COLUMN ascentM REAL")
        for (field in listOf("partialElevation", "steepCount", "offlineReady", "newFromDesktop")) {
            add("ALTER TABLE books ADD COLUMN $field INTEGER NOT NULL DEFAULT 0")
        }
        for (field in listOf("previewPolyline", "startLabel", "endLabel", "regions", "tileNames", "offlineKey")) {
            add("ALTER TABLE books ADD COLUMN $field TEXT NOT NULL DEFAULT ''")
        }
        add("ALTER TABLE rides ADD COLUMN mapPolyline TEXT NOT NULL DEFAULT ''")
        add("ALTER TABLE rides ADD COLUMN title TEXT NOT NULL DEFAULT ''")
    }
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            ADD_SUMMARY_COLUMNS.forEach { db.execSQL(it) }
            db.execSQL("UPDATE rides SET mapPolyline=previewPolyline")
            db.query("SELECT id,mapPolyline FROM rides WHERE mapPolyline<>'' ORDER BY id").use { rows ->
                while (rows.moveToNext()) {
                    val preview = LibraryPreview.compact(rows.getString(1))
                    db.execSQL("UPDATE rides SET previewPolyline=? WHERE id=?", arrayOf(preview, rows.getString(0)))
                }
            }
        }
    }
}

class Repository(context:Context){
    private val db=Room.databaseBuilder(context,MeridianDb::class.java,"meridian.db")
        .addMigrations(MeridianMigrations.MIGRATION_1_2, MeridianMigrations.MIGRATION_2_3, MeridianMigrations.MIGRATION_3_4)
        .build()
    private val folder=File(context.filesDir,"route-copies")
    private val booksFolder=File(context.filesDir,"synced-books")
    private val marker="file:".toByteArray()
    private fun largeRef(bytes:ByteArray)=if(bytes.size==69 && bytes.take(5).toByteArray().contentEquals(marker))
        String(bytes,5,64,Charsets.US_ASCII).takeIf{it.matches(Regex("[0-9a-f]{64}"))} else null
    private fun persist(bytes:ByteArray,ext:String):String {
        folder.mkdirs()
        val id=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val file=File(folder,id+ext)
        if(file.exists())return id
        val temp=File.createTempFile("copy-",".tmp",folder)
        try{
            temp.outputStream().use{it.write(bytes);it.fd.sync()}
            check(temp.renameTo(file))
        }finally{temp.delete()}
        return id
    }
    fun read()=db.storage().read()?.data?.let { row->
        DraftCodec.decode(largeRef(row)?.let{File(folder,"$it.large").readBytes()} ?:row)
    }
    fun save(board:Board) {
        val old=db.storage().read()?.data?.let(::largeRef)
        val payload=DraftCodec.encode(board)
        val id=if(payload.size>1400000)persist(payload,".large") else null
        db.storage().save(MeridianDb.DraftRow().apply{data=if(id!=null)marker+id.toByteArray() else payload})
        if(old!=null && old!=id)File(folder,"$old.large").delete()
    }
    fun activate(before:Board,next:Board){
        if(before.plan.pins.isNotEmpty())persist(DraftCodec.encode(before),".branch")
        save(next)
    }
    fun copies()=folder.listFiles()?.filter{it.extension=="branch"}?.sortedByDescending{it.lastModified()}.orEmpty()
    fun listBooks():List<MeridianDb.BookRow> = db.books().listActive().onEach {
        it.miniature = LibraryPreview.project(it.previewPolyline)
    }
    fun markBookOpened(row: MeridianDb.BookRow) = db.books().opened(row.documentId, row.manifestSha256)
    fun markOfflineReady(routeKey: String) {
        if (routeKey.isNotBlank()) db.books().markOfflineReady(routeKey)
    }
    fun resetOfflineReady() = db.books().resetOfflineReady()
    fun backfillBookSummaries(): Boolean {
        var changed = false
        for (old in db.books().missingSummaries()) {
            if(old.filePath.endsWith(".relay"))continue
            val raw = readBookBytes(old.filePath) ?: continue
            val board = runCatching { Portable.read(raw.inputStream()) }.getOrNull() ?: continue
            val summary = describeLibraryRoute(board, ::find) ?: continue
            db.runInTransaction {
                val current = db.books().findById(old.documentId) ?: return@runInTransaction
                if (current.deleted != 0 || current.filePath != old.filePath || current.previewPolyline.isNotEmpty()) return@runInTransaction
                summary.writeTo(current)
                db.books().upsert(current)
                changed = true
            }
        }
        return changed
    }
    fun listSyncSummaries():List<SyncBookSummary> = db.books().listAll().filter { it.canSync() }.map { row ->
        SyncBookSummary(
            documentId=row.documentId,
            title=row.title,
            revision=row.revision,
            manifestSha256=row.manifestSha256,
            parentManifestSha256=row.parentManifestSha256,
            updatedAtMs=row.updatedAtMs,
            distanceM=row.distanceM,
            waypointCount=row.waypointCount,
            deleted=row.deleted != 0
        )
    }
    fun findBook(documentId:String):MeridianDb.BookRow? = db.books().findById(documentId)
    fun readBookBytes(filePath:String):ByteArray? = runCatching {
        val f=File(filePath)
        if(f.exists() && f.isFile && f.length()<=16L*1024*1024) f.readBytes() else null
    }.getOrNull()
    fun upsertBook(
        documentId:String,
        title:String,
        revision:Int,
        manifestSha256:String,
        parentManifestSha256:String?,
        distanceM:Double,
        waypointCount:Int,
        bytes:ByteArray,
        syncState:String,
        updatedAtMs:Long=System.currentTimeMillis(),
        conflictOf:String?=null,
        board:Board?=null,
        expected:BookSnapshot?=null,
        relay:List<Board> = emptyList()
    ):MeridianDb.BookRow {
        val details = if(relay.isEmpty())describeLibraryRoute(board ?: Portable.read(bytes.inputStream()), ::find)
            else relaySummary(relay)
        val path=persistBookFile(booksFolder,bytes,relay.isNotEmpty())
        return MeridianDb.BookRow().apply {
            this.documentId=documentId
            this.manifestSha256=manifestSha256
            this.parentManifestSha256=parentManifestSha256
            this.title=title
            this.revision=revision
            this.updatedAtMs=updatedAtMs
            this.distanceM=distanceM
            this.waypointCount=waypointCount
            this.syncState=syncState
            this.deleted=0
            this.filePath=path
            this.conflictOf=conflictOf
        }.also { row ->
            details?.writeTo(row)
            db.runInTransaction {
                val old = db.books().findById(documentId)
                expected?.checkCurrent(old)
                row.offlineReady = old?.offlineReady == true && old.offlineKey == row.offlineKey
                row.newFromDesktop = syncState == "synced" &&
                    (old == null || old.manifestSha256 != manifestSha256 || old.newFromDesktop)
                db.books().upsert(row)
            }
        }
    }
    fun markBookSynced(documentId:String, remote:SyncBookSummary) {
        db.runInTransaction {
            val row=db.books().findById(documentId) ?: return@runInTransaction
            if (row.deleted != 0 || row.syncState == "isolated" || row.manifestSha256 != remote.manifestSha256) {
                return@runInTransaction
            }
            row.parentManifestSha256=remote.parentManifestSha256
            row.revision=remote.revision
            row.updatedAtMs=remote.updatedAtMs
            row.syncState="synced"
            db.books().upsert(row)
        }
    }
    fun softDeleteBook(documentId:String, nowMs:Long=System.currentTimeMillis(),expected:BookSnapshot?=null) {
        db.runInTransaction {
            expected?.checkCurrent(db.books().findById(documentId))
            db.books().markDeleted(documentId, nowMs)
        }
    }
    fun hardDeleteBook(documentId:String) {
        db.books().deleteById(documentId)
    }
    fun listActiveRides():List<MeridianDb.RideRow> = db.rides().listActive().onEach {
        it.miniature = LibraryPreview.project(it.previewPolyline)
    }
    fun rideForMap(id:String):MeridianDb.RideRow? = db.rides().findById(id)?.takeIf {
        it.deletedAtMs == null
    }?.apply { if (mapPolyline.isNotEmpty()) previewPolyline = mapPolyline }
    internal fun activeRideMetadata():List<MeridianDb.RideRow> = db.rides().listActive()
    fun listAllRides():List<MeridianDb.RideRow> = db.rides().listAll()
    fun findRideBySha(sha256:String):MeridianDb.RideRow? = db.rides().findBySha(sha256)
    fun upsertRide(row:MeridianDb.RideRow) { db.rides().upsert(row) }
    fun setRideSyncState(id:String, state:String) { db.rides().setSyncState(id, state) }
    fun clearRideRawPath(id:String) { db.rides().clearRawPath(id) }
    fun softDeleteRide(id:String, nowMs:Long=System.currentTimeMillis()) { db.rides().markDeleted(id, nowMs) }
    fun find(p:Place)=db.storage().find(bucket(p))?.let { Address(it.title,it.subtitle) }
    fun persist(p:Place,name:Address){
        val id=bucket(p)
        db.storage().cache(MeridianDb.Area().apply{
            bucket=id;title=name.title;subtitle=name.subtitle;updated=System.currentTimeMillis()
        })
        db.storage().trim()
    }
    fun close()=db.close()
}

internal fun persistBookFile(booksFolder:File,bytes:ByteArray,relay:Boolean=false):String {
        booksFolder.mkdirs()
        val id=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val target=File(booksFolder,if(relay)"$id.relay" else "$id.meridian")
        if(!target.exists()){
            val tmp=File.createTempFile("book-",".tmp",booksFolder)
            try {
                tmp.outputStream().use { it.write(bytes); it.fd.sync() }
                check(tmp.renameTo(target))
            } finally { tmp.delete() }
        }
        return target.absolutePath
    }
