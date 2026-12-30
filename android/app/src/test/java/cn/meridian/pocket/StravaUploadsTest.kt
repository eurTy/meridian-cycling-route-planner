package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class StravaUploadsTest {
    private val app = StravaApp("7", "fake")
    private fun account(id: String) = StravaAccount(app, StravaGrant(id, "fake-access", "fake-refresh", Long.MAX_VALUE,
        setOf("activity:write"), false))
    private fun ride(key: String) = MeridianDb.RideRow().apply { id = key; rawSha256 = key; startTimeMs = 100L }
    private val file: (MeridianDb.RideRow) -> StravaRideFile = { StravaRideFile("fit", "original".toByteArray()) }

    @Test fun throttleBeforePostLeavesBothSameNameRidesRetryable() {
        val requests = mutableListOf<String>()
        withStub({ path, _, _ ->
            requests += path
            when {
                requests.size == 1 -> 429 to ""
                path == "/oauth/token" -> 200 to """{"access_token":"new","refresh_token":"later","expires_at":9999999999}"""
                else -> 201 to """{"activity_id":${requests.size}}"""
            }
        }) { base ->
            val vault = FakeVault(StravaAccount(app, account("a").grant!!.copy(expires = 1)))
            val ledger = mutableMapOf<String, UploadEntry>()
            val queue = StravaUploads(StravaAuth(vault, base), ledger, {}, file)
            val rows = listOf(ride("one"), ride("two")).onEach { it.title = "Saturday" }
            queue.run(rows, UploadMode.BATCH)
            assertEquals(listOf("/oauth/token"), requests)
            queue.run(rows, UploadMode.BATCH)
            assertEquals("3", ledger["a/one"]?.activity)
            assertEquals("4", ledger["a/two"]?.activity)
            assertEquals(4, requests.size)
        }
    }

    @Test fun resumeAfterThrottleAndDeduplicate() {
        val times = mutableListOf<Long>()
        val posts = mutableListOf<String>()
        withStub({ path, body, _ ->
            when (path) {
                "/api/v3/uploads" -> { posts.add(body); 201 to """{"id_str":"9900000000000000012"}""" }
                "/api/v3/uploads/9900000000000000012" -> {
                    times += System.nanoTime()
                    if (times.size == 1) 429 to "" else 200 to """{"activity_id":9823456789012345678}"""
                }
                else -> 400 to "{}"
            }
        }) { base ->
            val vault = FakeVault(account("1"))
            var saved = mapOf<String, UploadEntry>()
            val rows = listOf(ride("ride"))
            fun restart() = StravaUploads(StravaAuth(vault, base), saved.toMutableMap(), { saved = it.toMap() }, file)
            restart().run(rows, UploadMode.BATCH)
            assertEquals("9900000000000000012", saved["1/ride"]?.upload)
            assertTrue(saved["1/ride"]!!.error!!.contains("频繁"))
            restart().run(rows, UploadMode.RESUME)
            restart().run(rows, UploadMode.SINGLE)
            assertEquals(1, posts.size)
            assertTrue(posts[0].contains("original"))
            assertTrue(posts[0].contains("ride.fit"))
            assertEquals("9823456789012345678", saved["1/ride"]?.activity)
            assertTrue(times[1] - times[0] >= 1_000_000_000L)
        }
    }

    @Test fun autoOnlyAfterImportAndIndependentAccounts() {
        var posts = 0
        withStub({ _, _, _ ->
            posts++
            if (posts == 2) 200 to """{"error":"invalid file","activity_id":3}"""
            else 400 to """{"error":"ride.fit duplicate of activity <a href='/activities/42'>Ride</a>"}"""
        }) { base ->
            val auth = StravaAuth(FakeVault(account("a")), base)
            val ledger = mutableMapOf<String,UploadEntry>()
            val q = StravaUploads(auth, ledger, {}, file)
            val old = ride("old")
            val new = ride("new")
            q.run(listOf(old), UploadMode.AUTO)
            auth.automatic(true)
            q.run(listOf(new, ride("route").apply { startTimeMs = 0 }), UploadMode.AUTO)
            assertEquals(1, posts)
            q.run(listOf(new, old), UploadMode.BATCH)
            assertEquals(2, posts)
            assertNotNull(ledger["a/old"]?.error)
            assertNull(ledger["a/old"]?.activity)
            assertEquals("42", ledger["a/new"]?.activity)
            assertTrue(q.snapshot("b").isEmpty())
            assertEquals("123", stravaDuplicate("ride.gpx duplicate of activity 123"))
            assertNull(stravaDuplicate("duplicate file 123"))
        }
    }

    @Test fun gpxKeepsTimesAndRejectsPlans() {
        fun segment(s: Int) = """<trkseg><trkpt lat="7" lon="2"><time>2026-01-01T00:00:0${s}Z</time></trkpt></trkseg>"""
        val data = "<gpx><trk>" + segment(0) + segment(1) + "</trk></gpx>"
        val result = String(timedGpx(data.toByteArray(), false))
        assertTrue(result.contains("</trkseg><trkseg>"))
        assertTrue(result.contains("2026-01-01T00:00:01Z"))
        assertTrue(runCatching { timedGpx(data.replace("trk", "rte").toByteArray(), false) }.isFailure)
        assertTrue(runCatching { timedGpx(data.replace("<trk>", "<trk><type>running</type>").toByteArray(), false) }.isFailure)
    }

    @Test fun buildPastActivityGpxProducesMonotonicPastTimestampsAndPreservesElevation() {
        val endTimeMs = 1_767_100_000_000L // 2025-12-30T13:06:40Z
        // Dense points spanning ~1.5 km with mixed elevation (some null, some present)
        val densePoints = listOf(
            Place(121.47000, 31.23000, 12.5),
            Place(121.47001, 31.23000, 13.0), // ~1 m away -> same integer second, skipped
            Place(121.47002, 31.23000, 13.5), // ~2 m away -> same integer second, skipped
            Place(121.47500, 31.23500, null), // ~730 m away -> kept without <ele>
            Place(121.48000, 31.24000, 28.0)  // ~1460 m total -> final point kept
        )
        val bytes = buildPastActivityGpx("浦江 <环线> & 测试", densePoints, endTimeMs = endTimeMs)
        val xml = String(bytes, Charsets.UTF_8)

        assertTrue(xml.contains("""version="1.1""""))
        assertTrue(xml.contains("<type>cycling</type>"))
        assertTrue(xml.contains("<trk><name>浦江 &lt;环线&gt; &amp; 测试</name>"))
        assertTrue(xml.contains("<ele>12.5</ele>"))
        assertTrue(xml.contains("<ele>28.0</ele>"))
        assertTrue(xml.contains("""<trkpt lat="31.235" lon="121.475"><time>"""))

        val isoPattern = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$""")
        val metaTime = Regex("""<metadata><time>([^<]+)</time></metadata>""").find(xml)?.groupValues?.get(1)
        assertNotNull(metaTime)
        assertTrue(isoPattern.matches(metaTime!!))

        val ptTimes = Regex("""<trkpt[^>]*>(?:<ele>[^<]*</ele>)?<time>([^<]+)</time></trkpt>""")
            .findAll(xml).map { it.groupValues[1] }.toList()
        assertEquals(3, ptTimes.size)
        assertEquals(metaTime, ptTimes.first())
        val epochs = ptTimes.map {
            assertTrue("Expected UTC ISO-8601: $it", isoPattern.matches(it))
            java.time.Instant.parse(it).epochSecond
        }
        assertTrue(epochs.zipWithNext().all { (a, b) -> b > a })
        assertEquals(endTimeMs / 1000L, epochs.last())
        val distM = (1..densePoints.lastIndex).sumOf { densePoints[it - 1].distance(densePoints[it]) }
        val durationSec = epochs.last() - epochs.first()
        assertTrue("Duration $durationSec s should stay within 5.0 m/s pace for $distM m", durationSec >= 60L && distM / durationSec <= 5.0)

        // Generated GPX also passes strict timedGpx validation
        assertTrue(timedGpx(bytes, false).isNotEmpty())

        // Empty / single / invalid points must throw StravaProblem
        assertTrue(runCatching { buildPastActivityGpx("空", emptyList(), endTimeMs) }.exceptionOrNull() is StravaProblem)
        assertTrue(runCatching { buildPastActivityGpx("单点", listOf(Place(121.47, 31.23)), endTimeMs) }.exceptionOrNull() is StravaProblem)
        assertTrue(runCatching { buildPastActivityGpx("越界", listOf(Place(121.47, 31.23), Place(999.0, 31.23)), endTimeMs) }.exceptionOrNull() is StravaProblem)
    }

    @Test fun uploadPlannedRoutePollsActivityAndHidesFromHome() {
        val requests = mutableListOf<Pair<String, String>>()
        withStub({ path, body, _ ->
            requests += path to body
            when (path) {
                "/api/v3/uploads" -> 201 to """{"id_str":"77001"}"""
                "/api/v3/uploads/77001" -> 200 to """{"activity_id":123456789}"""
                "/api/v3/activities/123456789" -> 200 to """{"id":123456789,"hide_from_home":true}"""
                else -> 400 to "{}"
            }
        }) { base ->
            val uploads = StravaUploads(StravaAuth(FakeVault(account("1")), base), mutableMapOf(), {}, file)
            val points = listOf(Place(121.47, 31.23, 10.0), Place(121.48, 31.24, 15.0))
            val activityId = uploads.uploadPlannedRoute("滨江夜骑", points, nowMs = 1_767_100_000_000L, pollDelayMs = { 0L })
            assertEquals(123456789L, activityId)
            assertEquals(listOf("/api/v3/uploads", "/api/v3/uploads/77001", "/api/v3/activities/123456789"), requests.map { it.first })
            assertTrue(requests[0].second.contains("meridian-plan-1767100000000.gpx"))
            assertTrue(requests[0].second.contains("name=\"data_type\""))
            assertTrue(requests[0].second.contains("name=\"name\""))
            assertTrue(requests[0].second.contains("<type>cycling</type>"))
            assertEquals("""{"hide_from_home":true}""", requests[2].second)
        }
    }

    @Test fun uploadPlannedRouteExtractsDuplicateAndIgnoresHideFailure() {
        var hideAttempted = false
        withStub({ path, _, _ ->
            when (path) {
                "/api/v3/uploads" -> 400 to """{"error":"meridian-plan-1.gpx duplicate of activity <a href='/activities/987654321'>Ride</a>"}"""
                "/api/v3/activities/987654321" -> {
                    hideAttempted = true
                    500 to """{"message":"internal error"}"""
                }
                else -> 400 to "{}"
            }
        }) { base ->
            val uploads = StravaUploads(StravaAuth(FakeVault(account("1")), base), mutableMapOf(), {}, file)
            val points = listOf(Place(121.47, 31.23), Place(121.48, 31.24))
            val activityId = uploads.uploadPlannedRoute("重复路线", points, nowMs = 1_767_100_000_000L, pollDelayMs = { 0L })
            assertEquals(987654321L, activityId)
            assertTrue(hideAttempted)
            assertEquals("456789", stravaDuplicate("meridian-plan-1.gpx duplicate of activity 456789"))
            assertEquals("456789", stravaDuplicate("duplicate of activity #456789"))
        }
    }
}
