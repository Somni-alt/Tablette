package fr.tablette.appels.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.linphone.core.TransportType

/** T0 (configuration effective) : partie testable sans Linphone ni appareil. */
class LinphoneHardeningTest {

    /** A config map holding exactly the required values ("section/key" -> value). */
    private fun compliantConfig(): MutableMap<String, String> =
        LinphoneHardening.requiredConfig
            .filterNot { it.absentAllowed }
            .associate { "${it.section}/${it.key}" to it.expected }
            .toMutableMap()

    private fun violations(config: Map<String, String>) =
        LinphoneHardening.findViolations { section, key -> config["$section/$key"] }

    private fun expected(section: String, key: String): ConfigRequirement? =
        LinphoneHardening.requiredConfig.firstOrNull { it.section == section && it.key == key }

    @Test
    fun requiredConfig_coversSecuritySection33() {
        val mandatory = listOf(
            Triple("sip", "media_encryption", "zrtp"),
            Triple("sip", "media_encryption_mandatory", "1"),
            Triple("sip", "auto_accept_refer", "0"),
            Triple("sip", "auto_answer_replacing_calls", "0"),
            Triple("sip", "incoming_calls_early_media", "0"),
            Triple("sip", "verify_server_certs", "1"),
            Triple("sip", "verify_server_cn", "1"),
            Triple("video", "automatically_accept", "0"),
            Triple("video", "automatically_initiate", "0"),
        )
        for ((section, key, value) in mandatory) {
            val req = expected(section, key)
            assertTrue("missing [$section] $key", req != null)
            assertEquals("[$section] $key", value, req!!.expected)
            assertTrue("[$section] $key must not be optional", !req.absentAllowed)
        }
    }

    @Test
    fun requiredConfig_autoAnswerMustBeAbsentOrZero() {
        val req = expected("app", "auto_answer")
        assertTrue(req != null)
        assertEquals("0", req!!.expected)
        assertTrue(req.absentAllowed)
    }

    @Test
    fun requiredConfig_noProvisioningUri() {
        val req = expected("misc", "config-uri")
        assertTrue(req != null)
        assertEquals("", req!!.expected)
        assertTrue(req.absentAllowed)
    }

    @Test
    fun compliantConfig_hasNoViolation() {
        assertEquals(emptyList<String>(), violations(compliantConfig()))
    }

    @Test
    fun autoAcceptRefer_enabled_isReported() {
        val config = compliantConfig().apply { put("sip/auto_accept_refer", "1") }
        val found = violations(config)
        assertEquals(1, found.size)
        assertTrue(found[0].contains("auto_accept_refer"))
    }

    @Test
    fun missingMandatoryKey_isReported() {
        val config = compliantConfig().apply { remove("sip/media_encryption_mandatory") }
        val found = violations(config)
        assertEquals(1, found.size)
        assertTrue(found[0].contains("media_encryption_mandatory"))
        assertTrue(found[0].contains("(absent)"))
    }

    @Test
    fun videoAutoAccept_isReported() {
        val config = compliantConfig().apply {
            put("video/automatically_accept", "1")
            put("video/automatically_initiate", "1")
        }
        assertEquals(2, violations(config).size)
    }

    @Test
    fun earlyMediaAndReplacingCalls_areReported() {
        val config = compliantConfig().apply {
            put("sip/incoming_calls_early_media", "1")
            put("sip/auto_answer_replacing_calls", "1")
        }
        assertEquals(2, violations(config).size)
    }

    @Test
    fun tlsVerificationOff_isReported() {
        val config = compliantConfig().apply {
            put("sip/verify_server_certs", "0")
            put("sip/verify_server_cn", "0")
        }
        assertEquals(2, violations(config).size)
    }

    @Test
    fun appAutoAnswer_absentOrZeroIsOk_oneIsViolation() {
        assertEquals(0, violations(compliantConfig()).size)
        assertEquals(0, violations(compliantConfig().apply { put("app/auto_answer", "0") }).size)
        val found = violations(compliantConfig().apply { put("app/auto_answer", "1") })
        assertEquals(1, found.size)
        assertTrue(found[0].contains("auto_answer"))
    }

    @Test
    fun provisioningUri_present_isViolation() {
        assertEquals(0, violations(compliantConfig().apply { put("misc/config-uri", "") }).size)
        val found = violations(compliantConfig().apply { put("misc/config-uri", "https://example.invalid/x.xml") })
        assertEquals(1, found.size)
        assertTrue(found[0].contains("config-uri"))
    }

    @Test
    fun comparison_ignoresCaseAndSpaces() {
        val config = compliantConfig().apply {
            put("sip/media_encryption", " ZRTP ")
            put("sip/verify_server_certs", "1 ")
        }
        assertEquals(emptyList<String>(), violations(config))
    }

    @Test
    fun wrongEncryption_isReported() {
        val config = compliantConfig().apply { put("sip/media_encryption", "srtp") }
        val found = violations(config)
        assertEquals(1, found.size)
        assertTrue(found[0].contains("media_encryption"))
    }

    @Test
    fun emptyConfig_reportsEveryMandatoryKey() {
        val mandatoryCount = LinphoneHardening.requiredConfig.count { !it.absentAllowed }
        assertEquals(mandatoryCount, violations(emptyMap()).size)
    }

    @Test
    fun transportConstants_matchLinphone() {
        assertEquals(-2, LinphoneHardening.TLS_PORT_DONTBIND)
        assertEquals(-1, LinphoneHardening.TLS_PORT_RANDOM)
    }

    // --- Ajouts du correctif (constats 7, 10, 11) ------------------------

    @Test
    fun incomingTimeoutStatus_mustBe480() {
        val req = expected("sip", "inc_timeout_status_code")
        assertTrue(req != null)
        assertEquals("480", req!!.expected)
        assertTrue(!req.absentAllowed)
        val found = violations(compliantConfig().apply { put("sip/inc_timeout_status_code", "486") })
        assertEquals(1, found.size)
        assertTrue(found[0].contains("inc_timeout_status_code"))
    }

    @Test
    fun incomingTimeout_isFarAboveTheAppRingTimer() {
        // Settings.ringTimeoutSeconds vaut 45 par defaut : le minuteur de Linphone ne doit jamais passer avant.
        assertTrue(LinphoneHardening.INC_TIMEOUT_SECONDS >= 300)
    }

    @Test
    fun audioFocusPause_mustBeOff() {
        val req = expected("audio", "android_pause_calls_when_audio_focus_lost")
        assertTrue(req != null)
        assertEquals("0", req!!.expected)
        assertEquals(1, violations(compliantConfig().apply { put("audio/android_pause_calls_when_audio_focus_lost", "1") }).size)
    }

    @Test
    fun userAgent_exactSuffixedOrWrong() {
        assertEquals("Tablette/1", LinphoneHardening.USER_AGENT)
        assertEquals(UserAgentStatus.EXACT, LinphoneHardening.userAgentStatus("Tablette/1"))
        assertEquals(UserAgentStatus.SUFFIXED, LinphoneHardening.userAgentStatus("Tablette/1 (belle-sip/5.5.45)"))
        assertEquals(UserAgentStatus.WRONG, LinphoneHardening.userAgentStatus("Tablette/10"))
        assertEquals(UserAgentStatus.WRONG, LinphoneHardening.userAgentStatus("LinphoneAndroid/5.5.45 (belle-sip/5.5.45)"))
        assertEquals(UserAgentStatus.WRONG, LinphoneHardening.userAgentStatus(""))
        assertEquals(UserAgentStatus.WRONG, LinphoneHardening.userAgentStatus(null))
    }

    private fun goodAccount() = AccountSnapshot(
        transport = TransportType.Tls,
        serverTransport = TransportType.Tls,
        publishEnabled = false,
        pushAllowed = false,
        remotePushAllowed = false,
        qualityReportingEnabled = false,
        hasMwiServer = false,
        hasVoicemail = false,
        hasLimeServer = false,
        hasConferenceFactory = false,
    )

    @Test
    fun account_compliant_hasNoViolation() {
        assertEquals(emptyList<String>(), LinphoneHardening.findAccountViolations(goodAccount()))
    }

    @Test
    fun account_eachDeviation_isReported() {
        val bad = listOf(
            goodAccount().copy(transport = TransportType.Udp),
            goodAccount().copy(transport = null),
            goodAccount().copy(serverTransport = TransportType.Tcp),
            goodAccount().copy(serverTransport = null),
            goodAccount().copy(publishEnabled = true),
            goodAccount().copy(pushAllowed = true),
            goodAccount().copy(remotePushAllowed = true),
            goodAccount().copy(qualityReportingEnabled = true),
            goodAccount().copy(hasMwiServer = true),
            goodAccount().copy(hasVoicemail = true),
            goodAccount().copy(hasLimeServer = true),
            goodAccount().copy(hasConferenceFactory = true),
        )
        for (a in bad) assertEquals("$a", 1, LinphoneHardening.findAccountViolations(a).size)
    }
}
