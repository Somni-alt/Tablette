package fr.tablette.appels.kiosk

import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import fr.tablette.appels.admin.SignalSetupWindow
import fr.tablette.appels.core.AppGraph

/**
 * Rejects every incoming telephony call (docs/architecture.md 4.2): the SIM must never let a
 * stranger reach the child. Video calls go through Signal only, behind our own screens.
 *
 * Single exception: the Signal setup mode (DevicePolicyKiosk.enterSignalSetup, parent code,
 * 15 minutes at most). Signal may verify the SIM number with a voice call, so incoming calls are
 * let through while SignalSetupWindow is open and unexpired. They are never answered for anyone.
 *
 * Active only while the app holds the CALL_SCREENING role. Granted at provisioning:
 *   adb shell cmd role add-role-holder android.app.role.CALL_SCREENING fr.tablette.appels
 * (or from the admin status screen). Emergency calls are never screened by Android.
 *
 * The caller's number is never logged.
 */
class RejectAllCallsService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val incoming = callDetails.callDirection == Call.Details.DIRECTION_INCOMING
        val setupOpen = incoming && SignalSetupWindow.isOpen(this)
        val response = if (incoming && !setupOpen) {
            CallResponse.Builder()
                .setDisallowCall(true)
                .setRejectCall(true)
                .setSkipNotification(true)
                .build()
        } else {
            // Appels sortants : deja bloques par DISALLOW_OUTGOING_CALLS (sauf urgences).
            // Mode inscription Signal : l'appel entrant sonne normalement.
            CallResponse.Builder().build()
        }
        try {
            respondToCall(callDetails, response)
        } catch (e: Exception) {
            Log.w(TAG, "respondToCall failed", e)
        }
        if (!incoming) return
        if (setupOpen) {
            Log.i(TAG, "Incoming telephony call allowed (Signal setup mode)")
            adminLog("appel téléphonique laissé passer (mode inscription Signal)")
        } else {
            Log.i(TAG, "Incoming telephony call rejected")
            adminLog("appel téléphonique refusé")
        }
    }

    private fun adminLog(action: String) {
        try {
            AppGraph.adminLog.append("système", action)
        } catch (e: Exception) {
            Log.w(TAG, "Admin log unavailable", e)
        }
    }

    private companion object {
        const val TAG = "Tablette/Screening"
    }
}
