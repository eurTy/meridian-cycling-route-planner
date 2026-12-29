package cn.meridian.pocket

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class MapRenderTest {
    @Test fun onlySwiftShaderUsesNativeMarkerTextures(){
        assertTrue(needsMarkerTextures("Android Emulator OpenGL ES Translator (Google SwiftShader)"))
        assertTrue(needsMarkerTextures("ANGLE (Google, Vulkan 1.3.0 SwiftShader Device)"))
        assertFalse(needsMarkerTextures("Android Emulator OpenGL ES Translator (NVIDIA GeForce RTX)"))
        assertFalse(needsMarkerTextures("Adreno (TM) 740"))
        assertFalse(needsMarkerTextures("Mali-G78"))
        assertFalse(needsMarkerTextures(null))
    }

    private fun loadBase(name:String)=File("../../src/shared/styles/$name.json").readText()
    private fun features(json:String)=JsonParser.parseString(json).asJsonObject
        .getAsJsonArray("features").map { it.asJsonObject }

    @Test fun overviewPreservesOrderedCornersAndNeverChangesSource(){
        val points=List(10_001){i->Place(100+i*.0001,if(i==4_321)20.02 else 20.0)}
        val subset=overviewPoints(points)
        assertEquals(2000,subset.size)
        assertSame(points.first(),subset.first())
        assertSame(points.last(),subset.last())
        assertTrue(subset.contains(points[4_321]))
        assertTrue(subset.zipWithNext().all{(a,b)->a.lon<b.lon})
        assertSame(subset,overviewPoints(subset))
        assertEquals(10_001,points.size)
    }

    @Test fun lowZoomSegmentsKeepFerryAndLegTransitionsWhileDetailUsesEveryVertex(){
        val points=List(12_001){i->Place(109+i*.0001,25.0)}
        val line=Track(points,spans=listOf(Span(1000,1250,"ferry")))
        val plan=Plan(listOf(Pin(points.first()),Pin(points[4800]),Pin(points.last())),
            legModes=listOf(Strategy.MAIN,Strategy.SHORT))
        fun segments(low:Boolean)=JsonParser.parseString(MapStyles.buildRouteSegmentsGeoJson(plan,line,MapCrs.WGS84,low))
            .asJsonObject.getAsJsonArray("features").map{ it.asJsonObject }
        val lod=segments(true)
        val full=segments(false)
        fun count(low:Boolean)=segments(low).sumOf{ it.getAsJsonObject("geometry").getAsJsonArray("coordinates").size() }
        assertTrue(count(true) in 1900..2100)
        assertEquals(points.size+full.size-1,count(false))
        assertEquals(full.size,lod.size)
        assertEquals(listOf(RoutePalette.MAIN,RoutePalette.FERRY,RoutePalette.MAIN,RoutePalette.SHORTEST),
            lod.map{it.getAsJsonObject("properties").get("color").asString})
        for(i in lod.indices){
            val a=lod[i].getAsJsonObject("geometry").getAsJsonArray("coordinates")
            val b=full[i].getAsJsonObject("geometry").getAsJsonArray("coordinates")
            assertEquals(b.first(),a.first())
            assertEquals(b.last(),a.last())
        }
        assertEquals(12_001,line.nodes.size)
    }

    @Test fun hidingBendsPreservesIndicesAndNumberedViaIcons(){
        val pins=List(6){ Pin(Place(115.9+it*.01,28.6),shape=it==1 || it==3) }
        fun icons(show:Boolean)=features(MapStyles.buildPinsGeoJson(pins,MapCrs.WGS84,showBends=show))
            .map { it.getAsJsonObject("properties") }
            .map { it["index"].asInt to it["icon"].asString }
        assertEquals(listOf(0 to "pin-start",2 to "pin-via-1",4 to "pin-via-2",5 to "pin-end"),icons(false))
        assertEquals(listOf(0 to "pin-start",1 to "pin-bend",2 to "pin-via-1",3 to "pin-bend",
            4 to "pin-via-2",5 to "pin-end"),icons(true))
    }

    @Test fun nativeCueFeaturesCarryOnlyMarkerImagesAndRetainStableIds(){
        val cues=CueKind.entries.map { CuePoint(id=it.wireId,kind=it,text=it.label,point=Place(115.9,28.6)) }
        val properties=features(MapStyles.buildCuesGeoJson(cues,MapCrs.WGS84)).map { it.getAsJsonObject("properties") }
        assertEquals(cues.map { it.id },properties.map { it["id"].asString })
        assertEquals(cues.map { "cue-${it.kind.wireId}" },properties.map { it["icon"].asString })
        assertTrue(properties.none { it.has("bubble") })
    }

    @Test fun pinsDraggedPinsCuesAndCursorCoincideWithTheDisplayedRouteInBothCoordinateSystems(){
        val nodes=listOf(Place(115.89,28.68),Place(115.91,28.69),Place(115.95,28.70))
        val pins=nodes.map { Pin(it) }
        val via=nodes[1]
        fun coords(feature:JsonObject)=feature.getAsJsonObject("geometry").getAsJsonArray("coordinates")
        for(crs in MapCrs.entries){
            val line=coords(features(MapStyles.buildRouteSegmentsGeoJson(Plan(pins),Track(nodes),crs)).single())
            val anchor=line[1].asJsonArray
            val expected=via.toDisplay(crs)
            assertEquals(expected.lon,anchor[0].asDouble,1e-7)
            assertEquals(expected.lat,anchor[1].asDouble,1e-7)
            assertEquals(anchor,coords(features(MapStyles.buildPinsGeoJson(pins,crs))[1]))
            val dragged=MapStyles.buildPinsGeoJson(pins,crs,draggedIndex=1,draggedPoint=nodes.last())
            assertEquals(line[2],coords(features(dragged)[1]))
            assertEquals(anchor,coords(features(MapStyles.buildCuesGeoJson(listOf(CuePoint(point=via)),crs)).single()))
            assertEquals(anchor,coords(features(MapStyles.buildCursorGeoJson(via,crs)).single()))
        }
    }

    @Test fun offlineAndOnlineVectorsHaveNativeTextAndUniqueBubbleLayers(){
        val opts=MapStyleOptions(BasemapId.OSM,hillshade=false)
        val fresh=MapStyles.buildStyleJson(opts,::loadBase)
        for(json in listOf(fresh,MapStyles.restoreOfflineVectors(fresh,opts))){
            val style=JsonParser.parseString(json).asJsonObject
            val layers=style.getAsJsonArray("layers").map{it.asJsonObject}
            val ids=layers.map{it.get("id").asString}
            assertEquals(ids.distinct().size,ids.size)
            assertTrue("cue-bubbles" in ids)
            assertFalse("terrain-hillshade" in ids)
            assertTrue(layers.any { layer ->
                val layout=layer.getAsJsonObject("layout")
                layout?.get("text-field").toString().contains("name:zh-Hans") && layout?.has("text-font")==true
            })
        }
    }

    private fun assertMarkerLayers(style:JsonObject){
        val layers=style.getAsJsonArray("layers").map { it.asJsonObject }
        val sources=style.getAsJsonObject("sources")
        for((id,source) in mapOf("pins-layer" to "pins-src","cues-layer" to "cues-src","cursor-layer" to "cursor-src")) {
            val layer=layers.single { it["id"].asString==id }
            assertEquals("symbol",layer["type"].asString)
            assertEquals(source,layer["source"].asString)
            assertTrue(sources.has(source))
            val layout=layer.getAsJsonObject("layout")
            assertFalse("$id must not be disabled",layout["visibility"]?.asString=="none")
            assertTrue(layout["icon-allow-overlap"].asBoolean)
            assertFalse(layout["icon-ignore-placement"].asBoolean)
            assertTrue(layout["icon-padding"].asInt >= 2)
            if(id=="cursor-layer")assertEquals("pin-cursor",layout["icon-image"].asString)
            else assertEquals(listOf("get","icon"),layout["icon-image"].asJsonArray.map { it.asString })
        }
        val composeOnly=if(sources.has("offline"))listOf("cue-bubbles","offline-pin-text") else listOf("cue-bubbles")
        for(id in composeOnly){
            val layer=layers.single { it["id"].asString==id }
            assertEquals(id,"none",layer.getAsJsonObject("layout")["visibility"].asString)
        }
    }

    @Test fun sixBasemapsLeaveBubblesToComposeAndMarkersToMapLibre(){
        for(bm in BasemapId.entries)for(dark in listOf(false,true)){
            val json=MapStyles.buildStyleJson(MapStyleOptions(bm,dark=dark),::loadBase)
            assertMarkerLayers(JsonParser.parseString(json).asJsonObject)
        }
    }

    @Test fun offlineRecoveryDropsRemoteSpriteAndResetsLegacyBubbleVisibility(){
        val options=MapStyleOptions(BasemapId.OSM)
        val cached=JsonParser.parseString(MapStyles.buildStyleJson(options,::loadBase)).asJsonObject
        cached.addProperty("sprite","https://tiles.openfreemap.org/sprites/ofm_f384/ofm")
        cached.getAsJsonArray("layers").single { it.asJsonObject["id"].asString=="cue-bubbles" }
            .asJsonObject.getAsJsonObject("layout").addProperty("visibility","visible")
        val bundled=JsonParser.parseString(File("src/main/assets/style.json").readText()).asJsonObject
        bundled.add("sprite",cached["sprite"])
        for(dark in listOf(false,true)){
            val opts=options.copy(dark=dark)
            val restored=MapStyles.restoreOfflineVectors(cached.toString(),opts)
            val fallback=MapStyles.buildOfflineFallbackStyle(bundled.toString(),opts)
            for(json in listOf(restored,fallback,MapStyles.restoreOfflineVectors(restored,opts))){
                val style=JsonParser.parseString(json).asJsonObject
                assertFalse(style.has("sprite"))
                assertMarkerLayers(style)
            }
        }
    }

    @Test fun terrainAndContoursSwitchIndependentlyWithoutForeignOffsets(){
        for(bm in listOf(BasemapId.OSM,BasemapId.CYCLOSM,BasemapId.STRAVA_HEATMAP)){
            val json=MapStyles.buildStyleJson(MapStyleOptions(bm,hillshade=false,showContours=true),::loadBase)
            val sources=JsonParser.parseString(json).asJsonObject.getAsJsonObject("sources")
            assertTrue(sources.has("terrain-contours"))
            assertFalse(sources.has("terrain-dem"))
        }
        val amap=MapStyles.buildStyleJson(MapStyleOptions(BasemapId.AMAP_ROAD,showContours=true),::loadBase)
        assertFalse(amap.contains("terrain-contours"))
        assertNull(contourArea(9.5,111.0,28.0,112.0,29.0))
        val a=contourArea(16.0,111.0,28.0,112.0,29.0)!!
        assertTrue((a.x1-a.x0+1)*(a.y1-a.y0+1)<=12)
    }

    @Test fun contourFragmentsRemovedRegardlessOfElevationButCoherentRidgesRemain(){
        for(base in listOf(-100f,100f,3000f)){
            val size=80
            val plane=FloatArray(size*size) {i->base-5+if(abs(i%size-40)<4 && abs(i/size-40)<4)10 else 0}
            assertTrue(traceContours(plane,size,size,50).isEmpty())
            val ramp=FloatArray(size*size){i->base+(i%size-40)*.5f}
            val lines=traceContours(ramp,size,size,50)
            assertEquals(1,lines.size)
            assertTrue(lines.single().all{abs(it.x-40.0)<.001})
            assertTrue(abs(lines.single().first().y-lines.single().last().y)>70)
        }
    }

    @Test fun offlineNamesRequireAnActualDistinctLabelAndAvoidBendAndCueCollisions(){
        val line=Plan(listOf(
            Pin(Place(109.0,25.0),label="起步路"),
            Pin(Place(109.1,25.0),shape=true,label="不可见"),
            Pin(Place(109.2,25.0),label="起步路"),
            Pin(Place(109.3,25.0),label="补给点"),
            Pin(Place(109.4,25.0),label="109.4,25.0"),
            Pin(Place(109.5,25.0))),
            cues=listOf(CuePoint(text="补给点",point=Place(109.3,25.0))))
        val cached=mapOf(bucket(line.pins.last().point) to Address("东湖区"))
        val names=offlinePinLabels(line,cached)
        assertEquals(listOf("起步路","东湖区"),names.map{it.name})
        val fc=JsonParser.parseString(MapStyles.pinNameFeatures(names)).asJsonObject
        assertEquals(2,fc.getAsJsonArray("features").size())
        val style=MapStyles.buildOfflineFallbackStyle(File("src/main/assets/style.json").readText(),MapStyleOptions(BasemapId.OSM))
        assertTrue(style.contains("offline-pin-text"))
        assertFalse(style.contains("http:"))
    }

    @Test fun mapFrameIdentifierDistinguishesReplacedLines(){
        val points=listOf(Place(110.0,30.0),Place(110.01,30.02))
        val plan=Plan(points.map{Pin(it)})
        val track=Track(points)
        val a=MapStyles.buildRouteSegmentsGeoJson(plan,track,MapCrs.WGS84,renderId=7L)
        val b=MapStyles.buildSimpleLineGeoJson(points,MapCrs.WGS84,renderId=8L)
        assertTrue(a.contains("\"renderId\":7"))
        assertTrue(b.contains("\"renderId\":8"))
    }
}
