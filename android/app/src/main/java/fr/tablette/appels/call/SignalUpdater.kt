package fr.tablette.appels.call

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.util.Log
import fr.tablette.appels.admin.SignalSetupWindow
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.SIGNAL_PACKAGE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** A Signal release as published in https://updates.signal.org/android/latest.json. */
data class SignalRelease(val url: String, val versionCode: Long, val versionName: String, val sha256: String)

/**
 * Keeps the official Signal app up to date (a Signal build stops working after 90 days at most).
 *
 * Daily, inexact alarm (no WorkManager). Each run:
 * 1. Signal must already be installed: nothing is ever installed for the first time from the network.
 * 2. Waits for charging + unmetered network, unless the installed build is [FORCE_AGE_DAYS] old.
 * 3. Reads latest.json over HTTPS, refuses anything not newer than the installed version.
 * 4. Downloads the APK over HTTPS (at most [MAX_APK_BYTES]) to cacheDir, checks its SHA-256 against
 *    latest.json, its package name and version, and that its signing certificates equal those of the
 *    installed Signal. The file is deleted at the end, whatever happens.
 * 5. Installs it silently with a PackageInstaller session (works because we are Device Owner).
 *    Replacing Signal kills its process: never during a call or the Signal setup mode. The check
 *    is then postponed by [RETRY_DELAY_MS] (checked before the download and again before install).
 *
 * Results go to the admin log (no secret, no number) and to SignalStatus.lastError.
 */
object SignalUpdater {

    const val LATEST_JSON_URL = "https://updates.signal.org/android/latest.json"
    const val MAX_APK_BYTES = 250L * 1024 * 1024
    const val ALERT_AGE_DAYS = 60
    const val FORCE_AGE_DAYS = 45

    /**
     * Signing certificate SHA-256 published on signal.org/android/apk. Only a cross-check (admin log
     * warning): VERIFY it on that page before turning it into a hard requirement.
     */
    const val PUBLISHED_SIGNAL_CERT_SHA256 =
        "29:F3:4E:5F:27:F2:11:B4:24:BC:5B:F9:D6:71:62:C0:EA:FB:A2:DA:35:AF:35:C1:64:16:FC:44:62:76:BA:26"

    const val ACTION_ALARM = "fr.tablette.appels.action.SIGNAL_UPDATE_CHECK"
    const val ACTION_INSTALL_RESULT = "fr.tablette.appels.action.SIGNAL_INSTALL_RESULT"

    private const val TAG = "Tablette/SignalUpdate"
    private const val ACTOR = "système"
    private const val LOG_ACTION = "mise à jour de Signal"
    private const val MAX_JSON_BYTES = 64 * 1024
    private const val DAY_MS = 24 * 60 * 60_000L
    private const val FIRST_CHECK_DELAY_MS = 30 * 60_000L
    private const val APK_FILE = "signal-update.apk"
    private const val REQUEST_ALARM = 41
    private const val REQUEST_INSTALL = 42
    private const val REQUEST_RETRY = 43
    private const val RETRY_DELAY_MS = 60 * 60_000L
    private const val PREFS = "signal_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_LAST_FAILURE = "last_failure"
    private const val KEY_CERT_WARNED = "cert_warned"

    private val SHA256_HEX = Regex("^[0-9a-f]{64}$")
    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // -----------------------------------------------------------------------
    // Pure functions (unit-tested)
    // -----------------------------------------------------------------------

    /** Parses latest.json. Null if anything is missing or suspicious (not HTTPS, bad hash...). */
    fun parseLatestJson(json: String): SignalRelease? {
        val obj = try {
            Json.parseToJsonElement(json) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return null
        fun field(name: String): String? =
            (obj[name] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.trim()
        val url = field("url") ?: return null
        val versionCode = field("versionCode")?.toLongOrNull() ?: return null
        val versionName = field("versionName").orEmpty()
        val sha = normalizeHex(field("sha256sum") ?: return null)
        if (!url.startsWith("https://", ignoreCase = true) || url.any { it.isWhitespace() }) return null
        if (versionCode <= 0 || !SHA256_HEX.matches(sha)) return null
        return SignalRelease(url, versionCode, versionName, sha)
    }

    /** Only a strictly newer version of an ALREADY installed Signal. No downgrade, no first install. */
    fun shouldInstall(installedVersionCode: Long?, offered: SignalRelease): Boolean =
        installedVersionCode != null && offered.versionCode > installedVersionCode

    /** "29:F3:4E ..." -> "29f34e...". */
    fun normalizeHex(s: String): String = s.filterNot { it == ':' || it.isWhitespace() }.lowercase(Locale.ROOT)

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun sha256Hex(bytes: ByteArray): String = toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256Matches(expected: String, actual: String): Boolean {
        val e = normalizeHex(expected)
        val a = normalizeHex(actual)
        return SHA256_HEX.matches(e) && MessageDigest.isEqual(e.toByteArray(), a.toByteArray())
    }

    /** Same non-empty set of signing certificate digests (no trust taken from the network). */
    fun sameSigners(installedDigests: Set<String>, apkDigests: Set<String>): Boolean {
        val installed = installedDigests.map(::normalizeHex).toSet()
        val apk = apkDigests.map(::normalizeHex).toSet()
        return installed.isNotEmpty() && installed == apk
    }

    /** Replacing Signal now would cut a call or a Signal registration: postpone. */
    fun mustPostpone(callState: CallUiState?, signalSetupOpen: Boolean): Boolean =
        signalSetupOpen || (callState != null && callState !is CallUiState.Idle)

    /** Charging on an unmetered network, or the build is getting old: then download anyway. */
    fun shouldRunNow(charging: Boolean, unmetered: Boolean, buildAgeDays: Int?): Boolean =
        (charging && unmetered) || (buildAgeDays ?: 0) >= FORCE_AGE_DAYS

    /**
     * Age of the installed Signal in days, from the time this version was installed (the real build
     * date is not readable; it is a few days older), or the first install time.
     */
    fun buildAgeDays(nowMs: Long, lastUpdateTimeMs: Long, firstInstallTimeMs: Long): Int? {
        val reference = if (lastUpdateTimeMs > 0) lastUpdateTimeMs else firstInstallTimeMs
        if (reference <= 0) return null
        return ((nowMs - reference).coerceAtLeast(0L) / DAY_MS).toInt()
    }

    /** Alert for the admin status screen, or null. */
    fun statusAlertText(buildAgeDays: Int?, lastFailure: String?): String? = when {
        lastFailure != null -> "La dernière mise à jour de Signal a échoué : $lastFailure"
        buildAgeDays != null && buildAgeDays >= ALERT_AGE_DAYS ->
            "Signal n'a pas été mis à jour depuis $buildAgeDays jours (il cesse de marcher après 90 jours)"
        else -> null
    }

    // -----------------------------------------------------------------------
    // Android part
    // -----------------------------------------------------------------------

    /** Daily inexact alarm. Idempotent: an alarm already set is kept (its time is not pushed back). */
    fun schedule(context: Context) {
        val app = context.applicationContext
        if (alarmIntent(app, PendingIntent.FLAG_NO_CREATE) != null) return
        val pi = alarmIntent(app, 0) ?: return
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        am.setInexactRepeating(
            AlarmManager.RTC_WAKEUP,
            System.currentTimeMillis() + FIRST_CHECK_DELAY_MS,
            AlarmManager.INTERVAL_DAY,
            pi,
        )
        Log.i(TAG, "Daily Signal update check scheduled")
    }

    /** Runs a check in the background ([manual] = from the admin screen: no charging/network wait). */
    fun checkNow(context: Context, manual: Boolean = true) {
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                runCheck(app, manual)
            } catch (e: Exception) {
                Log.e(TAG, "Signal update check crashed", e)
                recordFailure(app, "erreur inattendue")
            } finally {
                running.set(false)
            }
        }
    }

    /** Alert to show in SignalStatus.lastError, or null. */
    fun statusAlert(context: Context, buildAgeDays: Int?): String? =
        statusAlertText(buildAgeDays, prefs(context).getString(KEY_LAST_FAILURE, null))

    fun lastCheckMs(context: Context): Long = prefs(context).getLong(KEY_LAST_CHECK, 0L)

    /** Called by SignalInstallResultReceiver. */
    fun onInstallResult(context: Context, status: Int, sessionId: Int, message: String?) {
        val app = context.applicationContext
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                prefs(app).edit().remove(KEY_LAST_FAILURE).apply()
                Log.i(TAG, "Signal updated")
                adminLog(LOG_ACTION, "installée")
                refreshEngineStatus()
            }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Jamais d'ecran de confirmation dans le kiosque : la session est abandonnee.
                if (sessionId > 0) {
                    try {
                        app.packageManager.packageInstaller.abandonSession(sessionId)
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot abandon the install session", e)
                    }
                }
                recordFailure(app, "confirmation manuelle demandée (la tablette n'est pas gestionnaire de l'appareil ?)")
            }
            else -> {
                Log.w(TAG, "Signal install failed: status $status, ${message.orEmpty()}")
                recordFailure(app, "installation refusée par Android (code $status)")
            }
        }
    }

    private fun runCheck(app: Context, manual: Boolean) {
        val pm = app.packageManager
        val installed = installedSignal(pm)
        if (installed == null) {
            // Jamais de premiere installation depuis le reseau : Signal s'installe a la main.
            Log.i(TAG, "Signal is not installed: nothing to update")
            return
        }
        crossCheckPublishedCertificate(app, installed)
        val age = buildAgeDays(System.currentTimeMillis(), installed.lastUpdateTime, installed.firstInstallTime)
        if (!manual && !shouldRunNow(isCharging(app), isUnmetered(app), age)) {
            Log.i(TAG, "Update check postponed: not charging or metered network")
            return
        }
        if (postponeIfBusy(app)) return
        prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()

        val file = File(app.cacheDir, APK_FILE)
        try {
            val release = parseLatestJson(fetchText(LATEST_JSON_URL))
                ?: return recordFailure(app, "réponse de signal.org illisible")
            val installedCode = installed.longVersionCode
            if (!shouldInstall(installedCode, release)) {
                prefs(app).edit().remove(KEY_LAST_FAILURE).apply()
                Log.i(TAG, "Signal is up to date")
                if (manual) adminLog(LOG_ACTION, "Signal ${installed.versionName.orEmpty()} est à jour")
                refreshEngineStatus()
                return
            }

            val actualSha = download(release.url, file)
            if (!sha256Matches(release.sha256, actualSha)) {
                return recordFailure(app, "empreinte SHA-256 différente de celle publiée")
            }
            val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            val archive = pm.getPackageArchiveInfo(file.path, flags)
                ?: return recordFailure(app, "fichier téléchargé illisible")
            if (archive.packageName != SIGNAL_PACKAGE) return recordFailure(app, "le fichier téléchargé n'est pas Signal")
            if (archive.longVersionCode != release.versionCode || archive.longVersionCode <= installedCode) {
                return recordFailure(app, "version inattendue (retour en arrière refusé)")
            }
            if (!sameSigners(signerDigests(installed), signerDigests(archive))) {
                return recordFailure(app, "certificat de signature différent de celui de Signal installé")
            }
            // Un appel a pu commencer pendant le telechargement.
            if (postponeIfBusy(app)) return
            install(app, file)
            adminLog(LOG_ACTION, "version ${release.versionName} vérifiée, installation lancée")
        } catch (e: UpdateFailure) {
            recordFailure(app, e.reason)
        } catch (e: IOException) {
            Log.w(TAG, "Signal update download failed", e)
            recordFailure(app, "téléchargement impossible")
        } finally {
            if (file.exists() && !file.delete()) Log.w(TAG, "Cannot delete the downloaded APK")
        }
    }

    private class UpdateFailure(val reason: String) : Exception(reason)

    /** Call in progress or Signal setup open: one-shot retry later, no failure recorded. */
    private fun postponeIfBusy(app: Context): Boolean {
        val callState = try {
            if (AppGraph.isInitialized) AppGraph.callEngine.state.value else null
        } catch (e: Exception) {
            null
        }
        if (!mustPostpone(callState, SignalSetupWindow.isOpen(app))) return false
        Log.i(TAG, "Update postponed: call or Signal setup in progress")
        scheduleRetry(app)
        return true
    }

    private fun scheduleRetry(app: Context) {
        try {
            val pi = PendingIntent.getBroadcast(
                app,
                REQUEST_RETRY,
                Intent(app, SignalUpdateAlarmReceiver::class.java).setAction(ACTION_ALARM),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            app.getSystemService(AlarmManager::class.java)
                ?.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + RETRY_DELAY_MS, pi)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot schedule the update retry", e)
        }
    }

    private fun installedSignal(pm: PackageManager): PackageInfo? = try {
        pm.getPackageInfo(
            SIGNAL_PACKAGE,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
        )
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun signerDigests(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners?.map { sha256Hex(it.toByteArray()) }?.toSet().orEmpty()

    /** Warns once in the admin log if the installed Signal is not signed with the published certificate. */
    private fun crossCheckPublishedCertificate(app: Context, installed: PackageInfo) {
        val matches = normalizeHex(PUBLISHED_SIGNAL_CERT_SHA256) in signerDigests(installed)
        val prefs = prefs(app)
        if (matches) {
            if (prefs.getBoolean(KEY_CERT_WARNED, false)) prefs.edit().putBoolean(KEY_CERT_WARNED, false).apply()
            return
        }
        Log.w(TAG, "Installed Signal certificate differs from the published fingerprint")
        if (!prefs.getBoolean(KEY_CERT_WARNED, false)) {
            prefs.edit().putBoolean(KEY_CERT_WARNED, true).apply()
            adminLog("certificat de Signal", "différent de l'empreinte publiée sur signal.org : à vérifier")
        }
    }

    private fun openHttps(url: String): HttpsURLConnection {
        val u = URL(url)
        if (!u.protocol.equals("https", ignoreCase = true)) throw UpdateFailure("adresse non sécurisée refusée")
        val conn = u.openConnection() as? HttpsURLConnection ?: throw UpdateFailure("adresse non sécurisée refusée")
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        // Redirections suivies seulement en HTTPS (HttpURLConnection ne change jamais de protocole).
        conn.instanceFollowRedirects = true
        conn.useCaches = false
        return conn
    }

    private fun fetchText(url: String): String {
        val conn = openHttps(url)
        try {
            if (conn.responseCode != 200) throw UpdateFailure("signal.org a répondu ${conn.responseCode}")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    total += n
                    if (total > MAX_JSON_BYTES) throw UpdateFailure("réponse de signal.org trop grande")
                    out.write(chunk, 0, n)
                }
                return out.toString(Charsets.UTF_8.name())
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Downloads [url] into [file]; returns the SHA-256 (hex) of what was written. */
    private fun download(url: String, file: File): String {
        val conn = openHttps(url)
        try {
            if (conn.responseCode != 200) throw UpdateFailure("téléchargement refusé (code ${conn.responseCode})")
            val declared = conn.contentLengthLong
            if (declared > MAX_APK_BYTES) throw UpdateFailure("fichier trop gros")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            conn.inputStream.use { input ->
                FileOutputStream(file).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_APK_BYTES) throw UpdateFailure("fichier trop gros")
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                    out.fd.sync()
                }
            }
            if (declared >= 0 && total != declared) throw UpdateFailure("téléchargement incomplet")
            return toHex(digest.digest())
        } finally {
            conn.disconnect()
        }
    }

    private fun install(app: Context, file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(SIGNAL_PACKAGE)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_POLICY)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                FileInputStream(file).use { input ->
                    session.openWrite("signal.apk", 0, file.length()).use { out ->
                        input.copyTo(out, 64 * 1024)
                        session.fsync(out)
                    }
                }
                session.commit(installResultIntent(app).intentSender)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Install session failed", e)
            try {
                installer.abandonSession(sessionId)
            } catch (ignored: Exception) {
                // Session deja fermee.
            }
            throw UpdateFailure("session d'installation impossible")
        }
    }

    private fun installResultIntent(app: Context): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            REQUEST_INSTALL,
            Intent(app, SignalInstallResultReceiver::class.java).setAction(ACTION_INSTALL_RESULT),
            // Mutable : l'installateur ajoute EXTRA_STATUS. Intent explicite (notre recepteur).
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun alarmIntent(app: Context, extraFlags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            app,
            REQUEST_ALARM,
            Intent(app, SignalUpdateAlarmReceiver::class.java).setAction(ACTION_ALARM),
            PendingIntent.FLAG_IMMUTABLE or extraFlags,
        )

    private fun isCharging(app: Context): Boolean = try {
        app.getSystemService(BatteryManager::class.java)?.isCharging == true
    } catch (e: Exception) {
        false
    }

    private fun isUnmetered(app: Context): Boolean = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    } catch (e: Exception) {
        false
    }

    private fun recordFailure(app: Context, reason: String) {
        prefs(app).edit().putString(KEY_LAST_FAILURE, reason).apply()
        Log.w(TAG, "Signal update failed: $reason")
        adminLog(LOG_ACTION, "échec : $reason")
        refreshEngineStatus()
    }

    private fun adminLog(action: String, details: String) {
        try {
            if (AppGraph.isInitialized) AppGraph.adminLog.append(ACTOR, action, details)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot write the admin log", e)
        }
    }

    private fun refreshEngineStatus() {
        try {
            if (AppGraph.isInitialized) AppGraph.callEngine.refreshStatus()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot refresh the Signal status", e)
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Daily alarm of the Signal updater. Declared in the manifest, not exported. */
class SignalUpdateAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != SignalUpdater.ACTION_ALARM) return
        // Le processus reste vivant grace au service de premier plan (CallService).
        SignalUpdater.checkNow(context, manual = false)
    }
}

/** Result of the PackageInstaller session. Declared in the manifest, not exported. */
class SignalInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != SignalUpdater.ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        SignalUpdater.onInstallResult(context, status, sessionId, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
