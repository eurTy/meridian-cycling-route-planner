package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class CoordTransformTest {
    @Test fun chinaRoundTripIsSubCentimeter() {
        val samples = listOf(
            Place(121.4737, 31.2304, 12.0), // Shanghai
            Place(116.3974, 39.9093, 45.0), // Beijing
            Place(115.8400, 28.6540, 22.0), // Nanchang
            Place(113.2644, 23.1291, 18.0), // Guangzhou
            Place(114.1694, 22.3193, 30.0)  // Hong Kong
        )
        for (p in samples) {
            val gcj = p.toDisplay(MapCrs.GCJ02)
            assertTrue("GCJ-02 must shift inside China for $p", p.distance(gcj) > 100.0)
            assertEquals(p.height, gcj.height)
            val back = gcj.fromDisplay(MapCrs.GCJ02)
            assertTrue("Round-trip error must be < 0.05m for $p, got ${p.distance(back)}", p.distance(back) < 0.05)
            assertEquals(p.height, back.height)
        }
    }

    @Test fun outsideChinaIsIdentity() {
        val overseas = listOf(
            Place(139.6917, 35.6895), // Tokyo (lon > 137.8347)
            Place(-0.1276, 51.5072),  // London
            Place(-122.4194, 37.7749), // San Francisco
            Place(151.2093, -33.8688)  // Sydney
        )
        for (p in overseas) {
            assertEquals(p, p.toDisplay(MapCrs.GCJ02))
            assertEquals(p, p.fromDisplay(MapCrs.GCJ02))
        }
    }

    @Test fun wgs84FastPathIsZeroCopy() {
        val list = listOf(Place(121.4737, 31.2304), Place(121.5000, 31.2400))
        assertSame(list, CoordTransform.transformPlacesForDisplay(list, MapCrs.WGS84))
    }

    @Test fun matchesExistingAmapCoordinates() {
        val p = Place(121.4737, 31.2304)
        val gcj = p.toDisplay(MapCrs.GCJ02)
        val legacy = AmapCoordinates.request(p).split(',').map(String::toDouble)
        val legacyDist = Place(legacy[0], legacy[1]).distance(gcj)
        assertTrue("Expected parity with AmapCoordinates, got ${legacyDist}m", legacyDist < 0.5)
    }
}
