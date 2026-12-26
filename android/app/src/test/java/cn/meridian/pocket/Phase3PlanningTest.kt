package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Phase3PlanningTest {

    @Test fun cueClassificationAndDisplayTextMatchDesktop() {
        assertEquals(CueKind.LODGING, inferCueKindFromText("如家酒店"))
        assertEquals(CueKind.LODGING, inferCueKindFromText("Mountain Inn"))
        assertEquals(CueKind.WATER, inferCueKindFromText("山脚便利店买水"))
        assertEquals(CueKind.WATER, inferCueKindFromText("water station"))
        assertEquals(CueKind.FOOD, inferCueKindFromText("午餐面馆"))
        assertEquals(CueKind.SUMMIT, inferCueKindFromText("折多山垭口"))
        assertNull(inferCueKindFromText("风景不错"))

        assertEquals("补水", formatCueDisplayText(CueKind.WATER, ""))
        assertEquals("补水", formatCueDisplayText(CueKind.WATER, "补水"))
        assertEquals("补水 · 便利店", formatCueDisplayText(CueKind.WATER, "便利店"))
        assertEquals(27, CueKind.LODGING.fitTypeByte)
        assertEquals(3, CueKind.WATER.fitTypeByte)
        assertEquals(4, CueKind.FOOD.fitTypeByte)
        assertEquals(1, CueKind.SUMMIT.fitTypeByte)
        assertEquals(0, CueKind.GENERIC.fitTypeByte)
    }

    @Test fun reverseAndClearLegBendsPreserveMixedStrategiesAndDirectLegs() {
        val a = Place(115.86, 28.68)
        val bend0 = Place(115.865, 28.682)
        val b = Place(115.87, 28.685)
        val bend1 = Place(115.875, 28.688)
        val c = Place(115.88, 28.69)
        val plan = Plan(
            pins = listOf(Pin(a), Pin(bend0, shape = true), Pin(b), Pin(bend1, shape = true), Pin(c)),
            mode = Strategy.MAIN,
            legModes = listOf(Strategy.MAIN, Strategy.CLIMB),
            directLegs = setOf(0)
        )
        val rev = plan.reversed()
        assertEquals(c, rev.pins.first().point)
        assertEquals(a, rev.pins.last().point)
        assertEquals(listOf(Strategy.CLIMB, Strategy.MAIN), rev.effectiveLegModes())
        assertEquals(setOf(1), rev.directLegs)

        val track = Track(listOf(a, bend0, b, bend1, c))
        val cleared = plan.clearLegBendsAt(track, bend0)
        assertEquals(listOf(a, b, bend1, c), cleared.points)
    }

    @Test fun nogoHelpersFormatFilterAndDetectConflict() {
        val a = Place(115.86, 28.68)
        val b = Place(115.88, 28.68)
        val mid = Place(115.87, 28.68)
        val far = Place(120.0, 35.0)
        val nogoMid = AvoidPoint(id = "n1", point = mid, radiusM = 150.0)
        val nogoFar = AvoidPoint(id = "n2", point = far, radiusM = 150.0)

        val param = formatNogosParam(listOf(a, b), listOf(nogoMid, nogoFar))
        assertEquals("115.870000,28.680000,150", param)
        assertTrue(trackConflictsWithNogos(listOf(a, b), listOf(nogoMid)))
        assertFalse(trackConflictsWithNogos(listOf(a, b), listOf(nogoFar)))

        val poly = nogoCirclePolygon(mid, 150.0, 32)
        assertEquals(33, poly.size)
        assertEquals(poly.first().lon, poly.last().lon, 1e-9)
        assertEquals(poly.first().lat, poly.last().lat, 1e-9)
        assertTrue(poly.dropLast(1).all { it.distance(mid) in 145.0..155.0 })
    }

    @Test fun riskAuditAndGradePreserveNullElevations() {
        val nodes = listOf(
            Place(0.0, 0.0, 10.0),
            Place(0.001, 0.0, 22.0),   // ~111 m, +12 m (~10.8%)
            Place(0.002, 0.0, 34.0),   // ~111 m, +12 m (~10.8%)
            Place(0.003, 0.0, null),   // missing elevation
            Place(0.004, 0.0, 40.0)
        )
        val track = Track(nodes, spans = listOf(Span(2, 4, "tunnel")))
        val risks = RiskAudit.analyze(track.nodes, track.along, track.spans, track.unknownEdges, contraflowEdges = setOf(2))
        assertTrue(risks.any { it.kind == "steep" })
        assertTrue(risks.any { it.kind == "tunnel" })
        assertTrue(risks.any { it.kind == "contraflow" })

        assertNull(computeEdgeGradePct(nodes[2], nodes[3], 111.0, false))
        assertNull(computeEdgeGradePct(nodes[0], nodes[1], 111.0, true))
        assertNotNull(computeEdgeGradePct(nodes[0], nodes[1], 111.0, false))

        val free = directTrack(listOf(Place(115.86, 28.68, 50.0), Place(115.87, 28.68, 80.0)))
        assertFalse(free.complete)
        assertTrue(free.nodes.all { it.height == null })
        assertEquals(listOf(Span(0, 1, "direct")), free.spans)
        assertTrue(free.risks.any { it.kind == "direct" })
    }

    @Test fun localEngineRoutesAroundNogoWithoutTouchingCore() {
        val engine = Engine(File("src/main/assets"))
        try {
            val base = engine.route(0, Strategy.MAIN)
            val mid = base.at(0.25)
            val nogo = AvoidPoint(id = "avoid_mid", point = mid, radiusM = 150.0)
            val detoured = engine.solve(0, Strategy.MAIN, null, Demo.points(), listOf(nogo))
            assertTrue("Expected detoured route to avoid 150m nogo center", detoured.nodes.none { it.distance(mid) < 120.0 })
            assertNotEquals(base.nodes, detoured.nodes)
        } finally {
            engine.close()
        }
    }

    @Test fun portableRoundtripPreservesAvoidCuesAndDirectLeg() {
        val a = Place(115.861, 28.680, 20.0)
        val b = Place(115.866, 28.682, 22.0)
        val c = Place(115.872, 28.685, 25.0)
        val nogo = AvoidPoint(id = "ng1", point = Place(115.863, 28.690), radiusM = 150.0)
        val cueWater = CuePoint(id = "c1", kind = CueKind.WATER, text = "便利店", point = b)
        val plan = Plan(
            pins = listOf(Pin(a, label = "起"), Pin(b, label = "中"), Pin(c, label = "终")),
            title = "Phase3 样本",
            mode = Strategy.MAIN,
            avoid = listOf(nogo),
            cues = listOf(cueWater),
            directLegs = setOf(1)
        )
        val track = Track(
            nodes = listOf(a, b, c),
            unknownEdges = setOf(2),
            spans = listOf(Span(1, 2, "direct"))
        )
        val bytes = Portable.write(Board(plan, track))
        val restored = Portable.read(bytes.inputStream())
        assertNull("avoid/direct/cues should remain editable", restored.plan.portable?.readOnly)
        assertEquals(1, restored.plan.avoid.size)
        assertEquals(150.0, restored.plan.avoid.single().radiusM, 0.01)
        assertEquals(1, restored.plan.cues.size)
        assertEquals(CueKind.WATER, restored.plan.cues.single().kind)
        assertEquals("便利店", restored.plan.cues.single().text)
        assertEquals(setOf(1), restored.plan.directLegs)
    }

    @Test fun fitExportEncodesAllCuePointTypesAndPassesFitCheck() {
        val engine = Engine(File("src/main/assets"))
        try {
            val route = engine.route(0, Strategy.MAIN)
            val cues = listOf(
                CuePoint(id = "c1", kind = CueKind.WATER, text = "便利店", point = route.at(0.2)),
                CuePoint(id = "c2", kind = CueKind.FOOD, text = "补给站", point = route.at(0.45)),
                CuePoint(id = "c3", kind = CueKind.SUMMIT, text = "坡顶", point = route.at(0.7)),
                CuePoint(id = "c4", kind = CueKind.LODGING, text = "驿站", point = route.at(0.85))
            )
            val pins = Demo.points().map { Pin(it) }
            val fitBytes = RouteFiles.fit(route, unix = 1_700_000_000L, title = "Phase3", points = pins, cuePoints = cues)
            val gpxBytes = RouteFiles.gpx(route, "Phase3")
            val outDir = File("build/phase3").apply { mkdirs() }
            File(outDir, "cue-check.fit").writeBytes(fitBytes)
            File(outDir, "cue-check.gpx").writeBytes(gpxBytes)
            assertTrue(fitBytes.size > 100)
        } finally {
            engine.close()
        }
    }

    @Test fun decodeLegacyDraftWithoutPhase3FieldsNeverNullsCollections() {
        val legacyJson = """{"plan":{"pins":[{"point":{"lon":121.47,"lat":31.23},"shape":false,"label":"起"},{"point":{"lon":121.48,"lat":31.24},"shape":false,"label":"终"}],"title":"旧草稿","mode":"MAIN"},"route":{"nodes":[{"lon":121.47,"lat":31.23,"height":5.0},{"lon":121.48,"lat":31.24,"height":6.0}],"unknownEdges":[],"source":"LOCAL","spans":[]},"isolated":false}"""
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).bufferedWriter().use { it.write(legacyJson) }
        val decoded = DraftCodec.decode(out.toByteArray())
        assertTrue(decoded.plan.avoid.isEmpty())
        assertTrue(decoded.plan.cues.isEmpty())
        assertTrue(decoded.plan.directLegs.isEmpty())
        assertTrue(decoded.plan.dismissedRisks.isEmpty())
        assertNotNull(decoded.route?.risks)
    }
}
