package fr.tablette.appels.call

import org.linphone.core.Core
import org.linphone.core.Factory
import org.linphone.core.MediaEncryption
import org.linphone.core.Reason

/*
 * Reglages Linphone imposes (docs/securite.md 3.3), ecrits en dur et verifies a chaque demarrage.
 * Si verify() renvoie une liste non vide, LinphoneEngine refuse de s'enregistrer.
 *
 * Ce fichier ne doit JAMAIS reprendre de code ni de fichier de configuration de
 * l'application officielle linphone-android.
 */

/**
 * One required entry of the linphonerc file.
 * [absentAllowed] = the key may also be missing (apply() then removes it instead of writing it).
 */
data class ConfigRequirement(
    val section: String,
    val key: String,
    val expected: String,
    val absentAllowed: Boolean = false,
)

object LinphoneHardening {

    /** LC_SIP_TRANSPORT_DONTBIND : outgoing connections only, no listening socket. */
    const val TLS_PORT_DONTBIND = -2

    /** LC_SIP_TRANSPORT_RANDOM : listens on a random port. Refused unless ALLOW_RANDOM_TLS_PORT. */
    const val TLS_PORT_RANDOM = -1

    /**
     * false (default, docs/securite.md 3.3 and CLAUDE.md): no listening port at all. If the SDK
     * refuses DONTBIND, verify() reports a violation and the engine stays offline (safe failure).
     * true: local debugging only, if DONTBIND turns out to be refused on the device. Never commit.
     */
    const val ALLOW_RANDOM_TLS_PORT = false

    const val STUN_SERVER = "stun.linphone.org"

    /** Pure description of the mandatory linphonerc values (unit tested). */
    val requiredConfig: List<ConfigRequirement> = listOf(
        // Chiffrement ZRTP obligatoire.
        ConfigRequirement("sip", "media_encryption", "zrtp"),
        ConfigRequirement("sip", "media_encryption_mandatory", "1"),
        // Jamais de suivi automatique d'un transfert (REFER).
        ConfigRequirement("sip", "auto_accept_refer", "0"),
        // Jamais de decroche automatique d'un appel "de remplacement" (Replaces).
        ConfigRequirement("sip", "auto_answer_replacing_calls", "0"),
        // Pas de media avant le decroche.
        ConfigRequirement("sip", "incoming_calls_early_media", "0"),
        // TLS avec verification du certificat et du nom du serveur.
        ConfigRequirement("sip", "verify_server_certs", "1"),
        ConfigRequirement("sip", "verify_server_cn", "1"),
        // Video jamais acceptee ni proposee automatiquement en cours d'appel.
        ConfigRequirement("video", "automatically_accept", "0"),
        ConfigRequirement("video", "automatically_initiate", "0"),
        // Cle de decroche automatique : absente (ou 0).
        ConfigRequirement("app", "auto_answer", "0", absentAllowed = true),
        // Aucune URI de provisionnement (reconfiguration a distance).
        ConfigRequirement("misc", "config-uri", "", absentAllowed = true),
    )

    /**
     * Pure check of [requiredConfig] against a config reader.
     * [read] returns the raw value, or null when the key is absent.
     * Comparison ignores case and surrounding spaces ("ZRTP" == "zrtp").
     */
    fun findViolations(read: (section: String, key: String) -> String?): List<String> =
        requiredConfig.mapNotNull { req ->
            val value = read(req.section, req.key)?.trim()
            val ok = if (value == null) req.absentAllowed else value.equals(req.expected, ignoreCase = true)
            if (ok) {
                null
            } else {
                val shown = value ?: "(absent)"
                val wanted = if (req.absentAllowed) "absent or '${req.expected}'" else "'${req.expected}'"
                "[${req.section}] ${req.key} = '$shown', expected $wanted"
            }
        }

    /**
     * Writes every mandatory setting. Must be called before core.start().
     * Returns non-fatal notes (for example the TLS DONTBIND fallback) to show in the admin screen.
     */
    fun apply(core: Core, factory: Factory): List<String> {
        val notes = mutableListOf<String>()
        val config = core.getConfig()

        for (req in requiredConfig) {
            if (req.absentAllowed) config.cleanEntry(req.section, req.key)
            else config.setString(req.section, req.key, req.expected)
        }

        // Chiffrement : ZRTP obligatoire, jamais de retour en clair (GoClear).
        if (core.setMediaEncryption(MediaEncryption.ZRTP) != 0) notes += "setMediaEncryption(ZRTP) returned an error"
        core.setMediaEncryptionMandatory(true)
        core.setZrtpGoClearEnabled(false)

        // Un seul appel a la fois.
        core.setMaxCalls(1)

        // Fonctions inutiles coupees : messagerie, LIME, conference, presence, push.
        core.disableChat(Reason.Forbidden)
        core.setLimeX3DhEnabled(false)
        core.setConferenceServerEnabled(false)
        core.setFriendListSubscriptionEnabled(false)
        core.setPushNotificationEnabled(false)
        core.setProvisioningUri(null)

        // Pas de 180 Ringing automatique : l'appelant inconnu ne doit pas savoir que la tablette
        // est en ligne. LinphoneEngine envoie notifyRinging() seulement pour un appel autorise.
        core.setAutoSendRingingEnabled(false)
        // La sonnerie est jouee par Ringer, pas par Linphone.
        core.setNativeRingingEnabled(false)
        core.setRing(null)
        core.setVibrationOnIncomingCallEnabled(false)

        // Camera : jamais d'apercu hors appel. Micro : capture vraiment arretee quand il est coupe.
        core.setVideoPreviewEnabled(false)
        core.setDisableRecordOnMute(true)

        // Video : jamais acceptee ni proposee automatiquement.
        val policy = factory.createVideoActivationPolicy()
        policy.setAutomaticallyAccept(false)
        policy.setAutomaticallyInitiate(false)
        core.setVideoActivationPolicy(policy)

        // Transports : TLS sortant seulement, aucun port d'ecoute.
        notes += applyTransports(core, factory)

        // TLS : verification du certificat et du nom du serveur.
        core.verifyServerCertificates(true)
        core.verifyServerCn(true)

        // User-Agent generique (ne revele pas la version du SDK).
        core.setUserAgent("Tablette", "1")

        // Qualite audio/video. La capture et l'affichage video sont permis au niveau du core,
        // mais chaque appel reste ferme tant que la porte ZRTP n'est pas ouverte.
        core.setEchoCancellationEnabled(true)
        core.setAdaptiveRateControlEnabled(true)
        core.setVideoCaptureEnabled(true)
        core.setVideoDisplayEnabled(true)
        core.setPreferredVideoDefinitionByName("vga")
        core.setKeepAliveEnabled(true)

        // NAT : STUN + ICE (pas de TURN pour l'instant, voir architecture 4.3).
        val nat = core.createNatPolicy()
        nat.setStunServer(STUN_SERVER)
        nat.setStunEnabled(true)
        nat.setIceEnabled(true)
        nat.setTurnEnabled(false)
        nat.setUpnpEnabled(false)
        core.setNatPolicy(nat)

        config.sync()
        return notes
    }

    private fun applyTransports(core: Core, factory: Factory): List<String> {
        val transports = factory.createTransports()
        transports.setUdpPort(0)
        transports.setTcpPort(0)
        transports.setDtlsPort(0)
        transports.setTlsPort(TLS_PORT_DONTBIND)
        val rc = core.setTransports(transports)
        if (rc == 0 && core.getTransports().getTlsPort() == TLS_PORT_DONTBIND) return emptyList()
        if (!ALLOW_RANDOM_TLS_PORT) {
            // Pas de repli : verify() signalera la violation et le moteur restera hors ligne.
            return listOf("TLS DONTBIND (-2) refused (rc=$rc): registration blocked")
        }

        // Repli de debogage seulement : la tablette ecoute alors sur un port aleatoire.
        transports.setTlsPort(TLS_PORT_RANDOM)
        core.setTransports(transports)
        return listOf("TLS DONTBIND (-2) refused (rc=$rc), fell back to a random TLS port (-1)")
    }

    /**
     * Checks the effective configuration (linphonerc + API getters).
     * Empty list = OK. Anything else = the engine must not register.
     */
    fun verify(core: Core): List<String> {
        val config = core.getConfig()
        val violations = findViolations { section, key -> config.getString(section, key, null) }.toMutableList()

        if (core.getMediaEncryption() != MediaEncryption.ZRTP) violations += "media encryption is not ZRTP"
        if (!core.isMediaEncryptionMandatory()) violations += "media encryption is not mandatory"
        if (core.isZrtpGoClearEnabled()) violations += "ZRTP GoClear is enabled"
        if (core.getMaxCalls() != 1) violations += "max_calls is ${core.getMaxCalls()}, expected 1"
        if (core.isChatEnabled()) violations += "chat is enabled"
        if (core.isLimeX3DhEnabled()) violations += "LIME is enabled"
        if (core.isPushNotificationEnabled()) violations += "push notifications are enabled"
        if (!core.getProvisioningUri().isNullOrEmpty()) violations += "a provisioning URI is set"
        if (core.isAutoSendRingingEnabled()) violations += "automatic 180 Ringing is enabled"
        if (core.isVideoPreviewEnabled()) violations += "video preview is enabled outside calls"
        if (!core.getDisableRecordOnMute()) violations += "microphone capture keeps running when muted"
        if (!core.isVerifyServerCertificates()) violations += "TLS certificate verification is off"
        if (!core.isVerifyServerCn()) violations += "TLS server name verification is off"

        val policy = core.getVideoActivationPolicy()
        if (policy.getAutomaticallyAccept()) violations += "video is accepted automatically"
        if (policy.getAutomaticallyInitiate()) violations += "video is initiated automatically"

        val transports = core.getTransports()
        if (transports.getUdpPort() != 0) violations += "UDP transport is enabled"
        if (transports.getTcpPort() != 0) violations += "TCP transport is enabled"
        val tls = transports.getTlsPort()
        val tlsOk = tls == TLS_PORT_DONTBIND || (ALLOW_RANDOM_TLS_PORT && tls == TLS_PORT_RANDOM)
        if (!tlsOk) violations += "TLS transport listens on a port ($tls), expected DONTBIND (-2)"
        return violations
    }
}
