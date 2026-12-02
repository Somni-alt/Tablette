package fr.tablette.appels.call

import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.kiosk.SimCallBlocker

/**
 * Foreground service that keeps the process alive: the call engine watches Signal's notifications,
 * the daily Signal updater runs in this process, and SimCallBlocker rejects SIM calls from numbers
 * of the address book (not screened by RejectAllCallsService).
 *
 * Started by MainActivity only, never from a BOOT_COMPLETED receiver.
 * Type systemExempted when the app is Device Owner, specialUse otherwise (emulator, development).
 */
class CallService : Service() {

    private var simCalls: SimCallBlocker? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        if (simCalls == null) {
            simCalls = try {
                SimCallBlocker(applicationContext).also { it.start() }
            } catch (e: Exception) {
                Log.e(TAG, "Cannot start the SIM call blocker", e)
                null
            }
        }
        if (AppGraph.isInitialized) {
            AppGraph.callEngine.start()
            try {
                SignalUpdater.schedule(applicationContext)
            } catch (e: Exception) {
                Log.e(TAG, "Cannot schedule the Signal updater", e)
            }
        } else {
            Log.e(TAG, "AppGraph not initialized, call engine not started")
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            simCalls?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot stop the SIM call blocker", e)
        }
        simCalls = null
        // Echec ferme : camera et micro reverrouilles si le service disparait.
        try {
            if (AppGraph.isInitialized) AppGraph.mediaGuard.blockCapture()
        } catch (e: Exception) {
            Log.e(TAG, "Cannot block capture in onDestroy", e)
        }
        super.onDestroy()
    }

    private fun startInForeground() {
        val notification = Ringer(applicationContext).serviceNotification()
        val primaryType = if (isDeviceOwner()) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        }
        try {
            startForeground(Ringer.ID_SERVICE, notification, primaryType)
            return
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed with type $primaryType, falling back to specialUse", e)
        }
        if (primaryType == ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) return
        try {
            startForeground(Ringer.ID_SERVICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
        }
    }

    private fun isDeviceOwner(): Boolean = try {
        getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(packageName) == true
    } catch (e: Exception) {
        false
    }

    private companion object {
        const val TAG = "Tablette/CallService"
    }
}
