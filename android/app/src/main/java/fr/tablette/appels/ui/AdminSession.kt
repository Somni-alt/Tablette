package fr.tablette.appels.ui

import android.util.Log
import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.AppGraph

/** Last user interaction, fed by MainActivity.onUserInteraction(), for the admin inactivity timeout. */
object UserActivity {
    @Volatile
    var lastInteractionMs: Long = System.currentTimeMillis()
        private set

    fun touch() {
        lastInteractionMs = System.currentTimeMillis()
    }

    fun idleMs(nowMs: Long = System.currentTimeMillis()): Long = nowMs - lastInteractionMs
}

/** Admin mode closes itself after 5 minutes without interaction. */
const val ADMIN_IDLE_TIMEOUT_MS = 5 * 60_000L

/** The PIN screen closes itself after 1 minute without interaction (a child may have found it). */
const val PIN_IDLE_TIMEOUT_MS = 60_000L

fun slotLabel(slot: AdminSlot): String = when (slot) {
    AdminSlot.PARENT_A -> "Parent A"
    AdminSlot.PARENT_B -> "Parent B"
}

/** Appends to the admin log without ever crashing the UI. Never pass secrets (PIN, password). */
fun adminLog(actor: String, action: String, details: String = "") {
    try {
        AppGraph.adminLog.append(actor, action, details)
    } catch (e: Exception) {
        Log.e("Tablette/Admin", "Cannot write admin log ($action)", e)
    }
}
