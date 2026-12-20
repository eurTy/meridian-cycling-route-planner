package cn.meridian.pocket

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.room.Room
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
}

internal object DraftCodec{
    private val gson=Gson()
    fun encode(board:Board):ByteArray=ByteArrayOutputStream().use{ out->
        GZIPOutputStream(out).bufferedWriter().use { gson.toJson(board,it) }
        out.toByteArray()
    }
    fun decode(bytes:ByteArray):Board{
        fun verified(track:Track)=Track(track.nodes,track.via,track.unknownEdges,track.source,track.spans,track.roads,track.verifiedBreaks)
        val b=GZIPInputStream(bytes.inputStream()).bufferedReader().use { gson.fromJson(it,Board::class.java) }
        require(b.plan.points.all{it.lon in -180.0..180.0 && it.lat in -90.0..90.0})
        return b.copy(route=b.route?.let(::verified),other=b.other?.let{it.copy(line=verified(it.line))},
            amap=b.amap?.let{it.copy(line=verified(it.line))})
    }
}
class Repository(context:Context){
    private val db=Room.databaseBuilder(context,MeridianDb::class.java,"meridian.db").build()
    private val folder=File(context.filesDir,"route-copies")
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
