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
}
