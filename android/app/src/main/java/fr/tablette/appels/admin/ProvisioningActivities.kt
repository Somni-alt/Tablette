package fr.tablette.appels.admin

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Bundle
import android.util.Log

/*
 * Provisionnement par QR code (plus tard). Pour le prototype, la tablette est provisionnee
 * avec "adb shell dpm set-device-owner" (docs/architecture.md, section 10).
 */

/**
 * Repond a ACTION_GET_PROVISIONING_MODE : on veut toujours un appareil entierement gere.
 */
class ProvisioningModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val allowed = intent?.getIntegerArrayListExtra(
            DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES
        )
        val wanted = DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE
        if (allowed != null && wanted !in allowed) {
            Log.e(TAG, "Le mode entierement gere n'est pas propose : provisionnement annule")
            setResult(RESULT_CANCELED)
        } else {
            setResult(
                RESULT_OK,
                Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, wanted),
            )
        }
        finish()
    }

    private companion object {
        const val TAG = "TabletteAdmin"
    }
}

/**
 * Appelee par l'assistant de configuration une fois le role de gestionnaire attribue
 * (ACTION_ADMIN_POLICY_COMPLIANCE). Applique les regles puis rend la main.
 * applyPolicies() peut prendre quelques secondes la premiere fois : on le fait hors du fil principal.
 */
class PolicyComplianceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kiosk = DevicePolicyKiosk(applicationContext)
        Thread({
            try {
                kiosk.applyPolicies()
            } catch (e: Exception) {
                // applyPolicies() attrape deja ses erreurs ; filet de securite.
                Log.e(TAG, "Echec de l'application des regles", e)
            }
            runOnUiThread {
                setResult(RESULT_OK)
                finish()
            }
        }, "policy-compliance").start()
    }

    private companion object {
        const val TAG = "TabletteAdmin"
    }
}
