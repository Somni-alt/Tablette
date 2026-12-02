package fr.tablette.appels.call

import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalUpdaterTest {

    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // SHA-256 de "abc"

    private val validJson = """
        {
          "url": "https://updates.signal.org/android/Signal-Android-website-prod-universal-release-7.70.2.apk",
          "versionCode": 160100,
          "versionName": "7.70.2",
          "sha256sum": "$sha"
        }
    """.trimIndent()

    private fun release(code: Long) = SignalRelease("https://updates.signal.org/a.apk", code, "x", sha)

    // --- latest.json ---------------------------------------------------------

    @Test
    fun parsesLatestJson() {
        val r = SignalUpdater.parseLatestJson(validJson)
        assertNotNull(r)
        assertEquals(160100L, r!!.versionCode)
        assertEquals("7.70.2", r.versionName)
        assertEquals(sha, r.sha256)
        assertTrue(r.url.startsWith("https://updates.signal.org/"))
    }

    @Test
    fun unknownFieldsAndQuotedNumbersAreAccepted() {
        val json = """{"url":"https://updates.signal.org/a.apk","versionCode":"42","versionName":"1.0",
            |"sha256sum":"${sha.uppercase()}","extra":{"a":1}}""".trimMargin()
        val r = SignalUpdater.parseLatestJson(json)
        assertEquals(42L, r?.versionCode)
        assertEquals(sha, r?.sha256)
    }

    @Test
    fun suspiciousLatestJsonIsRefused() {
        assertNull(SignalUpdater.parseLatestJson("not json"))
        assertNull(SignalUpdater.parseLatestJson("[]"))
        assertNull(SignalUpdater.parseLatestJson(validJson.replace("https://", "http://")))
        assertNull(SignalUpdater.parseLatestJson(validJson.replace(sha, "1234")))
        assertNull(SignalUpdater.parseLatestJson(validJson.replace("160100", "0")))
        assertNull(SignalUpdater.parseLatestJson(validJson.replace("160100", "-5")))
        assertNull(SignalUpdater.parseLatestJson("""{"versionCode":1,"sha256sum":"$sha"}"""))
        assertNull(SignalUpdater.parseLatestJson("""{"url":null,"versionCode":1,"sha256sum":"$sha"}"""))
        assertNull(SignalUpdater.parseLatestJson("""{"url":"https://a b","versionCode":1,"sha256sum":"$sha"}"""))
    }

    // --- Version ---------------------------------------------------------------

    @Test
    fun onlyAStrictlyNewerVersionIsInstalled() {
        assertTrue(SignalUpdater.shouldInstall(160000, release(160100)))
        assertFalse(SignalUpdater.shouldInstall(160100, release(160100)))
    }

    @Test
    fun downgradeIsRefused() {
        assertFalse(SignalUpdater.shouldInstall(160200, release(160100)))
    }

    @Test
    fun neverAFirstInstallFromTheNetwork() {
        assertFalse(SignalUpdater.shouldInstall(null, release(160100)))
    }

    // --- Empreintes ------------------------------------------------------------

    @Test
    fun sha256OfKnownVector() {
        assertEquals(sha, SignalUpdater.sha256Hex("abc".toByteArray()))
    }

    @Test
    fun shaMismatchIsDetected() {
        assertTrue(SignalUpdater.sha256Matches(sha, sha))
        assertTrue(SignalUpdater.sha256Matches(sha.uppercase(), sha))
        assertFalse(SignalUpdater.sha256Matches(sha, SignalUpdater.sha256Hex("abd".toByteArray())))
        assertFalse(SignalUpdater.sha256Matches("", ""))
        assertFalse(SignalUpdater.sha256Matches("12", "12"))
    }

    @Test
    fun signingCertificatesMustBeIdentical() {
        val published = SignalUpdater.PUBLISHED_SIGNAL_CERT_SHA256
        assertEquals(64, SignalUpdater.normalizeHex(published).length)
        assertTrue(SignalUpdater.sameSigners(setOf(published), setOf(SignalUpdater.normalizeHex(published))))
        assertFalse(SignalUpdater.sameSigners(setOf(published), setOf(sha)))
        assertFalse(SignalUpdater.sameSigners(setOf(published), setOf(published, sha)))
        // Aucun certificat installe connu : jamais de confiance prise sur le reseau.
        assertFalse(SignalUpdater.sameSigners(emptySet(), emptySet()))
        assertFalse(SignalUpdater.sameSigners(emptySet(), setOf(sha)))
    }

    // --- Quand et alertes ------------------------------------------------------

    @Test
    fun waitsForChargingAndUnmeteredUnlessTheBuildIsOld() {
        assertTrue(SignalUpdater.shouldRunNow(charging = true, unmetered = true, buildAgeDays = 3))
        assertFalse(SignalUpdater.shouldRunNow(charging = true, unmetered = false, buildAgeDays = 3))
        assertFalse(SignalUpdater.shouldRunNow(charging = false, unmetered = true, buildAgeDays = null))
        assertTrue(SignalUpdater.shouldRunNow(charging = false, unmetered = false, buildAgeDays = SignalUpdater.FORCE_AGE_DAYS))
    }

    @Test
    fun buildAge() {
        val day = 24 * 60 * 60_000L
        assertEquals(10, SignalUpdater.buildAgeDays(100 * day, 90 * day, 1 * day))
        assertEquals(99, SignalUpdater.buildAgeDays(100 * day, 0, 1 * day))
        assertNull(SignalUpdater.buildAgeDays(100 * day, 0, 0))
        assertEquals(0, SignalUpdater.buildAgeDays(1 * day, 2 * day, 0))
    }

    @Test
    fun statusAlerts() {
        assertNull(SignalUpdater.statusAlertText(10, null))
        assertNull(SignalUpdater.statusAlertText(null, null))
        assertTrue(SignalUpdater.statusAlertText(SignalUpdater.ALERT_AGE_DAYS, null)!!.contains("60 jours"))
        assertTrue(SignalUpdater.statusAlertText(5, "téléchargement impossible")!!.contains("échoué"))
    }

    @Test
    fun installIsPostponedDuringACallOrTheSignalSetup() {
        val papa = Contact(id = "p", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678")
        assertFalse(SignalUpdater.mustPostpone(CallUiState.Idle, signalSetupOpen = false))
        assertFalse(SignalUpdater.mustPostpone(null, signalSetupOpen = false)) // moteur pas encore assemble
        assertTrue(SignalUpdater.mustPostpone(CallUiState.Idle, signalSetupOpen = true))
        for (busy in listOf(
            CallUiState.Outgoing(papa),
            CallUiState.Incoming(papa),
            CallUiState.InCall(papa, 0L),
            CallUiState.Ended(papa, CallOutcome.COMPLETED),
        )) {
            assertTrue("$busy", SignalUpdater.mustPostpone(busy, signalSetupOpen = false))
        }
    }
}
