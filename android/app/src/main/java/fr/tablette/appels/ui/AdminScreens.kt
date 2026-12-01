package fr.tablette.appels.ui

import android.app.Activity
import android.content.Intent
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.tablette.appels.BuildConfig
import fr.tablette.appels.admin.BatteryOptimization
import fr.tablette.appels.admin.DevicePolicyKiosk
import fr.tablette.appels.call.LinphoneEngine
import fr.tablette.appels.core.AdminLogEntry
import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.AppGraph
import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallLogEntry
import fr.tablette.appels.core.CallOutcome
import fr.tablette.appels.core.CallUiState
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.RegistrationState
import fr.tablette.appels.core.SipAccountConfig
import fr.tablette.appels.core.SipAddresses
import fr.tablette.appels.core.Settings
import fr.tablette.appels.core.TextMode
import fr.tablette.appels.storage.Pbkdf2PinManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import android.provider.Settings as AndroidSettings

/*
 * Admin mode (adults only, French text is fine here).
 * Every change is written to the append-only admin log with the parent's slot as actor.
 * Secrets (PIN, SIP password) are never logged.
 *
 * Governance (securite 3.10, see Governance.kt): once both parents have a code, any change that
 * widens access (new contact or device, right switched on, new ZRTP verification, wider hours or
 * limits) also needs the OTHER parent's code. Removing or restricting needs one code only.
 * TODO: the "host code plus a 24-72 h delay with a banner" alternative is not built.
 */

private const val TAG = "Tablette/Admin"
private const val DEFAULT_SIP_DOMAIN = "sip.linphone.org"
private const val REQUEST_CALL_SCREENING = 4201

private enum class AdminSection(val title: String, val hint: String) {
    SIP("Compte SIP", "Compte sip.linphone.org de la tablette"),
    CONTACTS("Contacts", "Ajouter, modifier ou retirer"),
    VERIFY("Vérifier un contact", "Code ZRTP en face à face"),
    HOURS("Horaires et limites", "Heures d'appel, durée, tentatives"),
    PAUSE("Pause", "Couper les appels un moment"),
    TEXT_MODE("Affichage des mots", "Majuscules, minuscules ou aucun"),
    PINS("Codes parents", "Changer mon code, code du parent B"),
    STATUS("État de la tablette", "Verrous, connexion, batterie"),
    LOGS("Journaux", "Appels et administration"),
    MAINTENANCE("Maintenance", "Wi-Fi, Réglages, confidentialité"),
    POWER("Éteindre la tablette", "Menu marche/arrêt pendant 2 minutes"),
}

/** A widening change waiting for the other parent's code. */
private class PendingApproval(val reason: String, val action: () -> Unit)

/** Asks for the other parent's code when needed, then runs the action. */
private typealias RequireApproval = (reason: String, action: () -> Unit) -> Unit

/** Both parents have a code: widening changes need the other one too. Fails closed (see hasPin). */
private fun otherParentMustApprove(slot: AdminSlot): Boolean =
    (AppGraph.pins as? Pbkdf2PinManager)?.hasPin(Governance.otherSlot(slot)) ?: false

private fun linphoneEngine(): LinphoneEngine? = AppGraph.callEngine as? LinphoneEngine

@Composable
fun AdminRoot(slot: AdminSlot, activity: Activity, onExit: () -> Unit) {
    val actor = slot.name
    var section by remember { mutableStateOf<AdminSection?>(null) }
    var pending by remember { mutableStateOf<PendingApproval?>(null) }
    val currentOnExit by rememberUpdatedState(onExit)
    val requireApproval: RequireApproval = { reason, action ->
        if (otherParentMustApprove(slot)) pending = PendingApproval(reason, action) else action()
    }

    val quit = {
        if (AppGraph.callEngine.state.value.isActiveCall()) {
            runCatching { AppGraph.callEngine.hangUp() }
        }
        adminLog(actor, "admin_exit")
        onExit()
    }

    // Sortie automatique apres 5 minutes sans interaction (jamais pendant un appel).
    LaunchedEffect(Unit) {
        UserActivity.touch()
        while (true) {
            delay(10_000)
            val idle = AppGraph.callEngine.state.value is CallUiState.Idle
            if (idle && UserActivity.idleMs() > ADMIN_IDLE_TIMEOUT_MS) {
                adminLog(actor, "admin_timeout", "5 minutes sans activité")
                currentOnExit()
                break
            }
        }
    }
    BackHandler { if (section != null) section = null else quit() }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .imePadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (section != null) {
                OutlinedButton(onClick = { section = null }) { Text("← Menu") }
            }
            Text(
                text = section?.title ?: "Mode administrateur",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            Text(slotLabel(slot), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = quit) { Text("Quitter") }
        }
        HorizontalDivider()
        Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp)) {
            when (section) {
                null -> AdminMenu(onOpen = { section = it })
                AdminSection.SIP -> SipAccountSection(actor)
                AdminSection.CONTACTS -> ContactsSection(actor, requireApproval)
                AdminSection.VERIFY -> VerifySection(actor, requireApproval)
                AdminSection.HOURS -> HoursSection(actor, requireApproval)
                AdminSection.PAUSE -> PauseSection(actor)
                AdminSection.TEXT_MODE -> TextModeSection(actor)
                AdminSection.PINS -> PinsSection(slot, onDone = { section = null })
                AdminSection.STATUS -> StatusSection(activity, actor)
                AdminSection.LOGS -> LogsSection()
                AdminSection.MAINTENANCE -> MaintenanceSection(activity, actor)
                AdminSection.POWER -> PowerSection(actor)
            }
        }
    }

    pending?.let { p ->
        OtherParentApproval(slot, p, onClose = { pending = null })
    }
}

/**
 * Full-screen code pad for the OTHER parent's code (securite 3.10). Shown in a dialog so that the
 * section underneath keeps what was typed. The action runs only if the code is the other parent's.
 */
@Composable
private fun OtherParentApproval(actorSlot: AdminSlot, pending: PendingApproval, onClose: () -> Unit) {
    val other = Governance.otherSlot(actorSlot)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val lockoutMs by produceState(initialValue = 0L) {
        while (true) {
            value = runCatching { AppGraph.pins.lockoutRemainingMs() }.getOrDefault(0L)
            delay(500)
        }
    }
    val locked = lockoutMs > 0
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(24.dp)) {
                Text(
                    "Accord du ${slotLabel(other).lowercase(Locale.FRANCE)} nécessaire : ${pending.reason}",
                    style = MaterialTheme.typography.titleLarge,
                )
                Text("Cette modification élargit l'accès à l'enfant : l'autre parent tape son propre code.")
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    PinPad(
                        title = "Code du ${slotLabel(other).lowercase(Locale.FRANCE)}",
                        message = when {
                            locked -> "Trop d'essais. Réessayez dans ${formatDuration(lockoutMs)}"
                            error != null -> error
                            else -> "6 à 12 chiffres"
                        },
                        isError = locked || error != null,
                        enabled = !busy && !locked,
                        cancelLabel = "Annuler",
                        onCancel = onClose,
                        onSubmit = { pin ->
                            busy = true
                            scope.launch {
                                val who = withContext(Dispatchers.Default) {
                                    runCatching { AppGraph.pins.verify(pin) }.getOrNull()
                                }
                                busy = false
                                when (who) {
                                    other -> {
                                        adminLog(other.name, "accord_autre_parent", "pour ${actorSlot.name} : ${pending.reason}")
                                        onClose()
                                        pending.action()
                                    }
                                    actorSlot -> error = "C'est votre propre code : l'autre parent doit taper le sien."
                                    else -> {
                                        error = "Code incorrect"
                                        adminLog("inconnu", "pin_failed", "accord de l'autre parent")
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AdminMenu(onOpen: (AdminSection) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 260.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(AdminSection.entries) { s ->
            Card(onClick = { onOpen(s) }, modifier = Modifier.fillMaxWidth().height(110.dp)) {
                Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Center) {
                    Text(s.title, style = MaterialTheme.typography.titleLarge)
                    Text(s.hint, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Compte SIP
// ---------------------------------------------------------------------------

@Composable
private fun SipAccountSection(actor: String) {
    val registration by AppGraph.callEngine.registration.collectAsStateWithLifecycle()
    var existing by remember { mutableStateOf(runCatching { AppGraph.sipAccount.load() }.getOrNull()) }
    var username by remember { mutableStateOf(existing?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf(existing?.domain ?: DEFAULT_SIP_DOMAIN) }
    var message by remember { mutableStateOf<String?>(null) }

    SectionColumn {
        StatusLine("Connexion", registrationLabel(registration), registration == RegistrationState.OK)
        Text("Compte de la tablette : identifiant aléatoire et mot de passe aléatoire de plus de 20 caractères.")
        AdminTextField("Identifiant", username, { username = it.trim() })
        AdminTextField(
            label = "Mot de passe",
            value = password,
            onValueChange = { password = it },
            password = true,
            placeholder = if (existing != null) "Laisser vide pour garder le mot de passe actuel" else null,
        )
        AdminTextField("Domaine", domain, { domain = it.trim() })
        Button(onClick = {
            val u = username.trim()
            val d = domain.trim().lowercase(Locale.ROOT)
            val pwd = password.ifEmpty { existing?.password.orEmpty() }
            message = when {
                u.isEmpty() || d.isEmpty() -> "Identifiant et domaine obligatoires."
                SipAddresses.normalize("sip:$u@$d") == null -> "Identifiant ou domaine invalide."
                pwd.isEmpty() -> "Mot de passe obligatoire."
                else -> {
                    val config = SipAccountConfig(username = u, password = pwd, domain = d)
                    val saved = runCatching { AppGraph.sipAccount.save(config) }
                        .onFailure { Log.e(TAG, "Cannot save SIP account", it) }
                        .isSuccess
                    if (!saved) {
                        "Échec de l'enregistrement."
                    } else {
                        existing = config
                        password = ""
                        adminLog(actor, "sip_account_saved", "identifiant=$u domaine=$d")
                        restartEngine()
                        "Enregistré. Reconnexion en cours…"
                    }
                }
            }
        }) { Text("Enregistrer et reconnecter") }
        message?.let { Text(it, fontWeight = FontWeight.SemiBold) }
    }
}

private fun restartEngine() {
    try {
        AppGraph.callEngine.stop()
        AppGraph.callEngine.start()
    } catch (e: Exception) {
        Log.e(TAG, "Engine restart failed", e)
    }
}

// ---------------------------------------------------------------------------
// Contacts
// ---------------------------------------------------------------------------

@Composable
private fun ContactsSection(actor: String, requireApproval: RequireApproval) {
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Contact?>(null) }
    var toRemove by remember { mutableStateOf<Contact?>(null) }

    val current = editing
    if (current != null) {
        ContactEditor(
            initial = current,
            isNew = contacts.none { it.id == current.id },
            actor = actor,
            requireApproval = requireApproval,
            onDone = { editing = null },
        )
    } else {
        val sorted = contacts.sortedBy { it.position }
        val childCallable = contacts.count { it.childCanCall }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {
                        editing = Contact(
                            id = UUID.randomUUID().toString(),
                            displayName = "",
                            label = "",
                            sipAddress = "",
                            position = contacts.size,
                        )
                    }) { Text("Ajouter un contact") }
                    NoteCard(
                        "À faire : les photos et les annonces vocales enregistrées ne sont pas encore " +
                            "disponibles dans ce prototype. La tablette affiche une initiale en couleur " +
                            "et utilise la synthèse vocale.",
                    )
                    if (childCallable > MAX_TILES) {
                        Text(
                            "Attention : l'accueil n'affiche que les $MAX_TILES premiers contacts (par position).",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (sorted.isEmpty()) Text("Aucun contact.")
                }
            }
            items(sorted, key = { it.id }) { c ->
                ContactRow(c, onEdit = { editing = c }, onRemove = { toRemove = c })
            }
        }
    }

    toRemove?.let { c ->
        AlertDialog(
            onDismissRequest = { toRemove = null },
            title = { Text("Retirer ${c.displayName} ?") },
            text = {
                Text(
                    "Ce contact ne pourra plus appeler la tablette ni être appelé. Si son téléphone a été " +
                        "perdu ou volé, utilisez aussi « Oublier tous les appareils vérifiés » (Vérifier un contact).",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val removed = runCatching { AppGraph.contacts.remove(c.id) }
                        .onFailure { Log.e(TAG, "Cannot remove contact", it) }
                        .isSuccess
                    // L'adresse quitte la liste blanche : si elle revient, tous les appareils seront oublies.
                    if (removed) runCatching { linphoneEngine()?.retireAddress(c.sipAddress) }
                    adminLog(actor, "contact_removed", contactDetails(c))
                    toRemove = null
                }) { Text("Retirer") }
            },
            dismissButton = { TextButton(onClick = { toRemove = null }) { Text("Annuler") } },
        )
    }
}

@Composable
private fun ContactRow(c: Contact, onEdit: () -> Unit, onRemove: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("${c.label} · ${c.displayName}", style = MaterialTheme.typography.titleMedium)
                Text(c.sipAddress, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(rightsLabel(c) + " · position ${c.position + 1}")
                Text(if (c.zrtpVerifiedOnce) "Appareil vérifié en personne" else "Appareil pas encore vérifié")
            }
            OutlinedButton(onClick = onEdit) { Text("Modifier") }
            OutlinedButton(onClick = onRemove) { Text("Retirer") }
        }
    }
}

@Composable
private fun ContactEditor(
    initial: Contact,
    isNew: Boolean,
    actor: String,
    requireApproval: RequireApproval,
    onDone: () -> Unit,
) {
    var displayName by remember(initial.id) { mutableStateOf(initial.displayName) }
    var label by remember(initial.id) { mutableStateOf(initial.label) }
    var sip by remember(initial.id) { mutableStateOf(initial.sipAddress) }
    var childCanCall by remember(initial.id) { mutableStateOf(initial.childCanCall) }
    var canCallChild by remember(initial.id) { mutableStateOf(initial.canCallChild) }
    var position by remember(initial.id) { mutableIntStateOf(initial.position) }
    var problem by remember(initial.id) { mutableStateOf<String?>(null) }
    var askForget by remember(initial.id) { mutableStateOf<Contact?>(null) }

    /** Saves [updated]; [forget] first forgets every verified device (address already used before). */
    val save: (Contact, Boolean) -> Unit = { updated, forget ->
        val engine = linphoneEngine()
        var forgotten = true
        if (forget && engine != null) {
            forgotten = runCatching { engine.forgetVerifiedDevices() }.getOrDefault(false)
            adminLog(actor, "appareils_verifies_oublies", "adresse déjà utilisée : ${updated.sipAddress} (cache effacé : $forgotten)")
        }
        val ok = runCatching { AppGraph.contacts.upsert(updated) }
            .onFailure { Log.e(TAG, "Cannot save contact", it) }
            .isSuccess
        if (ok) {
            if (!isNew && updated.sipAddress != initial.sipAddress) {
                runCatching { engine?.retireAddress(initial.sipAddress) }
            }
            adminLog(actor, if (isNew) "contact_added" else "contact_updated", contactDetails(updated))
            if (forgotten) onDone() else problem = "Enregistré, mais le cache ZRTP n'a pas pu être effacé : voir le journal."
        } else {
            problem = "Échec de l'enregistrement."
        }
    }

    askForget?.let { pendingContact ->
        AlertDialog(
            onDismissRequest = { askForget = null },
            title = { Text("Adresse déjà utilisée") },
            text = {
                Text(
                    "Cette adresse a déjà été utilisée sur cette tablette : un ancien téléphone pourrait encore " +
                        "être reconnu. Tous les appareils vérifiés vont être oubliés : chaque contact devra être " +
                        "revérifié en personne avant de pouvoir appeler.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askForget = null
                    save(pendingContact, true)
                }) { Text("Oublier et enregistrer") }
            },
            dismissButton = { TextButton(onClick = { askForget = null }) { Text("Annuler") } },
        )
    }

    SectionColumn {
        Text(
            if (isNew) "Nouveau contact" else "Modifier ${initial.displayName}",
            style = MaterialTheme.typography.titleLarge,
        )
        AdminTextField("Prénom pour la voix (ex. Papa)", displayName, { displayName = it })
        AdminTextField("Mot affiché (ex. PAPA ; vide = prénom en majuscules)", label, { label = it })
        AdminTextField(
            label = "Adresse SIP complète (ex. sip:prenom123@sip.linphone.org)",
            value = sip,
            onValueChange = { sip = it.trim() },
            keyboardType = KeyboardType.Email,
        )
        SwitchRow("L'enfant peut appeler ce contact", childCanCall) { childCanCall = it }
        SwitchRow("Ce contact peut appeler l'enfant", canCallChild) { canCallChild = it }
        Stepper(
            label = "Position sur l'accueil",
            value = "${position + 1}",
            onMinus = { position = (position - 1).coerceAtLeast(0) },
            onPlus = { position = (position + 1).coerceAtMost(99) },
        )
        NoteCard("À faire : photo et annonces vocales (« Tu veux appeler… ? » et « … t'appelle ! »).")
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onClick = {
                val name = displayName.trim()
                val normalized = SipAddresses.normalize(withSipScheme(sip))
                val duplicate = normalized
                    ?.let { runCatching { AppGraph.contacts.findBySip(it) }.getOrNull() }
                    ?.takeIf { it.id != initial.id }
                problem = when {
                    name.isEmpty() -> "Le prénom est obligatoire."
                    normalized == null -> "Adresse SIP invalide. Exemple : sip:prenom123@sip.linphone.org"
                    duplicate != null -> "Cette adresse est déjà utilisée par ${duplicate.displayName}."
                    else -> null
                }
                if (problem == null && normalized != null) {
                    val addressChanged = isNew || normalized != initial.sipAddress
                    val updated = initial.copy(
                        displayName = name,
                        label = label.trim().ifEmpty { name.uppercase(Locale.FRANCE) },
                        sipAddress = normalized,
                        childCanCall = childCanCall,
                        canCallChild = canCallChild,
                        position = position,
                        // Nouvelle adresse = nouvel appareil a verifier en personne.
                        zrtpVerifiedOnce = if (addressChanged) false else initial.zrtpVerifiedOnce,
                    )
                    // Adresse deja connue du cache ZRTP (ou retiree avant) : un ancien appareil pourrait
                    // encore etre reconnu, il faut tout oublier avant de lui refaire confiance.
                    val mustForget = addressChanged &&
                        runCatching { linphoneEngine()?.mustForgetBeforeTrusting(normalized) }.getOrDefault(true) == true
                    val proceed: () -> Unit = { if (mustForget) askForget = updated else save(updated, false) }
                    val widening = Governance.isWideningContactChange(if (isNew) null else initial, updated)
                    if (widening) {
                        requireApproval(if (isNew) "nouveau contact ${updated.displayName}" else "modification de ${updated.displayName}", proceed)
                    } else {
                        proceed()
                    }
                }
            }) { Text("Enregistrer") }
            OutlinedButton(onClick = onDone) { Text("Annuler") }
        }
    }
}

private fun withSipScheme(raw: String): String {
    val t = raw.trim()
    val hasScheme = t.startsWith("sip:", ignoreCase = true) || t.startsWith("sips:", ignoreCase = true)
    return if (hasScheme || t.contains('<')) t else "sip:$t"
}

private fun contactDetails(c: Contact): String =
    "nom=${c.displayName} mot=${c.label} adresse=${c.sipAddress} " +
        "enfant_appelle=${c.childCanCall} appelle_enfant=${c.canCallChild} position=${c.position + 1}"

private fun rightsLabel(c: Contact): String =
    listOfNotNull(
        if (c.childCanCall) "l'enfant peut l'appeler" else null,
        if (c.canCallChild) "peut appeler l'enfant" else null,
    ).joinToString(" · ").ifEmpty { "aucun droit d'appel" }

// ---------------------------------------------------------------------------
// Verification ZRTP en face a face
// ---------------------------------------------------------------------------

@Composable
private fun VerifySection(actor: String, requireApproval: RequireApproval) {
    val contacts by AppGraph.contacts.contacts.collectAsStateWithLifecycle()
    val state by AppGraph.callEngine.state.collectAsStateWithLifecycle()
    var target by remember { mutableStateOf<Contact?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var askForgetAll by remember { mutableStateOf(false) }
    // Repli manuel vers le code complet, si le choix en deux moities pose probleme sur l'appareil.
    var forceFullCode by remember { mutableStateOf(false) }
    // Code complet (ancien affichage) et code en deux moities (applis Linphone actuelles).
    val token by produceState<String?>(initialValue = null) {
        while (true) {
            value = runCatching { AppGraph.callEngine.currentAuthToken() }.getOrNull()
            delay(500)
        }
    }
    val split by produceState<LinphoneEngine.SplitSas?>(initialValue = null) {
        while (true) {
            value = runCatching { linphoneEngine()?.splitAuthTokens() }.getOrNull()
            delay(500)
        }
    }
    val s = state
    val active = s.isActiveCall()
    val callContact = s.contactOrNull() ?: target

    /** Reads back what the engine decided (it refuses a mark when ZRTP is not established). */
    val report = { c: Contact? ->
        val verified = c?.let { runCatching { AppGraph.contacts.findById(it.id) }.getOrNull()?.zrtpVerifiedOnce } == true
        adminLog(actor, if (verified) "zrtp_verified" else "zrtp_rejected", c?.let { contactDetails(it) }.orEmpty())
        result = if (verified) {
            "Appareil de ${c?.displayName ?: "ce contact"} marqué comme vérifié."
        } else {
            "Appareil non reconnu : l'appel est coupé. Recommencez la vérification si besoin."
        }
    }
    // Les appels du moteur ci-dessous s'executent tout de suite (fil principal) : le contact est a jour.
    val mark = { verified: Boolean ->
        runCatching { AppGraph.callEngine.markCurrentCallVerified(verified) }
            .onFailure { Log.e(TAG, "markCurrentCallVerified failed", it) }
        if (!verified) runCatching { AppGraph.callEngine.hangUp() }
        report(callContact)
    }
    val pick = { choice: String? ->
        runCatching { linphoneEngine()?.selectRemoteAuthToken(choice) }
            .onFailure { Log.e(TAG, "selectRemoteAuthToken failed", it) }
        report(callContact)
    }

    if (askForgetAll) {
        AlertDialog(
            onDismissRequest = { askForgetAll = false },
            title = { Text("Oublier tous les appareils vérifiés ?") },
            text = {
                Text(
                    "À faire si le téléphone d'un contact a été perdu ou volé, ou s'il change de téléphone. " +
                        "Plus aucun contact ne pourra appeler tant qu'il n'aura pas été revérifié en personne.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askForgetAll = false
                    val ok = runCatching { linphoneEngine()?.forgetVerifiedDevices() }.getOrNull() == true
                    adminLog(actor, "appareils_verifies_oublies", "demande du parent (cache effacé : $ok)")
                    result = if (ok) {
                        "Tous les appareils ont été oubliés. Revérifiez chaque contact en personne."
                    } else {
                        "Échec : le cache ZRTP n'a pas pu être effacé. Les contacts sont marqués non vérifiés."
                    }
                }) { Text("Tout oublier") }
            },
            dismissButton = { TextButton(onClick = { askForgetAll = false }) { Text("Annuler") } },
        )
    }

    SectionColumn {
        Text(
            "Les deux personnes doivent être face à face : le contact est à côté de vous avec son téléphone.",
            fontSize = 18.sp,
        )
        result?.let { Text(it, fontWeight = FontWeight.SemiBold) }
        if (!active) {
            if (s is CallUiState.Ended) Text("Dernier appel : ${outcomeLabel(s.outcome)}")
            Text("Choisissez le contact à vérifier :", style = MaterialTheme.typography.titleMedium)
            if (contacts.isEmpty()) Text("Aucun contact.")
            contacts.sortedBy { it.position }.forEach { c ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${c.label} · ${c.displayName}", style = MaterialTheme.typography.titleMedium)
                        Text(c.sipAddress, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (c.zrtpVerifiedOnce) "Déjà vérifié une fois" else "Jamais vérifié")
                    }
                    Button(onClick = {
                        requireApproval("vérification de l'appareil de ${c.displayName}") {
                            target = c
                            result = null
                            adminLog(actor, "verification_call", contactDetails(c))
                            runCatching { AppGraph.callEngine.placeVerificationCall(c) }
                                .onFailure { Log.e(TAG, "placeVerificationCall failed", it) }
                        }
                    }) { Text("Appeler pour vérifier") }
                }
            }
            HorizontalDivider()
            NoteCard(
                "Téléphone d'un contact perdu, volé ou remplacé ? Un ancien téléphone reste reconnu tant " +
                    "que les appareils vérifiés ne sont pas oubliés.",
                warning = true,
            )
            OutlinedButton(onClick = { askForgetAll = true }) { Text("Oublier tous les appareils vérifiés") }
        } else {
            Text(
                "Appel de vérification avec ${callContact?.displayName ?: "?"} : ${callStateLabel(s)}",
                style = MaterialTheme.typography.titleMedium,
            )
            val sp = split.takeUnless { forceFullCode }
            val t = token
            if (sp != null) {
                // Applis Linphone actuelles : chacun dit sa moitie et choisit celle de l'autre.
                Text("1. Dites ce code au contact :", fontSize = 20.sp)
                Text(
                    sp.local.uppercase(Locale.ROOT).toList().joinToString(" "),
                    fontSize = 110.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
                Text("2. Touchez le code que le contact vous lit sur son téléphone :", fontSize = 20.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    sp.remoteChoices.forEach { choice ->
                        OutlinedButton(onClick = { pick(choice) }) {
                            Text(
                                choice.uppercase(Locale.ROOT),
                                fontSize = 44.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Button(
                        onClick = { pick(null) },
                        colors = ButtonDefaults.buttonColors(containerColor = KidColors.Red),
                    ) { Text("Aucun de ces codes", fontSize = 20.sp) }
                    OutlinedButton(onClick = { runCatching { AppGraph.callEngine.hangUp() } }) {
                        Text("Raccrocher", fontSize = 20.sp)
                    }
                }
                TextButton(onClick = { forceFullCode = true }) {
                    Text("Le téléphone du contact affiche un code de 4 caractères")
                }
            } else {
                // Repli : code complet, a comparer avec celui affiche sur le telephone du contact.
                Text("Lisez chacun à voix haute le code affiché sur votre écran :", fontSize = 18.sp)
                Text(
                    text = t?.uppercase(Locale.ROOT)?.toList()?.joinToString(" ") ?: "Code en attente…",
                    fontSize = if (t != null) 120.sp else 28.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Button(
                        onClick = { mark(true) },
                        enabled = t != null,
                        colors = ButtonDefaults.buttonColors(containerColor = KidColors.Green),
                    ) { Text("Codes identiques", fontSize = 20.sp) }
                    Button(
                        onClick = { mark(false) },
                        enabled = t != null,
                        colors = ButtonDefaults.buttonColors(containerColor = KidColors.Red),
                    ) { Text("Codes différents", fontSize = 20.sp) }
                    OutlinedButton(onClick = { runCatching { AppGraph.callEngine.hangUp() } }) {
                        Text("Raccrocher", fontSize = 20.sp)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Horaires et limites
// ---------------------------------------------------------------------------

@Composable
private fun HoursSection(actor: String, requireApproval: RequireApproval) {
    val initial = remember { AppGraph.settings.settings.value }
    val firstWindow = initial.callWindows[1]?.firstOrNull() ?: DailyWindow(8 * 60, 19 * 60 + 30)
    var start by remember { mutableIntStateOf(firstWindow.startMinute) }
    var end by remember { mutableIntStateOf(firstWindow.endMinute) }
    var maxMinutes by remember { mutableIntStateOf(initial.maxCallMinutes) }
    var attempts by remember { mutableIntStateOf(initial.maxAttemptsPer10Min) }
    var saved by remember { mutableStateOf(false) }
    val uniform = remember { (1..7).all { initial.callWindows[it] == initial.callWindows[1] } && initial.callWindows[1]?.size == 1 }

    SectionColumn {
        Text("Une seule plage d'appel, appliquée à tous les jours. En dehors, rien ne sonne et les photos sont grisées.")
        if (!uniform) NoteCard("Les horaires actuels diffèrent selon les jours : ils seront remplacés par cette plage unique.")
        Stepper(
            label = "Début des appels",
            value = formatMinuteOfDay(start),
            onMinus = { start = (start - 15).coerceAtLeast(0); saved = false },
            onPlus = { start = (start + 15).coerceAtMost(end - 15); saved = false },
        )
        Stepper(
            label = "Fin des appels",
            value = formatMinuteOfDay(end),
            onMinus = { end = (end - 15).coerceAtLeast(start + 15); saved = false },
            onPlus = { end = (end + 15).coerceAtMost(24 * 60); saved = false },
        )
        Stepper(
            label = "Durée maximale d'un appel",
            value = "$maxMinutes min",
            onMinus = { maxMinutes = (maxMinutes - 5).coerceAtLeast(5); saved = false },
            onPlus = { maxMinutes = (maxMinutes + 5).coerceAtMost(120); saved = false },
        )
        Stepper(
            label = "Tentatives vers un même contact en 10 minutes",
            value = "$attempts",
            onMinus = { attempts = (attempts - 1).coerceAtLeast(1); saved = false },
            onPlus = { attempts = (attempts + 1).coerceAtMost(10); saved = false },
        )
        Button(onClick = {
            val window = DailyWindow(start, end)
            val transform = { it: Settings ->
                it.copy(
                    callWindows = (1..7).associateWith { listOf(window) },
                    maxCallMinutes = maxMinutes,
                    maxAttemptsPer10Min = attempts,
                )
            }
            val doSave: () -> Unit = {
                val ok = runCatching { AppGraph.settings.update(transform) }.isSuccess
                if (ok) {
                    adminLog(
                        actor,
                        "hours_updated",
                        "plage=${formatMinuteOfDay(start)}-${formatMinuteOfDay(end)} duree_max=${maxMinutes}min tentatives=$attempts",
                    )
                }
                saved = ok
            }
            val current = AppGraph.settings.settings.value
            if (Governance.isWideningSettingsChange(current, transform(current))) {
                requireApproval("horaires ou limites plus larges", doSave)
            } else {
                doSave()
            }
        }) { Text("Enregistrer") }
        if (saved) Text("Enregistré.", fontWeight = FontWeight.SemiBold)
    }
}

// ---------------------------------------------------------------------------
// Pause
// ---------------------------------------------------------------------------

@Composable
private fun PauseSection(actor: String) {
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(5_000)
            value = System.currentTimeMillis()
        }
    }
    val pausedUntil = settings.pauseUntilEpochMs
    val paused = pausedUntil > now

    val setPause = { until: Long ->
        runCatching { AppGraph.settings.update { it.copy(pauseUntilEpochMs = until) } }
            .onFailure { Log.e(TAG, "Cannot update pause", it) }
        if (until == 0L) adminLog(actor, "pause_lifted") else adminLog(actor, "pause_set", "jusqu'au ${formatDateTime(until)}")
    }
    val inMinutes = { minutes: Int -> System.currentTimeMillis() + minutes * 60_000L }

    SectionColumn {
        Text(
            if (paused) "Appels en pause jusqu'au ${formatDateTime(pausedUntil)}." else "Pas de pause en cours.",
            style = MaterialTheme.typography.titleMedium,
        )
        Text("Pendant la pause, rien ne sonne et les photos sont grisées.")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { setPause(inMinutes(30)) }) { Text("30 minutes") }
            Button(onClick = { setPause(inMinutes(60)) }) { Text("1 heure") }
            Button(onClick = { setPause(inMinutes(120)) }) { Text("2 heures") }
            Button(onClick = { setPause(nextSevenAm(System.currentTimeMillis())) }) { Text("Jusqu'à demain 7 h") }
        }
        OutlinedButton(onClick = { setPause(0L) }, enabled = paused) { Text("Lever la pause") }
    }
}

/** Next 7:00 local time (today if it is not 7:00 yet, otherwise tomorrow). */
internal fun nextSevenAm(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    var target = now.toLocalDate().atTime(7, 0).atZone(zone)
    if (!target.isAfter(now)) target = target.plusDays(1)
    return target.toInstant().toEpochMilli()
}

// ---------------------------------------------------------------------------
// Affichage des mots
// ---------------------------------------------------------------------------

@Composable
private fun TextModeSection(actor: String) {
    val settings by AppGraph.settings.settings.collectAsStateWithLifecycle()
    val select = { mode: TextMode ->
        if (mode != settings.textMode) {
            runCatching { AppGraph.settings.update { it.copy(textMode = mode) } }
            adminLog(actor, "text_mode", mode.name)
        }
    }
    SectionColumn {
        Text("Les mots accompagnent les photos pour aider à apprendre à lire. Ils ne portent jamais seuls une information.")
        for (mode in TextMode.entries) {
            Row(
                Modifier.fillMaxWidth().clickable { select(mode) }.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = settings.textMode == mode, onClick = { select(mode) })
                Text(textModeLabel(mode), fontSize = 22.sp, modifier = Modifier.width(220.dp))
                Text(
                    displayWord("MAMIE", mode) ?: "(pas de mot)",
                    fontSize = 30.sp,
                    fontFamily = WordFont,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

private fun textModeLabel(mode: TextMode) = when (mode) {
    TextMode.UPPERCASE -> "MAJUSCULES"
    TextMode.LOWERCASE -> "minuscules"
    TextMode.NONE -> "aucun mot"
}

// ---------------------------------------------------------------------------
// Codes parents
// ---------------------------------------------------------------------------

/**
 * Each parent changes only their own code. Parent A may create parent B's code once (B types it),
 * but never replace an existing one: otherwise one parent could act under the other's name.
 */
@Composable
private fun PinsSection(slot: AdminSlot, onDone: () -> Unit) {
    val actor = slot.name
    val scope = rememberCoroutineScope()
    val manager = AppGraph.pins as? Pbkdf2PinManager
    val other = Governance.otherSlot(slot)
    var target by remember { mutableStateOf<AdminSlot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val otherHasPin = remember(done) { runCatching { manager?.hasPin(other) }.getOrNull() ?: true }

    val t = target
    when {
        done != null -> SectionColumn {
            Text(done.orEmpty(), style = MaterialTheme.typography.titleMedium)
            Button(onClick = onDone) { Text("Retour au menu") }
        }
        t == null -> SectionColumn {
            Text("Connecté : ${slotLabel(slot)}.", style = MaterialTheme.typography.titleMedium)
            Button(onClick = { target = slot; failure = null }) { Text("Changer mon code") }
            if (Governance.maySetPin(slot, other, otherHasPin) && slot != other) {
                Text("Le ${slotLabel(other).lowercase(Locale.FRANCE)} n'a pas encore de code : il le choisit et le tape lui-même.")
                OutlinedButton(onClick = { target = other; failure = null }) {
                    Text("Créer le code du ${slotLabel(other).lowercase(Locale.FRANCE)}")
                }
            } else {
                NoteCard(
                    "Le ${slotLabel(other).lowercase(Locale.FRANCE)} change son code lui-même, en entrant dans le " +
                        "mode administrateur avec son propre code. Un code oublié se réinitialise par ADB.",
                )
            }
        }
        else -> Column(Modifier.fillMaxSize()) {
            Text(if (t == slot) "Votre nouveau code (6 à 12 chiffres)." else "Code personnel du ${slotLabel(t).lowercase(Locale.FRANCE)} (6 à 12 chiffres).")
            Box(Modifier.weight(1f).fillMaxWidth()) {
                PinCreateFlow(
                    title = "Code du ${slotLabel(t).lowercase(Locale.FRANCE)}",
                    busy = busy,
                    externalError = failure,
                    cancelLabel = "Annuler",
                    onCancel = { target = null },
                    onCreated = { pin ->
                        busy = true
                        scope.launch {
                            val ok = withContext(Dispatchers.Default) {
                                runCatching {
                                    // Reverifie juste avant d'ecrire : jamais remplacer le code existant de l'autre parent.
                                    val targetHasPin = manager?.hasPin(t) ?: true
                                    check(Governance.maySetPin(slot, t, targetHasPin)) { "not allowed" }
                                    AppGraph.pins.setPin(t, pin)
                                }.onFailure { Log.e(TAG, "setPin($t) failed", it) }.isSuccess
                            }
                            busy = false
                            if (ok) {
                                adminLog(actor, if (t == slot) "pin_changed" else "pin_${t.name.lowercase(Locale.ROOT)}_created")
                                done = "Le code du ${slotLabel(t).lowercase(Locale.FRANCE)} est enregistré."
                            } else {
                                failure = "Impossible d'enregistrer le code."
                            }
                        }
                    },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Etat de la tablette
// ---------------------------------------------------------------------------

@Composable
private fun StatusSection(activity: Activity, actor: String) {
    val registration by AppGraph.callEngine.registration.collectAsStateWithLifecycle()
    var report by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var deviceOwner by remember { mutableStateOf(false) }
    var batteryExempt by remember { mutableStateOf(false) }
    var hardening by remember { mutableStateOf<List<String>>(emptyList()) }
    var policyErrors by remember { mutableStateOf<List<String>>(emptyList()) }
    val refresh = {
        report = runCatching { AppGraph.kiosk.integrityReport() }.getOrDefault(emptyMap())
        deviceOwner = runCatching { AppGraph.kiosk.isDeviceOwner() }.getOrDefault(false)
        batteryExempt = runCatching { BatteryOptimization.isIgnoring(activity) }.getOrDefault(false)
        hardening = (AppGraph.callEngine as? LinphoneEngine)?.hardeningViolations.orEmpty()
        policyErrors = (AppGraph.kiosk as? DevicePolicyKiosk)?.lastErrors.orEmpty()
    }
    // Actualise aussi au retour des Reglages (exemption de batterie).
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }

    SectionColumn {
        Text("Version ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        StatusLine(
            "Gestionnaire de l'appareil",
            if (deviceOwner) "oui" else "non (développement : verrous non appliqués)",
            deviceOwner,
        )
        StatusLine("Connexion SIP", registrationLabel(registration), registration == RegistrationState.OK)
        StatusLine(
            "Réglages Linphone imposés",
            if (hardening.isEmpty()) "OK" else "NON : connexion refusée",
            hardening.isEmpty(),
        )
        hardening.forEach { Text("• $it", color = MaterialTheme.colorScheme.error) }
        StatusLine("Exemption d'optimisation de batterie", if (batteryExempt) "oui" else "non", batteryExempt)
        if (!batteryExempt) {
            OutlinedButton(onClick = {
                adminLog(actor, "battery_exemption_requested")
                openSettingsScreen(activity, BatteryOptimization.requestIntent(activity))
            }) { Text("Demander l'exemption") }
        }
        HorizontalDivider()
        Text("Contrôles du gestionnaire", style = MaterialTheme.typography.titleMedium)
        if (report.isEmpty()) Text("Aucun contrôle disponible.")
        // Ordre voulu par le module admin (rapport ordonne).
        report.entries.forEach { (key, ok) ->
            StatusLine(key, if (ok) "OK" else "NON", ok)
        }
        if (policyErrors.isNotEmpty()) {
            Text("Erreurs de la dernière application des règles", style = MaterialTheme.typography.titleSmall)
            policyErrors.forEach { Text("• $it", color = MaterialTheme.colorScheme.error) }
        }
        val kiosk = AppGraph.kiosk as? DevicePolicyKiosk
        val roleRequest = remember(report) { runCatching { kiosk?.callScreeningRoleRequest() }.getOrNull() }
        if (kiosk != null && kiosk.hasVoiceTelephony() && roleRequest != null) {
            OutlinedButton(onClick = {
                adminLog(actor, "call_screening_requested")
                try {
                    @Suppress("DEPRECATION")
                    activity.startActivityForResult(roleRequest, REQUEST_CALL_SCREENING)
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot request the call screening role", e)
                }
            }) { Text("Refuser les appels téléphoniques entrants") }
        }
        OutlinedButton(onClick = refresh) { Text("Actualiser") }
    }
}

/** Opens an Android Settings screen. In lock task mode it must go through the maintenance mode. */
private fun openSettingsScreen(activity: Activity, intent: Intent) {
    val kiosk = AppGraph.kiosk
    if (kiosk is DevicePolicyKiosk) {
        kiosk.enterMaintenance(activity, intent)
    } else {
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open settings screen", e)
        }
    }
}

// ---------------------------------------------------------------------------
// Journaux
// ---------------------------------------------------------------------------

@Composable
private fun LogsSection() {
    val calls = remember {
        runCatching { AppGraph.callLog.recent(50) }.getOrDefault(emptyList()).sortedByDescending { it.atEpochMs }
    }
    val admin = remember {
        runCatching { AppGraph.adminLog.entries() }.getOrDefault(emptyList())
            .sortedByDescending { it.atEpochMs }
            .take(100)
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Text("Derniers appels", style = MaterialTheme.typography.titleMedium) }
        if (calls.isEmpty()) item { Text("Aucun appel.") }
        items(calls) { e -> Text(callLogLine(e)) }
        item {
            Spacer(Modifier.height(16.dp))
            Text("Journal d'administration", style = MaterialTheme.typography.titleMedium)
        }
        if (admin.isEmpty()) item { Text("Aucune entrée.") }
        items(admin) { e -> Text(adminLogLine(e)) }
    }
}

private val shortDate = DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.FRANCE)
private val longDate = DateTimeFormatter.ofPattern("EEEE d MMMM 'à' HH:mm", Locale.FRANCE)

private fun formatShort(ms: Long): String = shortDate.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
private fun formatDateTime(ms: Long): String = longDate.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

internal fun formatMinuteOfDay(minute: Int): String =
    String.format(Locale.FRANCE, "%02d:%02d", minute / 60, minute % 60)

private fun callLogLine(e: CallLogEntry): String {
    val who = e.contactId?.let { id -> runCatching { AppGraph.contacts.findById(id) }.getOrNull()?.displayName }
        ?: e.sipAddress
    val direction = when (e.direction) {
        CallDirection.CHILD_TO_CONTACT -> "sortant"
        CallDirection.CONTACT_TO_CHILD -> "entrant"
    }
    val duration = if (e.durationSeconds > 0) " · ${e.durationSeconds / 60} min ${e.durationSeconds % 60} s" else ""
    return "${formatShort(e.atEpochMs)} · $direction · $who · ${outcomeLabel(e.outcome)}$duration"
}

private fun adminLogLine(e: AdminLogEntry): String {
    val details = if (e.details.isNotBlank()) " · ${e.details}" else ""
    return "${formatShort(e.atEpochMs)} · ${e.actor} · ${e.action}$details"
}

// ---------------------------------------------------------------------------
// Maintenance
// ---------------------------------------------------------------------------

@Composable
private fun MaintenanceSection(activity: Activity, actor: String) {
    SectionColumn {
        NoteCard(
            "Attention : le mode maintenance sort la tablette du mode verrouillé et rend les Réglages " +
                "d'Android accessibles. Ne laissez jamais la tablette sans surveillance dans ce mode. " +
                "Revenir dans l'application reverrouille la tablette ; retour automatique après 10 minutes.",
            warning = true,
        )
        Button(onClick = {
            adminLog(actor, "maintenance_enter")
            runCatching { AppGraph.kiosk.enterMaintenance(activity) }
                .onFailure { Log.e(TAG, "enterMaintenance failed", it) }
        }) { Text("Passer en maintenance (Réglages Android)") }
        val kiosk = AppGraph.kiosk
        if (kiosk is DevicePolicyKiosk && !BuildConfig.DEBUG) {
            OutlinedButton(onClick = {
                adminLog(actor, "maintenance_enter", "avec données USB (ADB)")
                runCatching { kiosk.enterMaintenance(activity, Intent(AndroidSettings.ACTION_SETTINGS), allowUsbDebugging = true) }
                    .onFailure { Log.e(TAG, "enterMaintenance(USB) failed", it) }
            }) { Text("Maintenance avec câble USB (dépannage ADB)") }
        }
        OutlinedButton(onClick = {
            adminLog(actor, "maintenance_wifi")
            openSettingsScreen(activity, Intent(AndroidSettings.ACTION_WIFI_SETTINGS))
        }) { Text("Ajouter un réseau Wi-Fi") }
        OutlinedButton(onClick = {
            adminLog(actor, "privacy_dashboard")
            openSettingsScreen(activity, Intent(AndroidSettings.ACTION_PRIVACY_SETTINGS))
        }) { Text("Tableau de bord de confidentialité") }
        HorizontalDivider()
        Button(onClick = {
            adminLog(actor, "maintenance_exit")
            runCatching { AppGraph.kiosk.exitMaintenance(activity) }
                .onFailure { Log.e(TAG, "exitMaintenance failed", it) }
        }) { Text("Revenir au kiosque") }
    }
}

// ---------------------------------------------------------------------------
// Extinction (securite 3.1)
// ---------------------------------------------------------------------------

@Composable
private fun PowerSection(actor: String) {
    var message by remember { mutableStateOf<String?>(null) }
    SectionColumn {
        Text(
            "En mode verrouillé, le menu marche/arrêt est masqué. Ce bouton le rend disponible pendant " +
                "2 minutes : maintenez ensuite le bouton marche/arrêt de la tablette et touchez « Éteindre ».",
            fontSize = 18.sp,
        )
        Button(onClick = {
            val kiosk = AppGraph.kiosk as? DevicePolicyKiosk
            val ok = runCatching { kiosk?.allowPowerMenuTemporarily() }.getOrNull() == true
            adminLog(actor, "power_menu_enabled", if (ok) "2 minutes" else "non disponible")
            message = if (ok) {
                "Menu marche/arrêt disponible pendant 2 minutes."
            } else {
                "Le menu marche/arrêt est déjà disponible (tablette non verrouillée)."
            }
        }) { Text("Afficher le menu marche/arrêt") }
        message?.let { Text(it, fontWeight = FontWeight.SemiBold) }
    }
}

// ---------------------------------------------------------------------------
// Small building blocks
// ---------------------------------------------------------------------------

@Composable
private fun SectionColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
private fun AdminTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    password: Boolean = false,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = {
            UserActivity.touch()
            onValueChange(it)
        },
        label = { Text(label) },
        placeholder = if (placeholder != null) ({ Text(placeholder) }) else null,
        singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType),
        modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
    )
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, fontSize = 20.sp, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = onMinus) { Text("−", fontSize = 26.sp) }
        Text(
            value,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(130.dp),
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = onPlus) { Text("+", fontSize = 26.sp) }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 20.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = {
            UserActivity.touch()
            onChange(it)
        })
    }
}

@Composable
private fun StatusLine(label: String, value: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 18.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (ok) Color(0xFF1B7F3B) else MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun NoteCard(text: String, warning: Boolean = false) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (warning) Color(0xFFFFE4D6) else Color(0xFFFFF4CC),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, modifier = Modifier.padding(16.dp))
    }
}

// ---------------------------------------------------------------------------
// Labels
// ---------------------------------------------------------------------------

private fun CallUiState.isActiveCall(): Boolean =
    this is CallUiState.Outgoing || this is CallUiState.Incoming ||
        this is CallUiState.Verifying || this is CallUiState.InCall

private fun CallUiState.contactOrNull(): Contact? = when (this) {
    is CallUiState.Outgoing -> contact
    is CallUiState.Incoming -> contact
    is CallUiState.Verifying -> contact
    is CallUiState.InCall -> contact
    is CallUiState.Ended -> contact
    CallUiState.Idle -> null
}

private fun callStateLabel(s: CallUiState): String = when (s) {
    is CallUiState.Outgoing -> "ça sonne chez le contact…"
    is CallUiState.Incoming -> "appel entrant"
    is CallUiState.Verifying -> "établissement du chiffrement…"
    is CallUiState.InCall -> "en communication"
    is CallUiState.Ended -> "terminé"
    CallUiState.Idle -> "aucun appel"
}

private fun registrationLabel(state: RegistrationState): String = when (state) {
    RegistrationState.NONE -> "non connectée"
    RegistrationState.IN_PROGRESS -> "connexion en cours…"
    RegistrationState.OK -> "connectée"
    RegistrationState.FAILED -> "échec de connexion"
}

private fun outcomeLabel(outcome: CallOutcome): String = when (outcome) {
    CallOutcome.COMPLETED -> "terminé"
    CallOutcome.NO_ANSWER -> "sans réponse"
    CallOutcome.DECLINED -> "refusé"
    CallOutcome.BUSY -> "occupé"
    CallOutcome.NOT_VERIFIED -> "appareil non vérifié"
    CallOutcome.NETWORK_ERROR -> "erreur réseau"
    CallOutcome.DENIED_BY_RULES -> "bloqué par les règles"
    CallOutcome.CANCELLED -> "annulé"
}
