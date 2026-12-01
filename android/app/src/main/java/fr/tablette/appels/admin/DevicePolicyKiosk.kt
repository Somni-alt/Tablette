package fr.tablette.appels.admin

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.app.admin.SystemUpdatePolicy
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.view.inputmethod.InputMethodManager
import fr.tablette.appels.BuildConfig
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.KioskController
import fr.tablette.appels.kiosk.MainActivity

/**
 * Regles du gestionnaire de l'appareil : kiosque, restrictions, applications masquees.
 * References : docs/securite.md 3.2, 3.5, 3.8, 3.12 et docs/architecture.md 4.2.
 *
 * - Sans role de gestionnaire (emulateur, developpement) : aucune regle, juste un message dans les logs.
 * - La camera et le micro du systeme ne sont PAS geres ici mais par DevicePolicyMediaGuard.
 * - applyPolicies() peut bloquer quelques secondes la premiere fois (refus des permissions aux
 *   autres applis) : l'appeler de preference hors du fil principal.
 */
class DevicePolicyKiosk(context: Context) : KioskController {

    private val app = context.applicationContext
    private val dpm: DevicePolicyManager? = app.getSystemService(DevicePolicyManager::class.java)
    private val pm: PackageManager = app.packageManager
    private val admin = KidDeviceAdminReceiver.component(app)
    private val ownPackage = app.packageName
    private val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Erreurs de la derniere application des regles (vide = tout est passe). Conservees entre deux demarrages. */
    val lastErrors: List<String>
        get() = prefs.getStringSet(KEY_LAST_ERRORS, emptySet()).orEmpty().sorted()

    /** Paquets masques par nous (pour l'ecran administrateur). */
    fun hiddenPackages(): Set<String> = prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty().toSet()

    /** Vrai entre enterMaintenance() et le retour dans l'application. */
    fun isInMaintenance(): Boolean = maintenanceActive

    override fun isDeviceOwner(): Boolean =
        try {
            dpm?.isDeviceOwnerApp(ownPackage) == true
        } catch (e: Exception) {
            false
        }

    // -----------------------------------------------------------------------
    // Application des regles
    // -----------------------------------------------------------------------

    @Synchronized
    override fun applyPolicies() {
        val dpm = dpm
        if (dpm == null || !isDeviceOwner()) {
            Log.w(TAG, "Pas gestionnaire de l'appareil : regles ignorees (developpement)")
            return
        }
        val errors = mutableListOf<String>()
        fun step(label: String, block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) { // SecurityException, IllegalStateException, IllegalArgumentException...
                errors += "$label : ${e.javaClass.simpleName}"
                Log.w(TAG, "Regle en echec : $label", e)
            }
        }

        // Mode verrouille, sans aucune fonction systeme (docs/securite.md 3.8).
        step("mode verrouillé") {
            dpm.setLockTaskPackages(admin, arrayOf(ownPackage))
            dpm.setLockTaskFeatures(admin, LOCK_TASK_FEATURES)
        }

        // Ecran d'accueil permanent : notre activite.
        step("écran d'accueil") {
            dpm.clearPackagePersistentPreferredActivities(admin, ownPackage)
            dpm.addPersistentPreferredActivity(admin, homeFilter(), ComponentName(app, MainActivity::class.java))
        }

        step(KEYGUARD_LABEL) {
            if (!dpm.setKeyguardDisabled(admin, true)) {
                errors += "$KEYGUARD_LABEL : refusé (un code de verrouillage est-il défini ?)"
            }
        }
        step("barre d'état") {
            if (!dpm.setStatusBarDisabled(admin, true)) errors += "barre d'état : refusé"
        }
        step("captures d'écran") { dpm.setScreenCaptureDisabled(admin, true) }

        for (restriction in userRestrictions()) {
            step(restriction) { dpm.addUserRestriction(admin, restriction) }
        }

        // Nos propres permissions, accordees sans dialogue (l'enfant ne sait pas lire).
        for (permission in OWN_PERMISSIONS) {
            step(permission) {
                val ok = dpm.setPermissionGrantState(
                    admin, ownPackage, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
                )
                if (!ok) errors += "$permission : refusée"
            }
        }

        // Aucun service d'accessibilite tiers (ils peuvent lire et piloter l'ecran).
        step("accessibilité") {
            if (!dpm.setPermittedAccessibilityServices(admin, emptyList())) {
                errors += "accessibilité : un service tiers est encore actif"
            }
        }
        // Seul le clavier systeme par defaut, pour la saisie dans le mode administrateur.
        // Liste vide = claviers systeme seulement.
        step("claviers") {
            if (!dpm.setPermittedInputMethods(admin, listOfNotNull(defaultImePackage()))) {
                errors += "claviers : un clavier tiers est encore actif"
            }
        }

        step("données USB") { applyUsbDataPolicy(dpm) }
        // Sans QUERY_ALL_PACKAGES, les autres applis sont invisibles : rien ne serait masque ni refuse.
        if (!canSeeAllPackages()) errors += "visibilité des paquets : QUERY_ALL_PACKAGES absent du manifeste"
        // Camera et micro refuses AVANT de masquer : un paquet masque n'apparait plus dans les requetes.
        if (DENY_SENSORS_TO_OTHER_APPS) {
            step("caméra et micro des autres applis") { denySensorsToOtherApps(dpm, errors) }
        }
        step("applications masquées") { hideOtherApps(dpm, errors) }

        // Mises a jour du systeme automatiques la nuit (docs/securite.md 3.14).
        step("mises à jour système") {
            dpm.setSystemUpdatePolicy(
                admin, SystemUpdatePolicy.createWindowedInstallPolicy(UPDATE_WINDOW_START, UPDATE_WINDOW_END),
            )
        }

        prefs.edit().putStringSet(KEY_LAST_ERRORS, errors.toSet()).apply()
        if (errors.isEmpty()) {
            Log.i(TAG, "Regles appliquees")
        } else {
            Log.w(TAG, "Regles appliquees avec ${errors.size} erreur(s) : $errors")
        }
    }

    private fun homeFilter() = IntentFilter(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
        addCategory(Intent.CATEGORY_DEFAULT)
    }

    private fun userRestrictions(): List<String> = buildList {
        addAll(USER_RESTRICTIONS)
        if (DISALLOW_OVERLAY_WINDOWS) add(UserManager.DISALLOW_CREATE_WINDOWS)
        // NFC coupe (docs/securite.md 3.12). Restriction disponible a partir d'Android 15.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            add(UserManager.DISALLOW_NEAR_FIELD_COMMUNICATION_RADIO)
        }
    }

    private fun disableUsbData(): Boolean = !BuildConfig.DEBUG || DISABLE_USB_DATA_IN_DEBUG

    /**
     * Coupe les donnees USB (charge seulement) quand l'appareil le permet.
     * Attention : cela coupe aussi ADB par cable. En version de debogage, on laisse l'USB actif
     * car ADB est le chemin de secours du prototype. En version finale, le mode maintenance
     * (code parent) le rallume temporairement.
     */
    private fun applyUsbDataPolicy(dpm: DevicePolicyManager) {
        if (!disableUsbData()) {
            Log.i(TAG, "Donnees USB laissees actives (version de debogage, ADB reste le chemin de secours)")
            return
        }
        if (!dpm.canUsbDataSignalingBeDisabled()) {
            Log.i(TAG, "Cet appareil ne permet pas de couper les donnees USB")
            return
        }
        if (dpm.isUsbDataSignalingEnabled) dpm.setUsbDataSignalingEnabled(false)
    }

    /**
     * Masque toutes les applications lancables sauf la notre et une petite liste a garder.
     * Un paquet masque disparait des requetes : on garde donc la liste en memoire persistante.
     */
    private fun hideOtherApps(dpm: DevicePolicyManager, errors: MutableList<String>) {
        val keep = keepVisiblePackages()
        val launchable = launcherPackages() - keep
        val hidden = hiddenPackages().toMutableSet()
        val notHidden = mutableListOf<String>()
        for (pkg in (launchable + hidden + SETTINGS_PACKAGE) - keep) {
            // Le parent est en train d'utiliser les Reglages : on les remasquera a la sortie.
            if (pkg == SETTINGS_PACKAGE && maintenanceActive) continue
            dpm.setApplicationHidden(admin, pkg, true) // renvoie false si deja masque
            when {
                dpm.isApplicationHidden(admin, pkg) -> hidden += pkg
                pkg in launchable -> notHidden += pkg
                else -> hidden -= pkg // paquet desinstalle : on l'oublie
            }
        }
        prefs.edit().putStringSet(KEY_HIDDEN, hidden).apply()
        if (notHidden.isNotEmpty()) {
            errors += "applications impossibles à masquer : ${notHidden.sorted().joinToString()}"
        }
    }

    /**
     * Refuse CAMERA et RECORD_AUDIO a tous les autres paquets (docs/securite.md 3.12).
     * Un paquet deja masque (appareil provisionne avant ce correctif) est demasque le temps du refus,
     * puis remasque aussitot : le gestionnaire de permissions ne voit pas les paquets masques.
     */
    private fun denySensorsToOtherApps(dpm: DevicePolicyManager, errors: MutableList<String>) {
        val failed = mutableListOf<String>()
        for (info in packagesHoldingSensorsInfo()) {
            val pkg = info.packageName
            var wasHidden = false
            try {
                wasHidden = dpm.isApplicationHidden(admin, pkg)
                if (wasHidden) dpm.setApplicationHidden(admin, pkg, false)
                val requested = info.requestedPermissions.orEmpty().toSet()
                for (permission in SENSOR_PERMISSIONS) {
                    if (permission !in requested) continue
                    val state = dpm.getPermissionGrantState(admin, pkg, permission)
                    if (state == DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED) continue
                    val ok = try {
                        dpm.setPermissionGrantState(admin, pkg, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED)
                    } catch (e: SecurityException) {
                        false
                    }
                    if (!ok) failed += "$pkg (${permission.substringAfterLast('.')})"
                }
            } catch (e: Exception) { // paquet desinstalle entre-temps, refus du systeme...
                failed += "$pkg (${e.javaClass.simpleName})"
            } finally {
                if (wasHidden) {
                    try {
                        dpm.setApplicationHidden(admin, pkg, true)
                    } catch (e: Exception) {
                        Log.w(TAG, "Impossible de remasquer $pkg", e)
                    }
                }
            }
        }
        if (failed.isNotEmpty()) {
            errors += "caméra ou micro encore autorisés à : ${failed.sorted().joinToString()}"
        }
    }

    /**
     * Autres paquets qui detiennent encore CAMERA ou RECORD_AUDIO. On ne touche pas aux paquets
     * systeme essentiels ni aux applis persistantes (un plantage en boucle declencherait le
     * mode de secours d'Android).
     */
    private fun packagesHoldingSensors(): List<String> = packagesHoldingSensorsInfo().map { it.packageName }

    /**
     * MATCH_UNINSTALLED_PACKAGES : inclut les paquets masques (sinon un paquet masque garderait
     * camera et micro sans que personne le voie). FLAG_INSTALLED ecarte les paquets vraiment
     * desinstalles pour cet utilisateur.
     */
    private fun packagesHoldingSensorsInfo(): List<android.content.pm.PackageInfo> =
        pm.getPackagesHoldingPermissions(
            SENSOR_PERMISSIONS,
            PackageManager.PackageInfoFlags.of(
                (PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.GET_PERMISSIONS).toLong(),
            ),
        ).filter { info ->
            val flags = info.applicationInfo?.flags ?: 0
            val persistent = (flags and ApplicationInfo.FLAG_PERSISTENT) != 0
            val installed = (flags and ApplicationInfo.FLAG_INSTALLED) != 0
            installed && info.packageName != ownPackage && info.packageName !in SENSOR_EXEMPT && !persistent
        }

    private fun canSeeAllPackages(): Boolean =
        app.checkSelfPermission(QUERY_ALL_PACKAGES) == PackageManager.PERMISSION_GRANTED

    private fun launcherPackages(): Set<String> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0L))
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()
    }

    private fun keepVisiblePackages(): Set<String> = buildSet {
        add(ownPackage)
        addAll(NEVER_HIDE)
        defaultImePackage()?.let(::add)
        // Android refuse de masquer le composeur par defaut ; les appels classiques sont
        // bloques par DISALLOW_OUTGOING_CALLS et le mode verrouille.
        defaultDialerPackage()?.let(::add)
    }

    private fun defaultImePackage(): String? =
        try {
            app.getSystemService(InputMethodManager::class.java)?.currentInputMethodInfo?.packageName
                ?: Settings.Secure.getString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                    ?.let { ComponentName.unflattenFromString(it)?.packageName }
        } catch (e: Exception) {
            null
        }

    private fun defaultDialerPackage(): String? =
        try {
            app.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        } catch (e: Exception) {
            null
        }

    // -----------------------------------------------------------------------
    // Mode verrouille et maintenance
    // -----------------------------------------------------------------------

    /**
     * A appeler depuis onResume() de l'activite du kiosque.
     * Si une maintenance est en cours, revenir dans l'application la termine
     * (Reglages remasques, regles reappliquees), puis verrouille.
     */
    override fun enterLockTask(activity: Activity) {
        if (maintenanceActive) {
            exitMaintenance(activity)
            return
        }
        lockNow(activity)
    }

    /** Sortie temporaire du kiosque vers les Reglages (code parent verifie par l'appelant). */
    override fun enterMaintenance(activity: Activity) {
        enterMaintenance(activity, Intent(Settings.ACTION_SETTINGS))
    }

    /**
     * Variante qui ouvre directement un ecran des Reglages, par exemple
     * Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_PRIVACY_SETTINGS ou
     * BatteryOptimization.requestIntent(context).
     *
     * - Retour automatique au kiosque apres [MAINTENANCE_TIMEOUT_MS] (tablette oubliee dans les Reglages).
     * - Les donnees USB (ADB) ne sont rallumees que si [allowUsbDebugging] : choix explicite du parent.
     */
    fun enterMaintenance(activity: Activity, target: Intent, allowUsbDebugging: Boolean = false) {
        maintenanceActive = true
        scheduleMaintenanceTimeout()
        Log.i(TAG, "Debut du mode maintenance (USB : $allowUsbDebugging)")
        try {
            activity.stopLockTask()
        } catch (e: Exception) {
            Log.w(TAG, "stopLockTask a echoue", e)
        }
        val dpm = dpm
        if (dpm != null && isDeviceOwner()) {
            try {
                dpm.setApplicationHidden(admin, SETTINGS_PACKAGE, false)
            } catch (e: Exception) {
                Log.w(TAG, "Impossible d'afficher les Reglages", e)
            }
            // Rallume l'USB pour un depannage par ADB, seulement sur demande (recoupe a la sortie).
            if (allowUsbDebugging && disableUsbData()) {
                try {
                    if (dpm.canUsbDataSignalingBeDisabled()) dpm.setUsbDataSignalingEnabled(true)
                } catch (e: Exception) {
                    Log.w(TAG, "Impossible de rallumer les donnees USB", e)
                }
            }
        } else {
            Log.w(TAG, "Pas gestionnaire de l'appareil : maintenance sans regles a lever")
        }
        try {
            activity.startActivity(Intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Ecran de maintenance introuvable : retour au kiosque")
            exitMaintenance(activity)
        } catch (e: SecurityException) {
            Log.w(TAG, "Ecran de maintenance refuse : retour au kiosque")
            exitMaintenance(activity)
        }
    }

    /**
     * Appelee sur le fil principal (onResume, bouton du mode administrateur) : verrouille tout de
     * suite (le mode verrouille bloque deja toute sortie), puis remasque les Reglages et recoupe
     * l'USB hors du fil principal (applyPolicies peut prendre plusieurs secondes : risque d'ANR).
     */
    override fun exitMaintenance(activity: Activity) {
        maintenanceActive = false
        cancelMaintenanceTimeout()
        Log.i(TAG, "Fin du mode maintenance")
        lockNow(activity)
        applyPoliciesInBackground()
    }

    private fun applyPoliciesInBackground() {
        Thread({
            try {
                applyPolicies()
            } catch (e: Exception) {
                Log.w(TAG, "applyPolicies a echoue", e)
            }
        }, "policies").start()
    }

    private fun scheduleMaintenanceTimeout() {
        cancelMaintenanceTimeout()
        val r = Runnable {
            if (!maintenanceActive) return@Runnable
            Log.w(TAG, "Maintenance oubliee : retour automatique au kiosque")
            maintenanceActive = false
            try {
                AppGraph.adminLog.append("système", "maintenance_timeout", "retour automatique au kiosque après 10 minutes")
            } catch (e: Exception) {
                Log.w(TAG, "Journal d'administration indisponible", e)
            }
            // Remasque les Reglages (ce qui les ferme) et recoupe l'USB, meme si l'activite ne revient pas.
            applyPoliciesInBackground()
            try {
                app.startActivity(
                    Intent(app, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            } catch (e: Exception) {
                Log.w(TAG, "Impossible de ramener le kiosque au premier plan", e)
            }
        }
        maintenanceTimeout = r
        mainHandler.postDelayed(r, MAINTENANCE_TIMEOUT_MS)
    }

    private fun cancelMaintenanceTimeout() {
        maintenanceTimeout?.let { mainHandler.removeCallbacks(it) }
        maintenanceTimeout = null
    }

    // -----------------------------------------------------------------------
    // Extinction (docs/securite.md 3.1)
    // -----------------------------------------------------------------------

    /**
     * Le mode verrouille masque le menu marche/arret (LOCK_TASK_FEATURE_NONE) : sans lui, la tablette
     * ne peut pas etre eteinte. Ce menu n'est rendu au parent que pendant [POWER_MENU_MS], depuis le
     * mode administrateur (code parent), puis les fonctions du mode verrouille sont remises.
     * Renvoie false sans role de gestionnaire.
     */
    fun allowPowerMenuTemporarily(): Boolean {
        val dpm = dpm
        if (dpm == null || !isDeviceOwner()) {
            Log.w(TAG, "Pas gestionnaire de l'appareil : menu marche/arret deja disponible")
            return false
        }
        return try {
            dpm.setLockTaskFeatures(admin, LOCK_TASK_FEATURES or DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS)
            powerMenuRestore?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable { restoreLockTaskFeatures() }
            powerMenuRestore = r
            mainHandler.postDelayed(r, POWER_MENU_MS)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Impossible d'afficher le menu marche/arret", e)
            false
        }
    }

    private fun restoreLockTaskFeatures() {
        powerMenuRestore = null
        try {
            if (isDeviceOwner()) dpm?.setLockTaskFeatures(admin, LOCK_TASK_FEATURES)
        } catch (e: Exception) {
            Log.w(TAG, "Impossible de remettre les fonctions du mode verrouille", e)
        }
    }

    // -----------------------------------------------------------------------
    // Appels telephoniques entrants (docs/architecture.md 4.2)
    // -----------------------------------------------------------------------

    /** Vrai si l'appareil peut recevoir des appels telephoniques classiques. */
    fun hasVoiceTelephony(): Boolean =
        try {
            pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_CALLING)
        } catch (e: Exception) {
            true
        }

    /** Vrai si notre RejectAllCallsService filtre les appels entrants (role CALL_SCREENING). */
    fun isCallScreeningRoleHeld(): Boolean =
        try {
            app.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true
        } catch (e: Exception) {
            false
        }

    /**
     * Demande du role CALL_SCREENING (boite de dialogue du systeme, a lancer avec
     * startActivityForResult), ou null s'il est deja tenu ou indisponible. Au provisionnement :
     * adb shell cmd role add-role-holder android.app.role.CALL_SCREENING fr.tablette.appels
     */
    fun callScreeningRoleRequest(): Intent? =
        try {
            val roles = app.getSystemService(RoleManager::class.java)
            if (roles == null || !roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) ||
                roles.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
            ) {
                null
            } else {
                roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
            }
        } catch (e: Exception) {
            null
        }

    private fun lockNow(activity: Activity) {
        val permitted = try {
            dpm?.isLockTaskPermitted(ownPackage) == true
        } catch (e: Exception) {
            false
        }
        if (!permitted) {
            Log.w(TAG, "Mode verrouille non autorise (pas gestionnaire ?) : ignore")
            return
        }
        val am = activity.getSystemService(ActivityManager::class.java)
        if (am?.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED) return
        try {
            activity.startLockTask()
        } catch (e: Exception) { // par exemple si l'activite n'est pas au premier plan
            Log.w(TAG, "startLockTask a echoue", e)
        }
    }

    // -----------------------------------------------------------------------
    // Rapport d'integrite (ecran administrateur, tests T3, T12, T13, T15)
    // -----------------------------------------------------------------------

    /** Peut prendre un moment (requetes au gestionnaire de paquets) : eviter le fil principal si possible. */
    override fun integrityReport(): Map<String, Boolean> {
        val dpm = dpm
        val owner = isDeviceOwner()
        val um = app.getSystemService(UserManager::class.java)
        val am = app.getSystemService(ActivityManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)

        fun safely(block: () -> Boolean): Boolean =
            try {
                block()
            } catch (e: Exception) {
                false
            }
        fun restricted(vararg restrictions: String): Boolean =
            restrictions.all { r -> safely { um?.hasUserRestriction(r) == true } }
        fun granted(permission: String): Boolean =
            app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

        return linkedMapOf(
            "Gestionnaire de l'appareil actif" to owner,
            "Mode verrouillé actif" to safely { am?.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED },
            "Mode verrouillé autorisé pour l'appli" to safely { dpm?.isLockTaskPermitted(ownPackage) == true },
            "Boutons système masqués en mode verrouillé" to
                safely { owner && dpm?.getLockTaskFeatures(admin) == LOCK_TASK_FEATURES },
            "Écran d'accueil par défaut" to safely { isDefaultHome() },
            "Écran de verrouillage désactivé" to
                safely { owner && keyguard?.isDeviceSecure == false && lastErrors.none { it.startsWith(KEYGUARD_LABEL) } },
            "Barre d'état désactivée" to safely { owner && dpm?.isStatusBarDisabled == true },
            "Captures d'écran bloquées" to safely { dpm?.getScreenCaptureDisabled(admin) == true },
            "Caméra coupée par le système (hors appel)" to safely { dpm?.getCameraDisabled(admin) == true },
            "Micro coupé par le système (hors appel)" to restricted(UserManager.DISALLOW_UNMUTE_MICROPHONE),
            "Caméra autorisée à notre appli" to granted(Manifest.permission.CAMERA),
            "Micro autorisé à notre appli" to granted(Manifest.permission.RECORD_AUDIO),
            "Notifications autorisées à notre appli" to granted(Manifest.permission.POST_NOTIFICATIONS),
            "Remise à zéro et mode sans échec bloqués" to
                restricted(UserManager.DISALLOW_FACTORY_RESET, UserManager.DISALLOW_SAFE_BOOT),
            "Appels et SMS classiques bloqués" to
                restricted(UserManager.DISALLOW_OUTGOING_CALLS, UserManager.DISALLOW_SMS),
            "Appels téléphoniques entrants refusés" to safely { !hasVoiceTelephony() || isCallScreeningRoleHeld() },
            "Réseau 2G interdit" to restricted(UserManager.DISALLOW_CELLULAR_2G),
            "Bluetooth coupé" to restricted(UserManager.DISALLOW_BLUETOOTH, UserManager.DISALLOW_BLUETOOTH_SHARING),
            "Transfert de fichiers USB bloqué" to
                restricted(UserManager.DISALLOW_USB_FILE_TRANSFER, UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA),
            "Toutes les restrictions en place" to restricted(*userRestrictions().toTypedArray()),
            "Aucun service d'accessibilité tiers" to
                safely { owner && dpm?.getPermittedAccessibilityServices(admin)?.isEmpty() == true },
            // Faux en version de debogage sur un appareil compatible : c'est voulu (ADB).
            "Données USB coupées (si l'appareil le permet)" to
                safely { dpm != null && (!dpm.canUsbDataSignalingBeDisabled() || !dpm.isUsbDataSignalingEnabled) },
            "Autres applications masquées" to
                safely { owner && canSeeAllPackages() && (launcherPackages() - keepVisiblePackages()).isEmpty() },
            "Réglages masqués" to safely { owner && dpm?.isApplicationHidden(admin, SETTINGS_PACKAGE) == true },
            "Caméra et micro refusés aux autres applis" to
                safely { canSeeAllPackages() && packagesHoldingSensors().isEmpty() },
            "Mises à jour système la nuit" to
                safely { dpm?.systemUpdatePolicy?.policyType == SystemUpdatePolicy.TYPE_INSTALL_WINDOWED },
            "Optimisation de batterie désactivée" to safely { BatteryOptimization.isIgnoring(app) },
            "Dernière application des règles sans erreur" to (owner && lastErrors.isEmpty()),
        )
    }

    private fun isDefaultHome(): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = pm.resolveActivity(
            home, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
        )
        return info?.activityInfo?.packageName == ownPackage
    }

    companion object {
        private const val TAG = "TabletteAdmin"

        /**
         * false : LOCK_TASK_FEATURE_NONE (aucune fonction systeme en mode verrouille).
         * true : LOCK_TASK_FEATURE_SYSTEM_INFO, pour le test de l'indicateur camera/micro
         * d'Android (docs/securite.md 3.8, test T15).
         */
        const val SHOW_SYSTEM_INFO = false

        private val LOCK_TASK_FEATURES =
            if (SHOW_SYSTEM_INFO) DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
            else DevicePolicyManager.LOCK_TASK_FEATURE_NONE

        /**
         * DISALLOW_CREATE_WINDOWS n'est pas pose dans ce prototype (consigne de l'etape admin).
         * TODO: docs/securite.md 3.12 le demande : trancher, puis passer a true et tester (T12).
         */
        private const val DISALLOW_OVERLAY_WINDOWS = false

        /** Refuse CAMERA et RECORD_AUDIO aux autres paquets (docs/securite.md 3.12, test T13). */
        private const val DENY_SENSORS_TO_OTHER_APPS = true

        /** Les versions de debogage gardent l'USB (ADB = chemin de secours). Mettre true pour tester. */
        private const val DISABLE_USB_DATA_IN_DEBUG = false

        /** Retour automatique au kiosque si un parent oublie la tablette en maintenance. */
        private const val MAINTENANCE_TIMEOUT_MS = 10 * 60_000L

        /** Duree pendant laquelle le menu marche/arret est rendu au parent pour eteindre la tablette. */
        private const val POWER_MENU_MS = 2 * 60_000L

        private val mainHandler = Handler(Looper.getMainLooper())
        private var maintenanceTimeout: Runnable? = null
        private var powerMenuRestore: Runnable? = null

        /** Fenetre d'installation des mises a jour systeme : 02:00 a 05:00 (minutes depuis minuit). */
        private const val UPDATE_WINDOW_START = 2 * 60
        private const val UPDATE_WINDOW_END = 5 * 60

        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val QUERY_ALL_PACKAGES = "android.permission.QUERY_ALL_PACKAGES"

        private const val PREFS_NAME = "admin_policies"
        private const val KEY_HIDDEN = "hidden_packages"
        private const val KEY_LAST_ERRORS = "last_errors"

        private const val KEYGUARD_LABEL = "écran de verrouillage"

        /** Partage entre les instances (AppGraph et PolicyComplianceActivity en creent chacune une). */
        @Volatile
        private var maintenanceActive = false

        private val USER_RESTRICTIONS = listOf(
            UserManager.DISALLOW_FACTORY_RESET,
            UserManager.DISALLOW_SAFE_BOOT,
            UserManager.DISALLOW_ADD_USER,
            UserManager.DISALLOW_USER_SWITCH,
            UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA,
            UserManager.DISALLOW_USB_FILE_TRANSFER,
            UserManager.DISALLOW_OUTGOING_CALLS,
            UserManager.DISALLOW_SMS,
            UserManager.DISALLOW_CELLULAR_2G,
            UserManager.DISALLOW_CONFIG_TETHERING,
            UserManager.DISALLOW_CONFIG_VPN,
            UserManager.DISALLOW_CONFIG_PRIVATE_DNS,
            UserManager.DISALLOW_CONFIG_CREDENTIALS,
            UserManager.DISALLOW_CONFIG_DATE_TIME,
            UserManager.DISALLOW_NETWORK_RESET,
            UserManager.DISALLOW_AIRPLANE_MODE,
            UserManager.DISALLOW_BLUETOOTH,
            UserManager.DISALLOW_BLUETOOTH_SHARING,
            UserManager.DISALLOW_SYSTEM_ERROR_DIALOGS,
            // TODO(version finale): DISALLOW_DEBUGGING_FEATURES. Pas dans le prototype : ADB est le
            //   chemin de secours.
            // TODO(version finale): DISALLOW_INSTALL_UNKNOWN_SOURCES, une fois les mises a jour
            //   par PackageInstaller en place (docs/architecture.md 4.7).
            // TODO: DISALLOW_CONFIG_WIFI seulement si l'ajout d'un reseau Wi-Fi passe par le mode
            //   administrateur ; pour l'instant le Wi-Fi doit rester configurable.
        )

        private val OWN_PERMISSIONS = listOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.READ_PHONE_STATE,
        )

        private val SENSOR_PERMISSIONS = arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
        )

        /** Jamais masques : systeme, permissions, installateur, services Google, voix de secours. */
        private val NEVER_HIDE = setOf(
            "android",
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.google.android.gms",
            // Moteurs de synthese vocale (voix de secours de PromptPlayer).
            "com.google.android.tts",
            "com.samsung.SMT",
        )

        /** Paquets systeme essentiels auxquels on ne retire jamais camera ni micro. */
        private val SENSOR_EXEMPT = setOf(
            "android",
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.shell",
            "com.android.phone",
            "com.android.server.telecom",
        )
    }
}
