package fr.tablette.appels.call

import android.content.ContentProviderOperation
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.PhoneNumbers

/*
 * The approved contacts are written to the tablet's address book so that Signal finds them:
 * Signal rings only for system contacts, and creates its "video call" row (used by SignalLauncher)
 * only for contacts it discovered there.
 *
 * Our raw contacts have no account (local contacts) and are marked with
 * RawContacts.SOURCE_ID = "fr.tablette.appels:<Contact.id>". Only those are ever created, updated or
 * deleted: any other contact of the tablet is left untouched.
 */

/** A contact as it must appear in the address book. */
data class DesiredContact(val contactId: String, val displayName: String, val phoneNumber: String)

/** One of OUR raw contacts as read from the address book. */
data class ExistingRawContact(
    val rawContactId: Long,
    /** Contact.id taken from SOURCE_ID, or null if the marker is unreadable. */
    val contactId: String?,
    val displayName: String?,
    val phoneNumber: String?,
)

data class ContactsSyncPlan(
    val inserts: List<DesiredContact>,
    /** Raw contact id -> its new name and number. */
    val updates: List<Pair<Long, DesiredContact>>,
    val deletes: List<Long>,
) {
    val isEmpty: Boolean get() = inserts.isEmpty() && updates.isEmpty() && deletes.isEmpty()
}

/** Pure part of the synchronisation (unit-tested). */
object ContactsSyncDiff {

    const val SOURCE_ID_PREFIX = "fr.tablette.appels:"

    /**
     * Contacts to write: only those who may call or be called (a contact with no right stays
     * unknown to Signal, which then never rings for it), with a valid number. First id wins.
     */
    fun desired(contacts: List<Contact>): List<DesiredContact> =
        contacts.asSequence()
            .filter { it.canCallChild || it.childCanCall }
            .mapNotNull { c ->
                val phone = PhoneNumbers.normalize(c.phoneNumber) ?: return@mapNotNull null
                val name = c.displayName.trim().ifEmpty { c.label.trim() }
                if (name.isEmpty()) null else DesiredContact(c.id, name, phone)
            }
            .distinctBy { it.contactId }
            .toList()

    fun diff(desired: List<DesiredContact>, existing: List<ExistingRawContact>): ContactsSyncPlan {
        val wanted = desired.distinctBy { it.contactId }.associateBy { it.contactId }
        val kept = mutableSetOf<String>()
        val updates = mutableListOf<Pair<Long, DesiredContact>>()
        val deletes = mutableListOf<Long>()
        for (e in existing.sortedBy { it.rawContactId }) {
            val d = e.contactId?.let { wanted[it] }
            // Contact retire, marqueur illisible ou doublon : supprime.
            if (d == null || d.contactId in kept) {
                deletes += e.rawContactId
                continue
            }
            kept += d.contactId
            val sameName = e.displayName?.trim() == d.displayName
            val samePhone = PhoneNumbers.normalize(e.phoneNumber) == d.phoneNumber
            if (!sameName || !samePhone) updates += e.rawContactId to d
        }
        val inserts = wanted.values.filter { it.contactId !in kept }
        return ContactsSyncPlan(inserts, updates, deletes)
    }

    fun sourceIdFor(contactId: String): String = SOURCE_ID_PREFIX + contactId

    fun contactIdFrom(sourceId: String?): String? =
        sourceId?.takeIf { it.startsWith(SOURCE_ID_PREFIX) }?.removePrefix(SOURCE_ID_PREFIX)?.takeIf { it.isNotEmpty() }
}

/** Android part: reads our raw contacts and applies the plan in one batch. Needs READ/WRITE_CONTACTS. */
class SignalContactsSync(context: Context) {

    data class Result(val inserted: Int, val updated: Int, val deleted: Int)

    private val resolver = context.applicationContext.contentResolver

    /** Throws SecurityException without the contacts permissions. Call off the main thread. */
    fun sync(contacts: List<Contact>): Result {
        val plan = ContactsSyncDiff.diff(ContactsSyncDiff.desired(contacts), readOwnRawContacts())
        if (plan.isEmpty) return Result(0, 0, 0)

        val ops = ArrayList<ContentProviderOperation>()
        for (rawId in plan.deletes) {
            // Suppression immediate (pas seulement marquee) et seulement sur nos propres fiches.
            ops += ContentProviderOperation.newDelete(asSyncAdapter(RawContacts.CONTENT_URI))
                .withSelection(
                    "${RawContacts._ID} = ? AND ${RawContacts.SOURCE_ID} LIKE ?",
                    arrayOf(rawId.toString(), ContactsSyncDiff.SOURCE_ID_PREFIX + "%"),
                )
                .build()
        }
        for ((rawId, d) in plan.updates) {
            ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                .withSelection(
                    "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} IN (?, ?)",
                    arrayOf(rawId.toString(), StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE),
                )
                .build()
            ops += nameRow(d).withValue(Data.RAW_CONTACT_ID, rawId).build()
            ops += phoneRow(d).withValue(Data.RAW_CONTACT_ID, rawId).build()
        }
        for (d in plan.inserts) {
            val index = ops.size
            ops += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                .withValue(RawContacts.ACCOUNT_TYPE, null)
                .withValue(RawContacts.ACCOUNT_NAME, null)
                .withValue(RawContacts.SOURCE_ID, ContactsSyncDiff.sourceIdFor(d.contactId))
                .build()
            ops += nameRow(d).withValueBackReference(Data.RAW_CONTACT_ID, index).build()
            ops += phoneRow(d).withValueBackReference(Data.RAW_CONTACT_ID, index).build()
        }
        resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        return Result(plan.inserts.size, plan.updates.size, plan.deletes.size)
    }

    private fun nameRow(d: DesiredContact): ContentProviderOperation.Builder =
        ContentProviderOperation.newInsert(Data.CONTENT_URI)
            .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
            .withValue(StructuredName.DISPLAY_NAME, d.displayName)

    private fun phoneRow(d: DesiredContact): ContentProviderOperation.Builder =
        ContentProviderOperation.newInsert(Data.CONTENT_URI)
            .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
            .withValue(Phone.NUMBER, d.phoneNumber)
            .withValue(Phone.TYPE, Phone.TYPE_MOBILE)

    private fun readOwnRawContacts(): List<ExistingRawContact> {
        val ids = mutableMapOf<Long, String?>()
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts._ID, RawContacts.SOURCE_ID),
            "${RawContacts.SOURCE_ID} LIKE ? AND ${RawContacts.DELETED} = 0",
            arrayOf(ContactsSyncDiff.SOURCE_ID_PREFIX + "%"),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val sourceId = c.getString(1)
                // Double verification du prefixe (LIKE ne distingue pas la casse).
                if (sourceId?.startsWith(ContactsSyncDiff.SOURCE_ID_PREFIX) == true) {
                    ids[c.getLong(0)] = ContactsSyncDiff.contactIdFrom(sourceId)
                }
            }
        }
        if (ids.isEmpty()) return emptyList()

        val names = mutableMapOf<Long, String>()
        val phones = mutableMapOf<Long, String>()
        val placeholders = ids.keys.joinToString(",") { "?" }
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1),
            "${Data.RAW_CONTACT_ID} IN ($placeholders) AND ${Data.MIMETYPE} IN (?, ?)",
            ids.keys.map { it.toString() }.toTypedArray() + arrayOf(StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val rawId = c.getLong(0)
                val value = c.getString(2) ?: continue
                // DATA1 = DISPLAY_NAME pour un nom, NUMBER pour un telephone. On garde le premier.
                when (c.getString(1)) {
                    StructuredName.CONTENT_ITEM_TYPE -> names.putIfAbsent(rawId, value)
                    Phone.CONTENT_ITEM_TYPE -> phones.putIfAbsent(rawId, value)
                }
            }
        }
        return ids.map { (rawId, contactId) -> ExistingRawContact(rawId, contactId, names[rawId], phones[rawId]) }
    }

    private fun asSyncAdapter(uri: Uri): Uri =
        uri.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()
}
