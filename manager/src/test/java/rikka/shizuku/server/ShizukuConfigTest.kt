package rikka.shizuku.server

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.protocol.Grant

class ShizukuConfigTest {
    private val signer = computeCertSha256("a".toByteArray())
    private val packages = listOf("org.example.app")

    private fun decisionOf(vararg fields: Pair<String, Any>): Decision =
        ShizukuConfig.PackageEntry.fromJson(JSONObject(mapOf("uid" to 10234, *fields))).decision

    @Test
    fun `every decision is read back from the file as it was`() {
        val decisions =
            listOf(
                Decision.Undecided,
                Decision.Denied,
                Decision.Allowed(null),
                Decision.Allowed(signer),
                Decision.Timed(signer, PersistedLease(5, 9, "boot")),
            )
        val config =
            ShizukuConfig(
                packages =
                    decisions.mapIndexed { at, decision ->
                        ShizukuConfig.PackageEntry(10_000 + at, packages, decision, otherFlags = 8)
                    },
                accessPaused = true,
                servedUserKinds = listOf("main"),
            )
        assertEquals(config, ShizukuConfig.fromJson(config.toJson().toString()))
    }

    @Test
    fun `the official server reads the flags and packages where it wrote them`() {
        val json = ShizukuConfig.PackageEntry(10234, packages, Decision.Allowed(signer)).toJson()
        assertEquals(10234, json.getInt("uid"))
        assertEquals(2, json.getInt("flags"))
        assertEquals("org.example.app", json.getJSONArray("packages").getString(0))
    }

    @Test
    fun `a grant whose signer is damaged is none, unlike one saved without`() {
        assertEquals(Decision.Allowed(null), decisionOf("flags" to 2))
        assertEquals(Decision.Undecided, decisionOf("flags" to 2, "signer_sha256" to "not a signer"))
        assertEquals(Decision.Undecided, decisionOf("flags" to 2, "signer_sha256" to ""))
    }

    @Test
    fun `a change of the permission replaces the decision and keeps the rest`() {
        val lease = Decision.Timed(signer, PersistedLease(5, 9, "boot"))
        val entry = ShizukuConfig.PackageEntry(10234, packages, lease, otherFlags = 8)

        assertEquals(entry.copy(decision = Decision.Denied), entry.changed(packages, 6, 4, null))
        assertEquals(entry.copy(decision = Decision.Allowed(signer)), entry.changed(packages, 6, 2, signer))
        assertEquals("a grant to nobody known", entry, entry.changed(packages, 6, 2, null))
        assertEquals("other flags only", entry.copy(otherFlags = 0), entry.changed(packages, 8, 0, null))
        assertEquals(packages + "b", entry.changed(listOf("b"), 8, 8, null).packages)
    }

    @Test
    fun `only what was allowed without an end is allowed for good`() {
        fun grantOf(decision: Decision) = ShizukuConfig.PackageEntry(10234, packages, decision).grantForGood
        assertEquals(Grant.Allowed, grantOf(Decision.Allowed(signer)))
        assertEquals(Grant.Denied, grantOf(Decision.Denied))
        assertEquals(null, grantOf(Decision.Undecided))
        assertEquals(null, grantOf(Decision.Timed(signer, PersistedLease(5, 9, "boot"))))
    }

    @Test
    fun `a start takes over Android's grant only where nothing else was decided`() {
        val other = computeCertSha256("b".toByteArray())
        val lease = Decision.Timed(signer, PersistedLease(5, 9, "boot"))

        assertEquals(Decision.Allowed(signer), adoptedDecision(Decision.Undecided, signer))
        assertEquals("the official server's", Decision.Allowed(signer), adoptedDecision(Decision.Allowed(null), signer))
        assertEquals("a user's no", null, adoptedDecision(Decision.Denied, signer))
        assertEquals("a grant for a time", null, adoptedDecision(lease, signer))
        assertEquals(
            "the signer it was given to",
            Decision.Allowed(signer),
            adoptedDecision(Decision.Allowed(signer), other),
        )
    }

    @Test
    fun `a grant that ended is not read as one again when Android kept the permission`() {
        assertEquals(Decision.Undecided, decisionAfterGrant(platformGranted = false))
        assertEquals("not known", Decision.Undecided, decisionAfterGrant(platformGranted = null))
        assertEquals(null, adoptedDecision(decisionAfterGrant(platformGranted = true), signer))
    }

    @Test
    fun `a grant for a time that is not whole does not become one for good`() {
        val signed = arrayOf<Pair<String, Any>>("flags" to 2, "signer_sha256" to signer.hex)
        assertEquals(Decision.Allowed(signer), decisionOf(*signed))
        assertEquals(Decision.Undecided, decisionOf(*signed, "timed_boot_id" to "boot"))
        assertEquals(
            Decision.Undecided,
            decisionOf(
                "flags" to 2,
                "timed_boot_id" to "boot",
                "timed_deadline_elapsed_ms" to 5,
                "timed_expires_at_wall_ms" to 9,
            ),
        )
    }
}
