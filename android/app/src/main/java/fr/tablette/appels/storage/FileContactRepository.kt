package fr.tablette.appels.storage

import android.util.Log
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.ContactRepository
import fr.tablette.appels.core.PhoneNumbers
import java.io.File
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Approved contacts, stored in "contacts.json".
 *
 * - Every stored phoneNumber is already normalised (PhoneNumbers.normalize, E.164), so the
 *   whitelist lookup is a plain string comparison.
 * - Two contacts never share a phone number, nor a display name (compared without case and extra
 *   spaces): Signal shows the address book name, and the call module may have to recognise a
 *   caller by this name alone.
 * - Old files from the Linphone version (sipAddress, no phoneNumber): those contacts are dropped
 *   on load (only their count is logged). The file is rewritten at the next change.
 *
 * Never logs names or phone numbers.
 */
class FileContactRepository(dir: File) : ContactRepository {

    private val store = JsonFileStore(
        file = File(dir, FILE_NAME),
        serializer = TolerantListSerializer(Contact.serializer()) { n ->
            Log.w(TAG, "Dropped $n unreadable contact(s) (old format or no phone number)")
        },
    ) { emptyList() }
    private val lock = Any()
    private val _contacts = MutableStateFlow(sanitize(store.load()))

    override val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    override fun findByPhone(phoneNumber: String): Contact? {
        val normalized = PhoneNumbers.normalize(phoneNumber) ?: return null
        return _contacts.value.firstOrNull { it.phoneNumber == normalized }
    }

    override fun findByDisplayName(name: String): Contact? {
        val key = nameKey(name)
        if (key.isEmpty()) return null
        return _contacts.value.firstOrNull { nameKey(it.displayName) == key }
    }

    override fun findById(id: String): Contact? = _contacts.value.firstOrNull { it.id == id }

    /**
     * Adds or replaces the contact with the same id. The phone number is stored normalised and the
     * display name trimmed (inner runs of spaces collapsed).
     * @throws IllegalArgumentException if the id or the display name is blank, the phone number is
     *   invalid, or another contact already uses this phone number or this display name.
     * @throws java.io.IOException if the file cannot be written (nothing is changed then).
     */
    override fun upsert(contact: Contact) {
        require(contact.id.isNotBlank()) { "Contact id must not be blank" }
        val phone = requireNotNull(PhoneNumbers.normalize(contact.phoneNumber)) { "Invalid phone number" }
        val name = cleanName(contact.displayName)
        require(name.isNotEmpty()) { "Display name must not be blank" }
        val clean = contact.copy(displayName = name, phoneNumber = phone)
        synchronized(lock) {
            val others = _contacts.value.filterNot { it.id == clean.id }
            require(others.none { it.phoneNumber == phone }) { "Phone number already used by another contact" }
            require(others.none { nameKey(it.displayName) == nameKey(name) }) {
                "Display name already used by another contact"
            }
            val next = sorted(others + clean)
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

    /**
     * Re-normalises what was read from disk and drops entries that are no longer valid:
     * blank id or name, invalid phone number, or an id, number or name already seen (the first
     * one is kept). Fails closed: a dropped contact can no longer call nor be called.
     */
    private fun sanitize(loaded: List<Contact>): List<Contact> {
        val seenIds = HashSet<String>()
        val seenPhones = HashSet<String>()
        val seenNames = HashSet<String>()
        val result = ArrayList<Contact>(loaded.size)
        var dropped = 0
        for (c in loaded) {
            val phone = PhoneNumbers.normalize(c.phoneNumber)
            val name = cleanName(c.displayName)
            if (c.id.isBlank() || phone == null || name.isEmpty() ||
                c.id in seenIds || phone in seenPhones || nameKey(name) in seenNames
            ) {
                dropped++
                continue
            }
            seenIds += c.id
            seenPhones += phone
            seenNames += nameKey(name)
            result += c.copy(displayName = name, phoneNumber = phone)
        }
        if (dropped > 0) Log.w(TAG, "Dropped $dropped invalid or duplicate contact(s)")
        return sorted(result)
    }

    private fun sorted(list: List<Contact>): List<Contact> =
        list.sortedWith(compareBy<Contact>({ it.position }, { it.id }))

    private companion object {
        const val TAG = "FileContactRepository"
        const val FILE_NAME = "contacts.json"
        val SPACES = Regex("\\s+")

        /** Name as stored: trimmed, inner runs of spaces collapsed to one space. */
        fun cleanName(name: String): String = name.trim().replace(SPACES, " ")

        /** Comparison key of a display name: case and extra spaces ignored. */
        fun nameKey(name: String): String = cleanName(name).lowercase(Locale.ROOT)
    }
}
