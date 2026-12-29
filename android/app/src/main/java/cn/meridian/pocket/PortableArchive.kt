package cn.meridian.pocket

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal fun JsonElement.stringValue():String {
    require(isJsonPrimitive && asJsonPrimitive.isString)
    return asString.also { require(it.length<=2048) }
}
internal fun JsonObject.str(key:String)=get(key).stringValue()
internal fun JsonObject.opt(key:String)=get(key)?.stringValue().orEmpty()
internal fun JsonObject.list(key:String)=get(key).asJsonArray
internal fun JsonElement.number():Double {
    require(isJsonPrimitive && asJsonPrimitive.isNumber)
    return asDouble.also { require(it.isFinite()) }
}
internal fun JsonElement.integer():Int {
    number()
    return asBigDecimal.intValueExact()
}
internal fun JsonElement.identifier():String=stringValue().also {
    require(it.matches(Regex("[A-Za-z0-9_-]{1,96}"))){"路线编号无效"}
}

internal object PortableArchive {
    private const val MB=1024*1024
    private const val ZIP_LIMIT=16*MB
    private const val EXPANDED_LIMIT=32*MB
    private val member=Regex("manifest[.]json|preview[.]webp|route[.]json|tracks/[A-Za-z0-9_-]{1,96}[.]json")
    private val digestPattern=Regex("[0-9a-f]{64}")
    private val gson=GsonBuilder().serializeNulls().disableHtmlEscaping().create()

    fun sha256(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){"%02x".format(it)}

    fun json(bytes:ByteArray):JsonObject {
        require(!bytes.take(3).equals(listOf(0xef.toByte(),0xbb.toByte(),0xbf.toByte())))
        val input=JsonReader(InputStreamReader(bytes.inputStream(),Charsets.UTF_8.newDecoder()))
        input.strictness=Strictness.STRICT
        var remaining=500000
        fun value(depth:Int):JsonElement {
            require(depth<=24 && --remaining>0){"路线数据结构过大"}
            return when(input.peek()){
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    input.beginObject()
                    while(input.hasNext()){
                        val key=input.nextName()
                        require(!has(key)){"路线包含重复字段"}
                        add(key,value(depth+1))
                    }
                    input.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    input.beginArray()
                    while(input.hasNext())add(value(depth+1))
                    input.endArray()
                }
                JsonToken.NUMBER -> JsonPrimitive(input.nextString().also{require(it.length<=48)}.toBigDecimal()
                    .also {require(it.scale() in -320..350)})
                JsonToken.STRING -> JsonPrimitive(input.nextString())
                JsonToken.BOOLEAN -> JsonPrimitive(input.nextBoolean())
                JsonToken.NULL -> {input.nextNull();JsonNull.INSTANCE}
                else -> throw IOException()
            }
        }
        val result=value(0).asJsonObject
        require(input.peek()==JsonToken.END_DOCUMENT)
        return result
    }

    private fun collect(input:InputStream,max:Int):ByteArray {
        val out=ByteArrayOutputStream()
        val buf=ByteArray(16384)
        while(true){
            val n=input.read(buf)
            if(n<0)break
            require(n>0 && out.size()+n<=max){"路线体积超过手机端限制"}
            out.write(buf,0,n)
        }
        return out.toByteArray()
    }

    // ZipInputStream does not expose Unix file modes. Check the central directory before expanding.
    private fun inspect(raw:ByteArray):Map<String,Int> {
        val b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        fun word(i:Int)=b.getShort(i).toInt() and 65535
        val end=(raw.size-22 downTo maxOf(0,raw.size-22-65535)).firstOrNull{
            b.getInt(it)==0x06054b50 && it+22+word(it+20)==raw.size
        }?:throw IllegalArgumentException("路线压缩包不完整")
        val count=word(end+10)
        require(count in 3..4096 && word(end+8)==count && b.getInt(end+4)==0)
        var at=b.getInt(end+16)
        require(at in 1 until end && b.getInt(end+12)==end-at)
        val names=linkedMapOf<String,Int>()
        var expanded=0
        repeat(count){
            require(b.getInt(at)==0x02014b50)
            val flags=word(at+8)
            val mode=word(at+40) and 0xf000
            val length=word(at+28)
            val path=String(raw,at+46,length,Charsets.UTF_8)
            val local=b.getInt(at+42)
            val size=b.getInt(at+24)
            require(mode in setOf(0,0x8000) && flags and 0x41==0 && word(at+34)==0){"不支持加密、链接或分卷路线"}
            require(member.matches(path) && names.put(path,size)==null){"路线条目无效或重名"}
            require(size in 0..maxSize(path) && b.getInt(at+20)>=0){"路线条目过大"}
            expanded+=size
            require(expanded<=EXPANDED_LIMIT){"路线解压总量过大"}
            require(local>=0 && local<end && b.getInt(local)==0x04034b50 && word(local+6)==flags &&
                word(local+8)==word(at+10) && word(local+26)==length && String(raw,local+30,length,Charsets.UTF_8)==path)
            at+=46+length+word(at+30)+word(at+32)
        }
        require(at==end)
        return names
    }
    private fun maxSize(path:String)=if(path=="manifest.json")2*MB else 8*MB

    data class Loaded(val entries:Map<String,ByteArray>,val documentId:String,val revision:Int,val hash:String,val parent:String?,val createdBy:String="")
    fun readLimited(input:InputStream)=collect(input,ZIP_LIMIT)
    fun open(input:InputStream):Loaded {
        val raw=collect(input,ZIP_LIMIT)
        val names=inspect(raw)
        val data=linkedMapOf<String,ByteArray>()
        ZipInputStream(raw.inputStream()).use { zip ->
            while(true){
                val path=zip.nextEntry?.name?:break
                val size=names[path]?:throw IOException()
                require(path !in data)
                val bytes=collect(zip,size)
                require(bytes.size==size)
                data[path]=bytes
            }
        }
        require(data.keys==names.keys)
        val manifest=data.remove("manifest.json")?:throw IOException()
        val m=json(manifest)
        require(m.str("format")=="meridian" && m["version"].integer()==1){"不支持的路线版本"}
        require(m.str("crs")=="EPSG:4326" && m.str("positionOrder")=="lon,lat,eleM"){"坐标系或顺序不兼容"}
        val id=m["documentId"].identifier()
        val revision=m["revision"].integer()
        require(revision in 1 until Int.MAX_VALUE)
        val parent=m["parentManifestSha256"]?.takeUnless {it.isJsonNull}?.stringValue()
        require(parent==null || digestPattern.matches(parent))
        val seen=mutableSetOf<String>()
        for(record in m.list("entries")){
            val row=record.asJsonObject
            val path=row.str("path")
            val bytes=data[path]?:throw IllegalArgumentException("路线缺少声明的文件")
            require(seen.add(path) && bytes.size==row["bytes"].integer() && sha256(bytes)==row.str("sha256")){"路线条目完整性校验失败"}
        }
        require(seen==data.keys && "route.json" in seen){"路线文件清单不完整"}
        return Loaded(data,id,revision,sha256(manifest),parent,m.opt("createdBy"))
    }

    fun pack(meta:PortableMeta?,entries:Map<String,ByteArray>):ByteArray {
        require(entries.size<4096 && entries.values.sumOf { it.size.toLong() }<=EXPANDED_LIMIT-2*MB)
        val manifest=mapOf(
            "format" to "meridian", "version" to 1, "documentId" to (meta?.documentId?:UUID.randomUUID().toString()),
            "revision" to ((meta?.revision?:0)+1), "parentManifestSha256" to meta?.manifestHash,
            "crs" to "EPSG:4326", "positionOrder" to "lon,lat,eleM", "createdBy" to "Meridian Android/0.4",
            "entries" to entries.map { (path,b)->mapOf("path" to path,"bytes" to b.size,"sha256" to sha256(b)) }
        )
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use { zip->
            fun add(path:String,bytes:ByteArray){
                require(bytes.size<=maxSize(path) && member.matches(path)){"路线条目过大"}
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
            add("manifest.json",bytes(manifest))
            entries.forEach { (path,b)->add(path,b) }
        }
        require(out.size()<=ZIP_LIMIT){"路线体积过大"}
        return out.toByteArray()
    }

    fun bytes(value:Any)=gson.toJson(value).toByteArray(Charsets.UTF_8)
}
