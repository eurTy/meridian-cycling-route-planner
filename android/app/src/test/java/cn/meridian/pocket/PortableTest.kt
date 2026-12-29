package cn.meridian.pocket

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class PortableTest {
    private val a=Place(115.861,28.68)
    private val p=Place(115.878,28.685)
    private val b=Place(115.888,28.690)
    private val c=Place(115.896,28.688)
    private val plan=Plan(listOf(Pin(a,label="起点"),Pin(p,true),Pin(b,label="补给点"),Pin(c)),"城市路线",Strategy.CLIMB)
    private val nodes=listOf(a.copy(height=7.25),p.copy(height=20.5),b.copy(height=16.0),c.copy(height=21.75))
    private val main=Track(nodes,unknownEdges=setOf(3),spans=listOf(Span(0,2,"bridge")))
    private val board=Board(plan,main)
    private fun read(b:ByteArray)=Portable.read(b.inputStream())
    private fun reject(b:ByteArray)=assertThrows(IllegalArgumentException::class.java){read(b)}
    private fun file(bytes:ByteArray)=PortableArchive.open(bytes.inputStream())
    private fun edit(bytes:ByteArray=Portable.write(board),name:String="route.json",action:(JsonObject)->Unit):ByteArray{
        val files=file(bytes).entries.toMutableMap()
        files[name]=PortableArchive.bytes(PortableArchive.json(files.getValue(name)).also(action))
        return PortableArchive.pack(null,files)
    }
    private fun zip(items:Map<String,ByteArray>):ByteArray{
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use { z->for((path,data) in items){
            z.putNextEntry(ZipEntry(path));z.write(data);z.closeEntry()
        }}
        return out.toByteArray()
    }
    private fun contents(bytes:ByteArray)=ZipInputStream(bytes.inputStream()).use{z->
        val map=linkedMapOf<String,ByteArray>()
        while(true){ val e=z.nextEntry?:break;map[e.name]=z.readBytes() }
        map
    }

    @Test fun exchangeThreeGenerationsAndRestoreAlternative(){
        val alternate=plan.copy(pins=plan.visible,mode=Strategy.MAIN)
        val backup=Choice(alternate,Track(listOf(nodes[0],nodes[2],nodes[3]),source=Provider.ONLINE))
        val amap=Choice(plan,Track(plan.points,source=Provider.AMAP))
        var bytes=Portable.write(board.copy(other=backup,amap=amap))
        var hash:String?=null
        val uuid=file(bytes).documentId
        repeat(3){version->
            val restored=read(bytes)
            assertTrue(restored.isolated)
            val meta=restored.plan.portable!!
            assertNull(meta.readOnly)
            assertEquals(uuid,meta.documentId)
            assertEquals(version+1,meta.revision)
            assertEquals(hash,meta.parentManifestSha256)
            assertEquals(plan,restored.plan.copy(portable=null))
            val line=requireNotNull(restored.route)
            assertEquals(nodes,line.nodes)
            assertEquals(main.spans,line.spans)
            assertEquals(setOf(3),line.unknownEdges)
            assertEquals(main.ascent,line.ascent)
            val bike=requireNotNull(restored.amap).line
            assertFalse(bike.complete)
            assertEquals(plan.points,bike.nodes)
            val switched=restored.choose(restored.other!!)
            assertEquals(backup.plan,switched.plan.copy(portable=null))
            assertEquals(backup.line.nodes,switched.route!!.nodes)
            assertEquals(nodes,switched.other!!.line.nodes)
            hash=meta.manifestHash
            bytes=Portable.write(DraftCodec.decode(DraftCodec.encode(restored)))
        }
    }

    @Test fun actualNanchangRoutesWithBend(){
        val engine=Engine(testEngineRoot)
        try{
            val full=engine.route(0,Strategy.MAIN,Demo.detour)
            val other=engine.route(0,Strategy.MAIN)
            val example=Board(Plan.alternate.copy(title="赣江两岸 · 跨端样本"),full,Choice(Plan.demo,other))
            val pack=Portable.write(example)
            val loaded=read(pack)
            assertNull(loaded.plan.portable!!.readOnly)
            val line=requireNotNull(loaded.route)
            val backup=requireNotNull(loaded.other)
            assertEquals(full.nodes,line.nodes)
            assertEquals(other.nodes,backup.line.nodes)
            assertEquals(1,loaded.plan.pins.count {it.shape})
            assertEquals(0,backup.plan.pins.count {it.shape})
            assertEquals(full.ascent,line.ascent)
            val file=File("build/portable/river.meridian")
            requireNotNull(file.parentFile).mkdirs()
            file.writeBytes(pack)
        }finally{engine.close()}
    }

    @Test fun adoptedEditAndRestoreSurviveDraftAndNewExport(){
        val original=read(Portable.write(board))
        val nextBend=Place(115.892,28.691)
        val editedPlan=original.plan.insertBend(requireNotNull(original.route),nextBend)
        assertEquals(listOf(a,p,b,nextBend,c),editedPlan.points)
        val editedLine=Track(nodes.take(3)+nextBend.copy(height=18.5)+nodes.last())
        val adopted=Board(editedPlan,editedLine,Choice(original.plan,requireNotNull(original.route)),isolated=true)
        fun reopened(b:Board):Board{
            val draft=DraftCodec.decode(DraftCodec.encode(b))
            assertTrue(draft.isolated)
            val book=read(Portable.write(draft))
            assertNull(book.plan.portable!!.readOnly)
            assertEquals(b.plan.portable!!.manifestHash,book.plan.portable!!.parentManifestSha256)
            assertEquals(b.plan.pins,book.plan.pins)
            assertEquals(b.route!!.nodes,book.route!!.nodes)
            assertEquals(b.other!!.plan.pins,book.other!!.plan.pins)
            assertEquals(b.other!!.line.nodes,book.other!!.line.nodes)
            return book
        }
        val edited=reopened(adopted)
        val restored=reopened(edited.choose(requireNotNull(edited.other)))
        assertEquals(plan.pins,restored.plan.pins)
        assertEquals(editedPlan.pins,restored.other!!.plan.pins)
        assertEquals(main.nodes,restored.route!!.nodes)
        assertTrue(RouteFiles.fit(requireNotNull(restored.route),points=restored.plan.visible).isNotEmpty())
        assertTrue(RouteFiles.gpx(requireNotNull(restored.route)).isNotEmpty())
    }

    @Test fun manifestsCreateSiblingsWithoutOverwritingParent(){
        val base=read(Portable.write(board))
        val branches=listOf("手机编辑","桌面编辑").map{file(Portable.write(base.copy(plan=base.plan.copy(title=it))))}
        assertEquals(1,branches.map{it.documentId}.distinct().size)
        assertEquals(1,branches.map{it.parent}.distinct().size)
        assertEquals(2,branches.map{it.hash}.distinct().size)
        assertEquals(base.plan.portable!!.manifestHash,branches[0].parent)
    }

    @Test fun verifiedMergeOver250kmAndCue(){
        val pts=listOf(Place(0.0,0.0,35.0),Place(1.4,0.0,55.5),Place(2.8,0.0,31.0))
        val pins=pts.map{Pin(it.copy(height=null))}
        val region=mapOf(pins[0].point.pair() to "北区")
        val meta=PortableMeta("sample",1,"a".repeat(64),null,null,listOf(pins[1].point),region,
            listOf(PortableCue("c1","water","补水",pts[1],0)))
        val bytes=Portable.write(Board(Plan(pins,portable=meta),Track(pts,verifiedBreaks=listOf(1))))
        val imported=read(bytes)
        assertNull(imported.plan.portable!!.readOnly)
        val line=requireNotNull(imported.route)
        assertTrue(line.meters>250000)
        assertEquals(listOf(1),line.verifiedBreaks)
        val again=read(Portable.write(imported))
        assertEquals(pins,again.plan.visible)
        val details=requireNotNull(again.plan.portable)
        assertEquals(pts[1],details.cues.single().point)
        assertEquals(region,details.regions)
        reject(edit(bytes){it.list("legs")[0].asJsonObject.add("mergedBreaks",JsonArray())})
        reject(edit(bytes){it.list("legs")[0].asJsonObject.add("mergedBreaks",JsonArray().apply{add(2)})})
        reject(edit(bytes){it.list("cues")[0].asJsonObject.addProperty("index",3)})
    }

    private fun revisedCueRoute(offset:Double, withAlternative:Boolean=true):Board {
        val cue=CuePoint("water-stop",CueKind.WATER,"补水",p,slot=0)
        val original=Plan(listOf(Pin(a),Pin(b)),cues=listOf(cue))
        val first=read(Portable.write(Board(original,Track(listOf(a,p,b)))))
        val edited=Track(listOf(a,p.copy(lat=p.lat+offset),b))
        val backup=if(withAlternative) Choice(first.plan,requireNotNull(first.route)) else null
        return first.copy(route=edited,other=backup)
    }

    @Test fun editedCuePrefersOriginalSlotEvenWhenAnotherTrackIsCloser(){
        val edited=revisedCueRoute(.00160)
        val move=requireNotNull(edited.route).nodes[1]
        assertTrue(move.distance(p) in 177.0..180.0)
        assertEquals(0.0,requireNotNull(edited.other).line.nodes[1].distance(p),.001)
        val saved=Portable.write(edited)
        val wire=PortableArchive.json(file(saved).entries.getValue("route.json")).list("cues").single().asJsonObject
        assertEquals("t0_0",wire.str("track"))
        assertEquals(1,wire["index"].integer())
        val reopened=read(saved)
        assertEquals(edited.plan.cues.single().copy(point=move),reopened.plan.cues.single())
        assertEquals(0,read(Portable.write(reopened)).plan.cues.single().slot)
    }

    @Test fun editedCueReattachesWhenOriginalTrackIsOutsideTolerance(){
        val edited=revisedCueRoute(.00163)
        assertTrue(requireNotNull(edited.route).nodes.all { it.distance(p)>180.0 })
        val saved=Portable.write(edited)
        val wire=PortableArchive.json(file(saved).entries.getValue("route.json")).list("cues").single().asJsonObject
        assertEquals("t0_1",wire.str("track"))
        assertEquals(1,wire["index"].integer())
        val reopened=read(saved)
        assertEquals(edited.plan.cues.single().copy(slot=1),reopened.plan.cues.single())
    }

    @Test fun editedCueOutsideAllTracksNeverBindsToRemoteVertex(){
        val edited=revisedCueRoute(.00163,withAlternative=false)
        val failure=assertThrows(IllegalArgumentException::class.java){Portable.write(edited)}
        assertTrue(failure.message.orEmpty().contains("路点提示"))
        assertEquals(p,edited.plan.cues.single().point)
    }

    @Test fun rejectBadHashLengthVersionAndUndeclaredFile(){
        val data=contents(Portable.write(board))
        reject(zip(data+("route.json" to data.getValue("route.json")+" ".toByteArray())))
        reject(zip(data+("preview.webp" to byteArrayOf(1))))
        val manifest=PortableArchive.json(data.getValue("manifest.json"))
        manifest.list("entries")[0].asJsonObject.addProperty("sha256","b".repeat(64))
        reject(zip(data+("manifest.json" to PortableArchive.bytes(manifest))))
        manifest.addProperty("version",2)
        val msg=reject(zip(data+("manifest.json" to PortableArchive.bytes(manifest)))).message
        assertTrue(msg!!.contains("版本"))
    }

    @Test fun rejectBadContainerMembersAndLinks(){
        val data=contents(Portable.write(board))
        for(key in listOf("../test","/tmp/a", "tracks\\one.json","secret.log"))
            reject(zip(data+(key to byteArrayOf(1))))
        val raw=zip(data)
        val start=(0 until raw.size-46).first{raw[it]==80.toByte() && raw[it+1]==75.toByte() && raw[it+2]==1.toByte() && raw[it+3]==2.toByte()}
        reject(raw.copyOf().apply { this[start+41]=0xa0.toByte() })
        reject(raw.copyOf().apply { this[start+8]=1 })
        reject(raw.copyOf(raw.size-10))
    }

    @Test fun rejectOrphanBadIndicesAndDiscontinuousRoad(){
        reject(edit{it.list("legs")[0].asJsonObject.addProperty("to","w2")})
        reject(edit{it.list("legs")[0].asJsonObject.addProperty("selected","missing")})
        reject(edit(name="tracks/t0_0.json"){it.list("parts")[0].asJsonObject.addProperty("first",1)})
        reject(edit(name="tracks/t1_0.json"){it.list("positions")[0].asJsonArray.set(0,com.google.gson.JsonPrimitive(b.lon+.0008))})
        reject(edit(name="tracks/t0_0.json"){it.list("positions")[1].asJsonArray.set(0,com.google.gson.JsonPrimitive(-181.0))})
        reject(edit(name="tracks/t0_0.json"){it.list("positions")[1].asJsonArray.set(0,com.google.gson.JsonPrimitive("NaN"))})
        assertThrows(IllegalArgumentException::class.java){Portable.write(Board(plan))}
    }

    @Test fun noDeviceDataAndUnknownSafetyReadOnly(){
        val bytes=edit{it.addProperty("amapWebKey","mock-secret");it.addProperty("privateZone","private-config")}
        val decoded=read(bytes)
        val plain=contents(Portable.write(decoded)).values.joinToString {String(it)}
        assertFalse(plain.contains("mock-secret"))
        assertFalse(plain.contains("private-config"))
        assertFalse(plain.contains("amapWebKey"))
        val unknownMode=edit{it.list("legs")[0].asJsonObject.addProperty("mode","future")}
        val blocked=edit(name="tracks/t0_0.json"){it.list("risks").add(JsonObject().apply{addProperty("kind","blocked-crossing")})}
        val unsafe=edit(name="tracks/t0_0.json"){it.list("parts")[0].asJsonObject.addProperty("access","forbidden")}
        for(sample in listOf(unknownMode,blocked,unsafe)){
            val value=read(sample)
            assertNotNull(value.plan.portable!!.readOnly)
            assertThrows(IllegalArgumentException::class.java){Portable.write(value)}
        }
    }

    @Test fun multiStrategyRoundtripAndSingleLegEdit(){
        val mixedPlan=Plan(listOf(Pin(a,label="起"),Pin(p,true),Pin(b,label="中"),Pin(c,label="终")),
            "多策略路线",Strategy.MAIN,legModes=listOf(Strategy.MAIN,Strategy.CLIMB))
        val mixedBoard=Board(mixedPlan,main)
        val bytes=Portable.write(mixedBoard)
        val loaded=read(bytes)
        assertNull(loaded.plan.portable!!.readOnly)
        assertTrue(loaded.plan.isMixedStrategy)
        assertEquals(listOf(Strategy.MAIN,Strategy.CLIMB),loaded.plan.effectiveLegModes())
        assertEquals("混合策略",loaded.plan.strategyLabel())
        assertEquals(Strategy.MAIN,loaded.plan.modeAt(requireNotNull(loaded.route),p))
        assertEquals(Strategy.CLIMB,loaded.plan.modeAt(requireNotNull(loaded.route),Place(115.892,28.689)))
        val unified=loaded.plan.withLegMode(1,Strategy.MAIN)
        assertFalse(unified.isMixedStrategy)
        assertNull(unified.legModes)
        assertEquals(Strategy.MAIN,unified.mode)
        // Re-exporting keeps per-leg strategies intact
        val again=read(Portable.write(loaded))
        assertEquals(listOf(Strategy.MAIN,Strategy.CLIMB),again.plan.effectiveLegModes())
        // Known risks stay attached independently of edit permission.
        val infoRisk=edit(bytes,name="tracks/t0_0.json"){it.list("risks").add(JsonObject().apply{
            addProperty("kind","bridge");addProperty("label","大桥");addProperty("distanceM",120)
        })}
        assertNull(read(infoRisk).plan.portable!!.readOnly)
        val prohibited=edit(bytes,name="tracks/t0_0.json"){it.list("risks").add(JsonObject().apply{
            addProperty("kind","bridge");addProperty("access","prohibited")
        })}
        val blocked=read(prohibited)
        assertNull(blocked.plan.portable!!.readOnly)
        assertNotNull(read(Portable.write(blocked)).navigationBlock)
        // Old draft with null legModes remains backward compatible
        val legacy=Plan(listOf(Pin(a),Pin(b)),"旧草稿",Strategy.SHORT,legModes=null)
        assertEquals(Strategy.SHORT,legacy.modeOf(0))
        assertFalse(legacy.isMixedStrategy)
    }

    @Test fun mixedSourcesRemainEditable(){
        val mixedEngines=edit(Portable.write(board),name="tracks/t1_0.json"){
            it.list("parts")[0].asJsonObject.addProperty("source","online-brouter")
        }
        assertNull(read(mixedEngines).plan.portable!!.readOnly)
        val mixedAmap=edit(Portable.write(board),name="tracks/t1_0.json"){
            it.list("parts")[0].asJsonObject.addProperty("source","amap")
        }
        assertNull(read(mixedAmap).plan.portable!!.readOnly)
    }

    @Test fun readsDesktopGeneratedMixedStrategyFixture(){
        val fixture=interopFixture("river-mixed-desktop.meridian")
        val loaded=read(fixture.readBytes())
        assertNull(loaded.plan.portable!!.readOnly)
        assertEquals(2,loaded.plan.portable!!.revision)
        assertNotNull(loaded.plan.portable!!.parentManifestSha256)
        assertTrue(loaded.plan.isMixedStrategy)
        assertEquals(listOf(Strategy.MAIN,Strategy.CLIMB),loaded.plan.effectiveLegModes())
        assertEquals(313,loaded.route!!.nodes.size)
        assertEquals(233,loaded.other!!.line.nodes.size)
        assertEquals(1,loaded.plan.pins.count { it.shape })
        assertEquals("Meridian Desktop/1.2",loaded.plan.portable!!.createdBy)
    }

    @Test fun elevationGainMatchesDesktopPeakTroughAlgorithm(){
        val pts=listOf(
            Place(0.0,0.0,42.0),
            Place(0.001,0.0,47.0),
            Place(0.002,0.0,46.0)
        )
        val t=Track(pts)
        assertEquals(5,t.ascent)
        assertEquals(0,t.descent)
        val noisy=Track(listOf(
            Place(0.0,0.0,10.0),
            Place(0.001,0.0,10.8),
            Place(0.002,0.0,10.1),
            Place(0.003,0.0,10.9)
        ))
        assertEquals(0,noisy.ascent)
        assertEquals(0,noisy.descent)
    }

    @Test fun chooseStrategyIsTransitiveWithMissingElevationAndUnclassifiedBase(){
        val base=Metric(10000.0,500.0,mainRoadM=5000.0,classifiedM=10000.0,elevationSource="LOCAL")
        val flat=Metric(10200.0,100.0,mainRoadM=6000.0,classifiedM=10200.0,elevationSource="LOCAL")
        val missing=Metric(10150.0,null,mainRoadM=6000.0,classifiedM=10150.0,elevationSource="LOCAL")
        assertEquals(1,chooseStrategy(Strategy.MAIN,base,listOf(flat)))
        assertEquals(0,chooseStrategy(Strategy.MAIN,base,listOf(missing)))
        assertEquals(1,chooseStrategy(Strategy.MAIN,base,listOf(flat,missing)))
        assertEquals(2,chooseStrategy(Strategy.MAIN,base,listOf(missing,flat)))
        val unclassifiedBase=base.copy(classifiedM=0.0)
        assertEquals(2,chooseStrategy(Strategy.MAIN,unclassifiedBase,listOf(missing,flat)))
    }

    @Test fun parseGpxReadsElevationsDedupsAndRejectsMalformed(){
        val xml="""<?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1"><trk><name>晨骑路线</name><trkseg>
              <trkpt lat="28.680" lon="115.860"><ele>15.5</ele></trkpt>
              <trkpt lat="28.680" lon="115.860"><ele>15.5</ele></trkpt>
              <trkpt lat="28.685" lon="115.870"><ele>22.0</ele></trkpt>
              <trkpt lat="28.690" lon="115.880"></trkpt>
            </trkseg></trk></gpx>""".trimIndent()
        val parsed=RouteFiles.parseGpx(xml.byteInputStream())
        assertEquals("晨骑路线",parsed.title)
        val nodes=parsed.segments.single()
        assertEquals(3,nodes.size)
        assertEquals(15.5,nodes[0].height!!,0.001)
        assertNull(nodes[2].height)
        assertThrows(IllegalArgumentException::class.java){RouteFiles.parseGpx("<broken".byteInputStream())}
        assertThrows(IllegalArgumentException::class.java){RouteFiles.parseGpx("<gpx><trk><trkseg/></trk></gpx>".byteInputStream())}
    }
}
