package cn.meridian.pocket

import java.io.File
import org.junit.Assert.*
import org.junit.Test

internal val testEngineRoot: File
    get() = File(checkNotNull(System.getProperty("meridian.testEngine")) { "Use the Android Gradle test task" })

class SharedProfilesTest {
    @Test fun signalWaitChargedOnceAtMessageEndAndNeverAddedToMileage() {
        val path = listOf(Place(115.8,28.6,12.0),Place(115.801,28.6,12.0),Place(115.802,28.6,12.0))
        fun online(tag: String) = parseBRouter("""{"features":[{
          "geometry":{"type":"LineString","coordinates":[[115.8,28.6,12],[115.801,28.6,12],[115.802,28.6,12]]},
          "properties":{"messages":[[],[115802000,28600000,0,198,0,0,0,0,0,"highway=primary","$tag"]]}
        }]}""",path)
        val signal = online("crossing=yes highway=traffic_signals barrier=no")
        val noSignal = online("other:highway=traffic_signals highway=traffic_signals_extra")
        assertEquals(55.0, signal.roads.adjustment - noSignal.roads.adjustment, 0.0)
        assertEquals(noSignal.meters, signal.meters, 0.0)
        assertEquals(0.0, roadTrack(path,List(2){"route=ferry bicycle=yes"},Provider.LOCAL,
            signalEdges=setOf(0,1)).roads.adjustment,0.0)
    }

    @Test fun desktopAndAndroidUseTheSameRoutingInputs() {
        val desktop = File("../../resources/profiles")
        val installed = File(testEngineRoot,"profiles2")
        val profiles = listOf("cycling-main-road.brf", "cycling-distance.brf", "cycling-frontage-first.brf")
        assertEquals(profiles.sorted(), installed.listFiles()!!.filter { it.extension == "brf" }.map { it.name }.sorted())
        profiles.forEach {
            assertArrayEquals(it, File(desktop,it).readBytes(), File(installed,it).readBytes())
        }
        assertTrue(File(testEngineRoot,"segments4/E115_N25.rd5").length() > 0)
    }
}
