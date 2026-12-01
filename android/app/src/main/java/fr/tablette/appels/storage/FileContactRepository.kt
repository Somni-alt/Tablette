package fr.tablette.appels.storage

import android.util.Log
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.ContactRepository
import fr.tablette.appels.core.SipAddresses
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer

/**
 * Approved contacts, stored in "contacts.json".
 *
 * Every stored sipAddress is already normalised (SipAddresses.normalize), so the
 * whitelist lookup is a plain string comparison. Two contacts can never share an address.
 */
class FileContactRepository(dir: File) : ContactRepository {

    private val store = JsonFileStore(File(dir, FILE_NAME), ListSerializer(Contact.serializer())) { emptyList() }
    private val lock = Any()
    private val _contacts = MutableStateFlow(sanitize(store.load()))

    override val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    override fun findBySip(sipAddress: String): Contact? {
        val normalized = SipAddresses.normalize(sipAddress) ?: return null
        return _contacts.value.firstOrNull { it.sipAddress == normalized }
    }

    override fun findById(id: String): Contact? = _contacts.value.firstOrNull { it.id == id }

    /**
     * Adds or replaces the contact with the same id.
     * @throws IllegalArgumentException if the id is blank, the SIP address is invalid,
     *   or another contact already uses this address.
     * @throws java.io.IOException if the file cannot be written (nothing is changed then).
     */
    override fun upsert(contact: Contact) {
        require(contact.id.isNotBlank()) { "Contact id must not be blank" }
        val normalized = requireNotNull(SipAddresses.normalize(contact.sipAddress)) { "Invalid SIP address" }
        val clean = contact.copy(sipAddress = normalized)
        synchronized(lock) {
            val current = _contacts.value
            require(current.none { it.id != clean.id && it.sipAddress == normalized }) {
                "SIP address already used by another contact"
            }
            val next = sorted(current.filterNot { it.id == clean.id } + clean)
            store.save(next)
            _contacts.value = next
        }
    }

    override fun remove(id: String) {
        synchronized(lock) {
            val current = _contacts.value
            val next = current.filterNot { it.id == id }
            if (next.size == current.size) return
            store.save(next)
            _contacts.value = next
        }
    }

    /** Re-normalises what was read from disk and drops entries that are no longer valid. */
    private fun sanitize(loaded: List<Contact>): List<Contact> {
        val seenIds = HashSet<String>()
        val seenAddresses = HashSet<String>()
        val result = ArrayList<Contact>(loaded.size)
        for (c in loaded) {
            val normalized = SipAddresses.normalize(c.sipAddress)
            if (c.id.isBlank() || normalized == null || !seenIds.add(c.id) || !seenAddresses.add(normalized)) {
                Log.w(TAG, "Dropping an invalid or duplicate contact entry")
                continue
            }
            result += c.copy(sipAddress = normalized)
        }
        return sorted(result)
    }

    private fun sorted(list: List<Contact>): List<Contact> =
        list.sortedWith(compareBy<Contact>({ it.position }, { it.id }))

    private companion object {
        const val TAG = "FileContactRepository"
        const val FILE_NAME = "contacts.json"
    }
}
