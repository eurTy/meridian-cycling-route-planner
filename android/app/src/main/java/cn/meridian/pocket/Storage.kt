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
class Preferences(context:Context) {
    private val prefs=context.getSharedPreferences("meridian",Context.MODE_PRIVATE)
    private val gson=Gson()
    var dark:Boolean
        get()=prefs.getBoolean("dark",false)
        set(value){prefs.edit().putBoolean("dark",value).apply()}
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
        fun verified(track:Track):Track {
            val nodes=(track.nodes as List<Place>?).orEmpty()
            val unknown=(track.unknownEdges as Set<Int>?).orEmpty()
            val spans=(track.spans as List<Span>?).orEmpty()
            val roads=(track.roads as Roads?) ?: Roads()
            val src=(track.source as Provider?) ?: Provider.LOCAL
            val rawRisks=(track.risks as List<RouteRisk>?).orEmpty()
            val tmp=Track(nodes,track.via,unknown,src,spans,roads,track.verifiedBreaks,rawRisks)
            return if(rawRisks.isNotEmpty()) tmp
            else Track(nodes,track.via,unknown,src,spans,roads,track.verifiedBreaks,
                RiskAudit.analyze(tmp.nodes,tmp.along,tmp.spans,tmp.unknownEdges))
        }
        val b=GZIPInputStream(bytes.inputStream()).bufferedReader().use { gson.fromJson(it,Board::class.java) }
        val safePlan=cleanPlan(b.plan)
        require(safePlan.points.all{it.lon in -180.0..180.0 && it.lat in -90.0..90.0})
        return b.copy(
            plan=safePlan,
            route=b.route?.let(::verified),
            other=b.other?.let{it.copy(plan=cleanPlan(it.plan), line=verified(it.line))},
            amap=b.amap?.let{it.copy(plan=cleanPlan(it.plan), line=verified(it.line))}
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
}

class Repository(context:Context){
    private val db=Room.databaseBuilder(context,MeridianDb::class.java,"meridian.db")
        .addMigrations(MeridianMigrations.MIGRATION_1_2, MeridianMigrations.MIGRATION_2_3)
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
    private fun persistBookFile(bytes:ByteArray):String {
        booksFolder.mkdirs()
        val id=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val target=File(booksFolder,"$id.meridian")
        if(!target.exists()){
            val tmp=File.createTempFile("book-",".tmp",booksFolder)
            try {
                tmp.outputStream().use { it.write(bytes); it.fd.sync() }
                check(tmp.renameTo(target))
            } finally { tmp.delete() }
        }
        return target.absolutePath
    }
    fun listBooks():List<MeridianDb.BookRow> = db.books().listAll().filter { it.deleted == 0 }
    fun listSyncSummaries():List<SyncBookSummary> = db.books().listAll().map { row ->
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
        conflictOf:String?=null
    ):MeridianDb.BookRow {
        val path=persistBookFile(bytes)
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
        }.also { db.books().upsert(it) }
    }
    fun markBookSynced(documentId:String, remote:SyncBookSummary) {
        val row=db.books().findById(documentId) ?: return
        row.manifestSha256=remote.manifestSha256
        row.parentManifestSha256=remote.parentManifestSha256
        row.revision=remote.revision
        row.updatedAtMs=remote.updatedAtMs
        row.syncState="synced"
        db.books().upsert(row)
    }
    fun softDeleteBook(documentId:String, nowMs:Long=System.currentTimeMillis()) {
        db.books().markDeleted(documentId, nowMs)
    }
    fun hardDeleteBook(documentId:String) {
        db.books().deleteById(documentId)
    }
    fun listActiveRides():List<MeridianDb.RideRow> = db.rides().listActive()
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
