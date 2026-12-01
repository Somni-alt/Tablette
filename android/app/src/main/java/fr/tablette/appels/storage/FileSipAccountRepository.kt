package fr.tablette.appels.storage

import fr.tablette.appels.core.SipAccountConfig
import fr.tablette.appels.core.SipAccountRepository
import java.io.File
import kotlinx.serialization.builtins.nullable

/**
 * The tablet's own SIP account, stored in "sip_account.json" in app-private storage
 * (readable only by this app; Android also encrypts user data at rest).
 *
 * TODO: encrypt the file with an Android Keystore key (AES-GCM, non-exportable key)
 *  so that the password is not in clear text inside the app sandbox.
 *
 * Never log the config: SipAccountConfig.toString() contains the password.
 */
class FileSipAccountRepository(dir: File) : SipAccountRepository {

    private val store = JsonFileStore(File(dir, FILE_NAME), SipAccountConfig.serializer().nullable) { null }

    override fun load(): SipAccountConfig? = store.load()

    /** @throws IllegalArgumentException if a field is blank. */
    override fun save(config: SipAccountConfig) {
        require(config.username.isNotBlank()) { "username must not be blank" }
        require(config.password.isNotEmpty()) { "password must not be empty" }
        require(config.domain.isNotBlank()) { "domain must not be blank" }
        store.save(config)
    }

    private companion object {
        const val FILE_NAME = "sip_account.json"
    }
}
