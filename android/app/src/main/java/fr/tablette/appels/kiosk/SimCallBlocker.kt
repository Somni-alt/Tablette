package fr.tablette.appels.kiosk

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import fr.tablette.appels.admin.SignalSetupWindow
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.CallUiState

/**
 * Rejects the SIM calls that RejectAllCallsService never sees.
 *
 * Since Android 10, Telecom asks a call-screening app that is not the default dialer only about
 * numbers that are NOT in the address book. Our approved contacts are written to the address book
 * (Signal needs them there), so a normal phone call from a parent's number would ring with the
 * system ringtone, and nobody could answer or silence it in lock task mode.
 *
 * Watches the SIM call state (TelephonyCallback: mobile calls only, READ_PHONE_STATE) and, while a
 * SIM call rings, rejects it with TelecomManager.endCall() (ANSWER_PHONE_CALLS, granted by the
 * Device Owner). Never during the Signal setup mode (Signal may verify the number with a voice
 * call), and only while our call engine is Idle or Ended: endCall() acts on Telecom's foreground
 * call, which could be a Signal call when Signal uses Telecom.
 *
 * The caller's number is never read nor logged.
 */
class SimCallBlocker(context: Context) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var callback: TelephonyCallback? = null

    @Volatile
    private var simRinging = false

    /** Idempotent. Without telephony or READ_PHONE_STATE: nothing (logged). */
    fun start() {
        if (callback != null) return
        if (!app.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_CALLING)) return
        val tm = app.getSystemService(TelephonyManager::class.java) ?: return
        if (app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "READ_PHONE_STATE missing: SIM calls from contacts are not rejected")
            return
        }
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                simRinging = state == TelephonyManager.CALL_STATE_RINGING
                if (simRinging) onSimRinging()
            }
        }
        try {
            tm.registerTelephonyCallback(app.mainExecutor, cb)
            callback = cb
        } catch (e: Exception) { // SecurityException
            Log.w(TAG, "Cannot watch the SIM call state", e)
        }
    }

    fun stop() {
        val cb = callback ?: return
        callback = null
        main.removeCallbacksAndMessages(null)
        try {
            app.getSystemService(TelephonyManager::class.java)?.unregisterTelephonyCallback(cb)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot stop watching the SIM call state", e)
        }
    }

    /**
     * The SIM state can turn RINGING a moment before Telecom lists the call as ringing: retry for a
     * few seconds while it still rings. A call refused by RejectAllCallsService stops ringing at once.
     */
    private fun onSimRinging() {
        main.removeCallbacksAndMessages(null)
        tryReject(attempt = 0)
    }

    private fun tryReject(attempt: Int) {
        val setupOpen = SignalSetupWindow.isOpen(app)
        val engineState = try {
            if (AppGraph.isInitialized) AppGraph.callEngine.state.value else CallUiState.Idle
        } catch (e: Exception) {
            CallUiState.Idle
        }
        if (!shouldReject(simRinging, setupOpen, engineState)) return
        if (endRingingCall()) {
            Log.i(TAG, "SIM call from a contact rejected")
            try {
                AppGraph.adminLog.append("système", "appel téléphonique refusé (contact)")
            } catch (e: Exception) {
                Log.w(TAG, "Admin log unavailable", e)
            }
            return
        }
        if (attempt + 1 < RETRY_DELAYS_MS.size) {
            main.postDelayed({ tryReject(attempt + 1) }, RETRY_DELAYS_MS[attempt + 1])
        }
    }

    @Suppress("DEPRECATION") // endCall reste le seul moyen de refuser un appel non filtre (ANSWER_PHONE_CALLS).
    private fun endRingingCall(): Boolean {
        if (app.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "ANSWER_PHONE_CALLS missing: the SIM call keeps ringing")
            return false
        }
        return try {
            app.getSystemService(TelecomManager::class.java)?.endCall() == true
        } catch (e: Exception) { // SecurityException
            Log.w(TAG, "endCall failed", e)
            false
        }
    }

    companion object {
        private const val TAG = "Tablette/SimCalls"

        /** First try at once, then retries while the SIM still rings. */
        private val RETRY_DELAYS_MS = longArrayOf(0L, 300L, 700L, 1_500L, 3_000L)

        /** Pure rule (unit-tested): reject a ringing SIM call only outside setup and outside any Signal call. */
        fun shouldReject(simRinging: Boolean, signalSetupOpen: Boolean, engineState: CallUiState): Boolean =
            simRinging && !signalSetupOpen && (engineState is CallUiState.Idle || engineState is CallUiState.Ended)
    }
}
