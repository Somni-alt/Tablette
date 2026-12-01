package fr.tablette.appels.kiosk

import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import fr.tablette.appels.core.AppGraph

/**
 * Rejects every incoming telephony call (docs/architecture.md 4.2): the SIM must never let a
 * stranger reach the child outside the whitelist and the ZRTP gate.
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
        val response = if (incoming) {
            CallResponse.Builder()
                .setDisallowCall(true)
                .setRejectCall(true)
                .setSkipNotification(true)
                .build()
        } else {
            // Appels sortants : deja bloques par DISALLOW_OUTGOING_CALLS (sauf urgences).
            CallResponse.Builder().build()
        }
        try {
            respondToCall(callDetails, response)
        } catch (e: Exception) {
            Log.w(TAG, "respondToCall failed", e)
        }
        if (incoming) {
            Log.i(TAG, "Incoming telephony call rejected")
            try {
                AppGraph.adminLog.append("système", "appel téléphonique refusé")
            } catch (e: Exception) {
                Log.w(TAG, "Admin log unavailable", e)
            }
        }
    }

    private companion object {
        const val TAG = "Tablette/Screening"
    }
}
