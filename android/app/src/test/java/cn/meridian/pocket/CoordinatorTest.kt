package cn.meridian.pocket

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.time.LocalDate
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class CoordinatorTest {
    private val a=Demo.start
    private val b=Demo.stop
    private val plan=Plan(listOf(Pin(a),Pin(b)))
    private val nodes=listOf(a.copy(height=18.0),b.copy(height=22.0))
    private val local:LocalSolve={_,_->Track(nodes)}
    private val profile="""{"profileid":"custom_x"}"""
    private val route="""{"features":[{"geometry":{"type":"LineString","coordinates":[[115.84,28.654,18],[115.85,28.66,19],[115.87,28.67,21],[115.8983,28.685,22]]},"properties":{"messages":[[],
        ["115850000","28660000","19","120","0","0","0","0","0","highway=primary"],
        ["115870000","28670000","21","120","0","0","0","0","0","highway=primary bridge=yes"],
        ["115898300","28685000","22","120","0","0","0","0","0","highway=primary"]]}}]}"""
    private fun coordinator(web:Sender,policy:()->Policy={Policy()},cached:Boolean=true,network:Boolean=true)=
        RoutingCoordinator(web,{it.script},{cached},policy,{network}, preferLocal = false)
    private val allow={true}

    @Test fun configuredPrivacyZonesKeepOnlineMapButStrictOrUnreadablePolicyDoesNot(){
        assertTrue(allowOnlineMap(network=true,initialized=true,networkPause=false,strict=false,zones=emptyList()))
        assertTrue(allowOnlineMap(network=true,initialized=true,networkPause=false,strict=false,
            zones=listOf(Zone(a,500.0))))
        assertFalse(allowOnlineMap(network=true,initialized=true,networkPause=false,strict=false,zones=null))
        assertFalse(allowOnlineMap(network=true,initialized=true,networkPause=false,strict=true,zones=emptyList()))
        assertFalse(allowOnlineMap(network=false,initialized=true,networkPause=false,strict=false,zones=emptyList()))
        assertFalse(allowOnlineMap(network=true,initialized=false,networkPause=false,strict=false,zones=emptyList()))
        assertFalse(allowOnlineMap(network=true,initialized=true,networkPause=true,strict=false,zones=emptyList()))
    }

    @Test fun gateBlocksAllStages(){
        val web=Sender{_,_->error("unexpected external request")}
        val provider=AmapGateway(web,{"dummy"},{true})
        for(p in listOf(Policy(true),Policy(zones=null),Policy(zones=listOf(Zone(a,100.0))),Policy(zones=listOf(Zone(b,100.0))))){
            val c=coordinator(web,{p})
            val t=c.route(plan,local,allow).primary.line
            assertEquals(Provider.LOCAL,t.source)
            val guard={c.online(plan.points)}
            assertNull(provider.review(plan,t){c.online(it)})
            assertNull(provider.reverse(a,guard))
            assertTrue(provider.search("测试",guard).isEmpty())
            assertEquals(Provider.LOCAL,c.preview(t,plan,t.at(.5),{_,ps->Track(ps)},allow).source)
        }
        assertEquals(Provider.LOCAL,coordinator(web,network=false).route(plan,local,allow).primary.line.source)
    }
    @Test fun hiddenPointPrivateEvenWhenRemoved(){
        val private=Place(115.863,28.662)
        val p=plan.copy(pins=listOf(Pin(a),Pin(private,true),Pin(b)))
        val c=coordinator(Sender{_,_->error("leak")},{Policy(zones=listOf(Zone(private,100.0)))})
        assertFalse(c.online(p.points))
        assertEquals(Provider.LOCAL,c.route(p,local,allow).primary.line.source)
        assertThrows(MissingSegmentException::class.java){
            coordinator(Sender{_,_->error("leak")},{Policy(true)},false).route(p,local,allow)
        }
    }
    @Test fun coveredRoutesPreferLocalAndNeverUpload() {
        val c = RoutingCoordinator(Sender { _, _ -> error("Network request during local route") },
            { it.script }, { true }, { Policy() }, allow)
        c.prewarm(plan.points, allow)
        for (mode in Strategy.entries) {
            assertEquals(Provider.LOCAL, c.route(plan.copy(mode = mode), local, allow).primary.line.source)
        }
        c.clearLocalCache()
        assertThrows(CancellationException::class.java) {
            c.route(plan, { _, _ -> throw CancellationException() }, allow)
        }
        assertThrows(IllegalStateException::class.java) {
            c.route(plan, { _, _ -> error("路段明确禁骑") }, allow)
        }
    }

    @Test fun unavailableLocalRouteCanRetryOnlineOnlyWhenPermitted() {
        for (strict in listOf(false, true)) {
            val c = RoutingCoordinator(Sender { q, _ ->
                assertFalse(strict)
                if (q.body == null) route else profile
            }, { it.script }, { true }, { Policy(strict = strict) }, allow)
            val unavailable: LocalSolve = { _, _ -> throw LocalRouteUnavailable() }
            if (strict) assertThrows(LocalRouteUnavailable::class.java) { c.route(plan, unavailable, allow) }
            else assertEquals(Provider.ONLINE, c.route(plan, unavailable, allow).primary.line.source)
        }
    }

    @Test fun prefersOnlineAndCachesVerifiedCandidatesAndProfiles(){
        val seen=CopyOnWriteArrayList<Query>()
        val c=coordinator(Sender{r,_->seen.add(r);if(r.body!=null)profile else route})
        repeat(2){
            val t=c.route(plan,{_,_->error("offline fallback")},allow).primary.line
            assertEquals(Provider.ONLINE,t.source)
            assertEquals("bridge",t.spans.single().kind)
        }
        assertEquals(2,seen.count{it.body!=null})
        assertEquals(2,seen.count{it.body==null})
        assertTrue(seen.all{it.base.startsWith(PUBLIC_NODE)})
        assertEquals("115.840000,28.654000|115.898300,28.685000",seen.first{it.body==null}.params["lonlats"])
    }
    @Test fun failedPrimaryUsesBackup(){
        val c=coordinator(Sender{q,_->
            if(q.base.startsWith(PUBLIC_NODE))throw WebError(403)
            if(q.body==null)route else profile
        },{Policy(backup="https://example.org/brouter")})
        assertEquals(Provider.ONLINE,c.route(plan,local,allow).primary.line.source)
    }
    @Test fun timeoutAndRateLimitFallBackAndCoolDown(){
        for(error in listOf(SocketTimeoutException(),WebError(403),WebError(429))){
            val requests=AtomicInteger()
            val c=coordinator(Sender{_,_->requests.incrementAndGet();throw error})
            assertEquals(Provider.LOCAL,c.route(plan,local,allow).primary.line.source)
            val failedBatch=requests.get()
            assertTrue(failedBatch in 1..2)
            assertEquals(Provider.LOCAL,c.route(plan,local,allow).primary.line.source)
            assertEquals(failedBatch,requests.get())
        }
    }
    @Test fun untrustedResponseNeverWins(){
        for(value in listOf("{}",route.replace(",22]",",null]"),route.replace("bridge=yes","bicycle=no"))){
            val c=coordinator(Sender{q,_->if(q.body==null)value else profile})
            assertEquals(Provider.LOCAL,c.route(plan,local,allow).primary.line.source)
        }
    }
    @Test fun abortBetweenPostAndGet(){
        var live=true
        val c=coordinator(Sender{q,_->assertNotNull(q.body);live=false;profile})
        assertThrows(CancellationException::class.java){c.route(plan,local){live}}
    }
    @Test fun windowRetainsGeometryAndPins(){
        val line=Track((0..300).map{Place(115.0+it*.001,28.0,10.0)})
        val p=Plan(listOf(Pin(line.nodes.first()),Pin(line.nodes[120],true),Pin(line.nodes.last())))
        val target=Place(115.15,28.0002)
        val old=p.insertBend(line,target)
        val w=LocalWindow.forTarget(line,old,target)
        val meters=line.along[w.right]-line.along[w.left]
        assertTrue(meters in 12000.0..12220.0)
        assertTrue(w.points.containsAll(listOf(target,line.nodes[120])))
        val c=coordinator(Sender{_,_->error("no online preview")})
        val result=c.preview(line,p,target,{_,pts->Track(pts)},allow)
        assertEquals(target,result.via)
        assertEquals(line.nodes.first(),result.nodes.first())
        assertEquals(line.nodes.last(),result.nodes.last())
        assertTrue(result.nodes.contains(target))
        assertThrows(IllegalArgumentException::class.java){w.splice(Track(nodes),target)}
    }
    @Test fun absentTileUsesOnlinePreview(){
        val c=coordinator(Sender{r,_->if(r.body!=null)profile else route},cached=false)
        val t=Track(nodes)
        assertEquals(Provider.ONLINE,c.preview(t,plan,t.at(.5),{_,_->error("local")},allow).source)
    }
    @Test fun alignMobileConversionToWindows(){
        assertEquals("115.844941,28.650684",AmapCoordinates.request(a))
        assertEquals("115.903142,28.681635",AmapCoordinates.request(b))
        assertTrue(a.distance(AmapCoordinates.response(AmapCoordinates.request(a)))<.15)
        val mainland=Mainland {File("src/main/assets/mainland.json").readText()}
        assertTrue(mainland.contains(a));assertFalse(mainland.contains(Place(139.69,35.68)))
        assertFalse(mainland.contains(Place(114.16,22.28)))
    }
    @Test fun amapBikeAndReview(){
        val reply="""{"status":"1","route":{"paths":[{"steps":[{"polyline":"115.844941,28.650684;115.903142,28.681635"}]}]}}"""
        val seen=mutableListOf<Query>()
        val amap=AmapGateway(Sender{q,_->seen.add(q);reply},{"mock"},{true})
        val r=amap.review(plan,Track(nodes,spans=listOf(Span(0,1,"bridge")))){true}!!
        assertEquals(1,r.same);assertEquals(1,seen.size)
        assertEquals(AmapCoordinates.request(a),seen.single().params["origin"])
        val line=r.candidate!!
        assertFalse(line.complete)
        assertTrue(a.distance(line.nodes.first())<.15 && b.distance(line.nodes.last())<.15)
        val gpx=String(RouteFiles.gpx(line))
        assertFalse(gpx.contains("115.844941"));assertFalse(gpx.contains("<ele>"))
        val denied=AmapGateway(Sender{_,_->reply.replace("\"polyline\"","\"instruction\":\"禁止骑行\",\"polyline\"")},{"test"},{true})
        assertNull(denied.review(plan,Track(nodes)){true}!!.candidate)
        assertNull(AmapGateway(Sender{_,_->error("foreign")},{"mock"},{false}).review(plan,Track(nodes)){true})
    }
    @Test fun amapNamesAndBuckets(){
        val g=AmapGateway(Sender {req,_->
            assertEquals(AmapCoordinates.request(a),req.params["location"])
            """{"status":"1","regeocode":{"addressComponent":{"province":"北京市","city":[],"district":"朝阳区","township":"建外街道"}}}"""
        },{"mock"},{true})
        assertEquals(Address("建外街道","北京 · 朝阳区"),g.reverse(a,allow))
        assertEquals(Address("昌吉市","新疆"),administrativePlace(JsonParser.parseString(
            """{"province":"新疆维吾尔自治区","district":"昌吉市"}""").asJsonObject))
        assertEquals(bucket(a),bucket(a.copy(lon=a.lon+.000001)))
        assertNotEquals(bucket(a),bucket(b))
    }
    @Test fun realWindowKeepsGrades(){
        val engine=Engine(testEngineRoot)
        try{
            val line=engine.route(0,Strategy.MAIN)
            val target=Place(115.887082,28.682428)
            val c=coordinator(Sender{_,_->error("local")})
            val w=LocalWindow.forTarget(line,Plan.demo.insertBend(line,target),target)
            val preview=c.preview(line,Plan.demo,target,{s,p->engine.solve(0,s,null,p)},allow)
            assertEquals(target,preview.via)
            assertTrue("window "+w.left+".."+w.right+" missing="+preview.nodes.indices.filter{preview.nodes[it].height==null},preview.complete)
            assertTrue(delta(line,preview).endsWith(" m"))
        }finally{engine.close()}
    }
    @Test fun roundTripEditsAndFileNames(){
        val t=Track(nodes,unknownEdges=setOf(1))
        val saved=Board(plan,t,Choice(Plan.alternate,Track(nodes)))
        val restored=DraftCodec.decode(DraftCodec.encode(saved))
        assertEquals(plan,restored.plan);assertEquals(t.nodes,restored.route!!.nodes)
        assertTrue(restored.route!!.unknownEdges.contains(1))
        assertEquals(Plan.alternate,restored.other!!.plan)
        assertEquals("路_线-"+String.format(java.util.Locale.US,"%.1f",t.meters/1000)+"km-1213.fit",
            RouteFiles.fileName("路/线",t,"fit",LocalDate.of(2026,12,13)))
    }
    @Test fun startupLocationParsesIpResponseAndRespectsGate(){
        assertEquals(Place(121.47,31.23),parseStartupLocation("""{"success":true,"longitude":121.4737,"latitude":31.2304}"""))
        assertNull(parseStartupLocation("""{"success":false,"longitude":121.47,"latitude":31.23}"""))
        assertNull(parseStartupLocation("""{"success":true,"longitude":0.0,"latitude":0.0}"""))
        assertNull(parseStartupLocation("""{"success":true,"longitude":181.0,"latitude":31.23}"""))
        assertNull(parseStartupLocation("""{"success":true,"longitude":121.47,"latitude":90.0}"""))
        assertNull(parseStartupLocation("not-json"))
        var calls=0
        val denied=fetchStartupLocation(Sender{_,_->calls++;"""{"success":true,"longitude":121.47,"latitude":31.23}"""}){false}
        assertNull(denied)
        assertEquals(0,calls)
        val ok=fetchStartupLocation(Sender{req,_->
            calls++
            assertEquals("https://ipwho.is/",req.base)
            assertEquals("success,longitude,latitude",req.params["fields"])
            """{"success":true,"longitude":116.3971,"latitude":39.9082}"""
        }){true}
        assertEquals(Place(116.4,39.91),ok)
        assertEquals(1,calls)
    }
    @Test fun builtInDemoDetectionMatchesOnlyUnmodifiedDemo(){
        assertTrue(Plan.demo.isBuiltInDemo())
        assertTrue(Plan.alternate.isBuiltInDemo())
        assertTrue(Plan.demo.copy(title="赣江两岸 · 跨端样本").isBuiltInDemo())
        assertFalse(Plan.demo.copy(title="自定义").isBuiltInDemo())
        assertFalse(Plan(emptyList()).isBuiltInDemo())
    }
    @Test fun startupLocationFallsBackAcrossMultipleIpSources(){
        // Primary fails, fallback 1 (api.ip.sb) fails, fallback 2 (geojs string coords) succeeds.
        val tried = mutableListOf<String>()
        val resolved = fetchStartupLocation(Sender { req, _ ->
            tried += req.base
            when {
                req.base.contains("ipwho.is") -> throw java.io.IOException("timeout")
                req.base.contains("ip.sb") -> """{"error":"blocked"}"""
                else -> """{"longitude":"121.4737","latitude":"31.2304"}"""
            }
        }) { true }
        assertEquals(Place(121.47, 31.23), resolved)
        assertEquals(3, tried.size)
        // Parse ip.sb numeric format
        assertEquals(Place(116.4, 39.91), parseStartupLocation("""{"longitude":116.3971,"latitude":39.9082}"""))
        // All failing returns null (caller uses SHANGHAI_CENTER)
        assertNull(fetchStartupLocation(Sender { _, _ -> throw java.io.IOException("offline") }) { true })
    }
}
