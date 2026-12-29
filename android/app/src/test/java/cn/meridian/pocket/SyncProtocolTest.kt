package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class SyncProtocolTest {
    private fun summary(
        id: String = "doc_1",
        rev: Int = 1,
        hash: String = "a".repeat(64),
        parent: String? = null,
        updatedAt: Long = 1000L,
        deleted: Boolean = false
    ) = SyncBookSummary(id, "测试路线", rev, hash, parent, updatedAt, 5000.0, 2, deleted)

    @Test fun pairingUriRoundtripAndValidation() {
        val payload = PairingPayload(
            v = 1,
            deviceId = "desk_1234",
            name = "My PC",
            hosts = listOf("192.168.1.10", "100.64.0.2"),
            port = 48443,
            certSha256 = "ab".repeat(32),
            pairToken = "0123456789abcdef0123456789abcdef"
        )
        val uri = SyncProtocol.buildPairingUri(payload)
        assertEquals(payload, SyncProtocol.parsePairingUri(uri))
        assertNull(SyncProtocol.parsePairingUri("https://example.com"))
        assertNull(SyncProtocol.parsePairingUri(uri.replace("v=1", "v=2")))
        assertNull(SyncProtocol.parsePairingUri(uri.replace("ab".repeat(32), "bad")))
    }

    @Test fun reconcileHandlesAllSixActionKinds() {
        val local = listOf(
            summary("same", 2, "1".repeat(64)),
            summary("local_only", 1, "2".repeat(64)),
            summary("ff_remote", 1, "3".repeat(64)),
            summary("ff_local", 2, "4".repeat(64), parent = "5".repeat(64)),
            summary("conflict", 2, "6".repeat(64), parent = "0".repeat(64)),
            summary("del_remote", 1, "7".repeat(64), updatedAt = 100L),
            summary("del_local", 1, "b".repeat(64), updatedAt = 200L, deleted = true)
        )
        val remote = listOf(
            summary("same", 2, "1".repeat(64)),
            summary("remote_only", 1, "8".repeat(64)),
            summary("ff_remote", 2, "9".repeat(64), parent = "3".repeat(64)),
            summary("ff_local", 1, "5".repeat(64)),
            summary("conflict", 2, "a".repeat(64), parent = "0".repeat(64)),
            summary("del_remote", 1, "7".repeat(64), updatedAt = 200L, deleted = true),
            summary("del_local", 1, "b".repeat(64), updatedAt = 100L)
        )
        val map = SyncProtocol.reconcileSyncIndex(local, remote).associate { it.documentId to it.kind }
        assertEquals(SyncActionKind.SKIP, map["same"])
        assertEquals(SyncActionKind.PUSH, map["local_only"])
        assertEquals(SyncActionKind.PULL, map["remote_only"])
        assertEquals(SyncActionKind.PULL, map["ff_remote"])
        assertEquals(SyncActionKind.PUSH, map["ff_local"])
        assertEquals(SyncActionKind.CONFLICT, map["conflict"])
        assertEquals(SyncActionKind.DELETE_LOCAL, map["del_remote"])
        assertEquals(SyncActionKind.DELETE_REMOTE, map["del_local"])
    }

    @Test fun syncEnginePullsPushesSkipsAndPreservesConflicts() {
        val localItems = mutableMapOf(
            "same" to summary("same", 1, "1".repeat(64)),
            "push_me" to summary("push_me", 1, "2".repeat(64)),
            "conflict" to summary("conflict", 2, "3".repeat(64), parent = "0".repeat(64))
        )
        val remoteItems = listOf(
            summary("same", 1, "1".repeat(64)),
            summary("pull_me", 1, "4".repeat(64)),
            summary("conflict", 2, "5".repeat(64), parent = "0".repeat(64))
        )
        val confirmed = mutableListOf<String>()
        val pulledIds = mutableListOf<String>()
        val pushedIds = mutableListOf<String>()
        val conflictIds = mutableListOf<String>()

        val transport = object : SyncTransport {
            override fun fetchIndex() = remoteItems
            override fun downloadBook(documentId: String, manifestSha256: String) = byteArrayOf(1, 2, 3)
            override fun uploadBook(documentId: String, bytes: ByteArray) = localItems.getValue(documentId)
            override fun deleteBook(documentId: String) = true
        }
        val store = object : LocalSyncStore {
            override fun listLocalSummaries() = localItems.values.toList()
            override fun readLocalBookBytes(documentId: String) = byteArrayOf(4, 5, 6)
            override fun applyPulledBook(summary: SyncBookSummary, bytes: ByteArray) { pulledIds.add(summary.documentId) }
            override fun confirmExisting(remoteSummary: SyncBookSummary) { confirmed.add(remoteSummary.documentId) }
            override fun markLocalSynced(documentId: String, remoteSummary: SyncBookSummary) { pushedIds.add(documentId) }
            override fun applyRemoteDelete(documentId: String) {}
            override fun preserveConflictBranch(local: SyncBookSummary, remote: SyncBookSummary, remoteBytes: ByteArray) {
                conflictIds.add(local.documentId)
            }
        }
        val res = SyncEngine(transport).reconcile(store)
        assertEquals(listOf("same"), confirmed)
        assertEquals(1, res.skipped)
        assertEquals(1, res.pulled)
        assertEquals(1, res.pushed)
        assertEquals(1, res.conflicts)
        assertEquals(listOf("pull_me"), pulledIds)
        assertEquals(listOf("push_me"), pushedIds)
        assertEquals(listOf("conflict"), conflictIds)
    }

    @Test fun orderedHostsPrioritizesStaticThenDiscoveredThenSaved() {
        val desktop = PairedDesktop(
            deviceId = "d1",
            name = "PC",
            hosts = listOf("192.168.1.5", "100.64.0.2"),
            staticHost = "100.64.0.9",
            port = 48443,
            certSha256 = "c".repeat(64),
            authToken = "t".repeat(32)
        )
        assertEquals(
            listOf("100.64.0.9", "192.168.1.20", "192.168.1.5", "100.64.0.2"),
            desktop.orderedHosts("192.168.1.20")
        )
    }

    @Test fun pinnedClientValidatesFingerprintAndDynamicSyncHosts() {
        assertThrows(IllegalArgumentException::class.java) {
            SyncTls.buildPinnedClient("not-a-sha256")
        }
        val expected = "a".repeat(64)
        val client = SyncTls.buildPinnedClient(expected)
        assertNotNull(client)
        assertTrue(SyncTls.isAllowedSyncHost("192.168.1.42"))
        assertTrue(SyncTls.isAllowedSyncHost("10.0.0.8"))
        assertTrue(SyncTls.isAllowedSyncHost("172.20.10.3"))
        assertTrue(SyncTls.isAllowedSyncHost("100.64.12.34"))
        assertTrue(SyncTls.isAllowedSyncHost("127.0.0.1"))
        assertTrue(SyncTls.isAllowedSyncHost("desktop.local"))
        assertFalse(SyncTls.isAllowedSyncHost("example.com"))
        assertFalse(SyncTls.isAllowedSyncHost("8.8.8.8"))

        // Verify hostnameVerifier accepts dynamic Tailscale IP only on matching leaf cert SHA-256
        val verifier = client.hostnameVerifier
        val fakeCert = object : java.security.cert.X509Certificate() {
            override fun getEncoded(): ByteArray = byteArrayOf(1, 2, 3)
            override fun checkValidity() {}
            override fun checkValidity(date: java.util.Date?) {}
            override fun getVersion(): Int = 3
            override fun getSerialNumber(): java.math.BigInteger = java.math.BigInteger.ONE
            override fun getIssuerDN(): java.security.Principal? = null
            override fun getSubjectDN(): java.security.Principal? = null
            override fun getNotBefore(): java.util.Date? = null
            override fun getNotAfter(): java.util.Date? = null
            override fun getTBSCertificate(): ByteArray = ByteArray(0)
            override fun getSignature(): ByteArray = ByteArray(0)
            override fun getSigAlgName(): String = ""
            override fun getSigAlgOID(): String = ""
            override fun getSigAlgParams(): ByteArray = ByteArray(0)
            override fun getIssuerUniqueID(): BooleanArray? = null
            override fun getSubjectUniqueID(): BooleanArray? = null
            override fun getKeyUsage(): BooleanArray? = null
            override fun getBasicConstraints(): Int = -1
            override fun verify(key: java.security.PublicKey?) {}
            override fun verify(key: java.security.PublicKey?, sigProvider: String?) {}
            override fun toString(): String = "fake"
            override fun getPublicKey(): java.security.PublicKey? = null
            override fun hasUnsupportedCriticalExtension(): Boolean = false
            override fun getCriticalExtensionOIDs(): MutableSet<String>? = null
            override fun getNonCriticalExtensionOIDs(): MutableSet<String>? = null
            override fun getExtensionValue(oid: String?): ByteArray? = null
        }
        val session = java.lang.reflect.Proxy.newProxyInstance(
            javax.net.ssl.SSLSession::class.java.classLoader,
            arrayOf(javax.net.ssl.SSLSession::class.java)
        ) { _, method, _ ->
            if (method.name == "getPeerCertificates") arrayOf<java.security.cert.Certificate>(fakeCert) else null
        } as javax.net.ssl.SSLSession

        val encodedHash = SyncTls.certSha256Hex(fakeCert)
        val matchingVerifier = SyncTls.buildPinnedClient(encodedHash).hostnameVerifier
        assertTrue(matchingVerifier.verify("100.64.12.34", session))
        assertTrue(matchingVerifier.verify("192.168.50.99", session))
        assertFalse(matchingVerifier.verify("8.8.8.8", session))
        assertFalse(verifier.verify("100.64.12.34", session))
    }

    @Test fun roomMigrationSqlDefinesBooksTable() {
        val sql = MeridianMigrations.CREATE_BOOKS_SQL
        assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS books"))
        assertTrue(sql.contains("documentId TEXT NOT NULL PRIMARY KEY"))
        assertTrue(sql.contains("manifestSha256 TEXT NOT NULL"))
        assertTrue(sql.contains("syncState TEXT NOT NULL"))
    }
}
