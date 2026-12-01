package fr.tablette.appels.core

/**
 * Assemblage des modules (localisateur de services minimal, sans framework d'injection).
 * Initialise une seule fois dans TabletteApp.onCreate().
 */
object AppGraph {
    lateinit var contacts: ContactRepository
    lateinit var settings: SettingsRepository
    lateinit var sipAccount: SipAccountRepository
    lateinit var callLog: CallLogRepository
    lateinit var adminLog: AdminLog
    lateinit var pins: PinManager
    lateinit var rules: RulesEngine
    lateinit var mediaGuard: MediaGuard
    lateinit var kiosk: KioskController
    lateinit var callEngine: CallEngine
    lateinit var prompts: PromptPlayer

    val isInitialized: Boolean get() = ::callEngine.isInitialized
}
