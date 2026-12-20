package cn.meridian.pocket

import com.google.gson.JsonParser
import java.io.File
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

class OfflineTest {
    private val assets=File("src/main/assets")
    private val sample=listOf(Place(115.84,28.654,10.0),Place(115.86,28.66,18.0),Place(115.88,28.672,11.0))
    @Test fun desktopPortalFixtures() {
        val data = JsonParser.parseString(File("../golden/windows-v1.1.0.json").readText()).asJsonObject
        val fixtures=data.getAsJsonArray("structures")
        assertEquals(4,fixtures.size())
        for (f in fixtures) {
            val row=f.asJsonObject
            val nodes=row.getAsJsonArray("points").map { a ->
                a.asJsonArray.let { Place(it[0].asDouble,it[1].asDouble,it[2].asDouble) }
            }
            val edges=row.getAsJsonArray("edgeTags").map { StructureProfile.edge(it.asString) }
            val corrected=StructureProfile.correct(nodes,edges)
            val track=Track(corrected)
            val expected=row.getAsJsonObject("expected")
            assertEquals(expected.get("ascentM").asInt,track.ascent)
            assertEquals(expected.get("descentM").asInt,track.descent)
            expected.getAsJsonArray("z").forEachIndexed {i,z ->
                if(z.isJsonNull) assertNull(corrected[i].height)
                else assertEquals(z.asDouble,corrected[i].height!!,1e-6)
            }
        }
    }
    @Test fun unknownEdgeIsNotClimb() {
        val tag=StructureProfile.edge("highway=primary roadplan:portal_grade_unknown=1")
        assertTrue(tag!!.unknown)
        val t=Track(sample,unknownEdges=setOf(1))
        assertEquals(0,t.ascent)
        assertEquals(7,t.descent)
        assertNull(t.at(.1).height)
    }
    @Test fun missingElevationStaysMissing() {
        val t=Track(sample.mapIndexed{i,p->if(i==1) p.copy(height=null) else p})
        assertFalse(t.complete)
        assertNull(t.at(.2).height)
        assertEquals(0,t.ascent)
        assertEquals(0,t.descent)
        assertSame(Track(sample).let { climbChoice(t,it) },t)
    }
    @Test fun nativeProfilesAndBridgePair() {
        val engine=Engine(assets)
        try {
            val a=engine.route(0,Strategy.MAIN)
            assertEquals(233,a.nodes.size)
            assertEquals(14682.64,a.meters,.2)
            assertEquals(90,a.ascent) // matches desktop elevationGain() = 89.5 m rounded
            val b=engine.route(0,Strategy.MAIN,Demo.detour)
            assertEquals(16820.36,b.meters,.2)
            assertEquals(118,b.ascent)
            val pair=Selection(a,b,Strategy.MAIN)
            assertEquals(pair,pair.swap().swap())
            val low=engine.route(0,Strategy.CLIMB,points=Demo.longRide)
            val short=engine.route(0,Strategy.SHORT,points=Demo.longRide)
            assertTrue(low.ascent<short.ascent)
            assertEquals(132526.28,low.meters,1.0)
            assertEquals(131849.73,short.meters,1.0)
            assertTrue(Track(a.nodes).complete)
        } finally {engine.close()}
    }
    @Test fun staleQueueCannotDeliver() {
        val engine=Engine(assets)
        val entered=CountDownLatch(1)
        val gate=CountDownLatch(1)
        val got=CountDownLatch(1)
        val answers=CopyOnWriteArrayList<Int>()
        val concurrent=AtomicInteger(0)
        try {
            engine.submit(job={ entered.countDown();gate.await(5,TimeUnit.SECONDS);-1 }){ _,v->answers.add(v.getOrThrow()) }
            assertTrue(entered.await(2,TimeUnit.SECONDS))
            repeat(20) { i ->
                engine.submit(job={ concurrent.incrementAndGet(); i }) { _,v->answers.add(v.getOrThrow());got.countDown() }
            }
            gate.countDown()
            assertTrue(got.await(3,TimeUnit.SECONDS))
            assertEquals(listOf(19),answers)
            assertEquals(1,concurrent.get())
        } finally {engine.close()}
    }
    @Test fun terminateAndRecover() {
        val engine=Engine(assets)
        val started=CountDownLatch(1)
        val done=CountDownLatch(1)
        val replies=CopyOnWriteArrayList<Int>()
        try {
            engine.submit(job={ id ->
                started.countDown()
                engine.route(id,Strategy.MAIN,points=Demo.longRide)
            }) { _,_ ->replies.add(0) }
            assertTrue(started.await(3,TimeUnit.SECONDS))
            Thread.sleep(12)
            engine.submit(job={id->engine.route(id,Strategy.MAIN)}) { _,v->
                replies.add(v.getOrThrow().nodes.size);done.countDown()
            }
            assertTrue(done.await(10,TimeUnit.SECONDS))
            assertEquals(listOf(233),replies)
        }finally {engine.close()}
    }
    @Test fun exportedGeometryAndCrc() {
        val route=Track(sample)
        val gpx=RouteFiles.gpx(route)
        val xml=DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(gpx.inputStream())
        assertEquals(3,xml.getElementsByTagName("trkpt").length)
        val fit=RouteFiles.fit(route)
        assertEquals(".FIT",String(fit,8,4))
        fun crc(bytes: ByteArray):Int {
            var acc=0
            for (byte in bytes) {
                acc=acc xor (byte.toInt() and 255)
                repeat(8) { acc = (acc ushr 1) xor (if(acc and 1!=0) 0xa001 else 0) }
            }
            return acc
        }
        assertEquals(0,crc(fit.copyOfRange(0,14)))
        assertEquals(0,crc(fit))
    }
}
