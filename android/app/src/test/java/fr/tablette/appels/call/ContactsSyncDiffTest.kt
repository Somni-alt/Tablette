package fr.tablette.appels.call

import fr.tablette.appels.core.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsSyncDiffTest {

    private val papa = Contact(id = "papa", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678")
    private val maman = Contact(id = "maman", displayName = "Maman", label = "MAMAN", phoneNumber = "+33698765432")

    private val dPapa = DesiredContact("papa", "Papa", "+33612345678")
    private val dMaman = DesiredContact("maman", "Maman", "+33698765432")

    // --- desired ---------------------------------------------------------------

    @Test
    fun desiredKeepsApprovedContactsWithAValidNumber() {
        assertEquals(listOf(dPapa, dMaman), ContactsSyncDiff.desired(listOf(papa, maman)))
    }

    @Test
    fun desiredNormalisesNumbers() {
        val d = ContactsSyncDiff.desired(listOf(papa.copy(phoneNumber = "06 12 34 56 78")))
        assertEquals("+33612345678", d.single().phoneNumber)
    }

    @Test
    fun desiredSkipsInvalidNumbersAndContactsWithoutRights() {
        val noRights = maman.copy(canCallChild = false, childCanCall = false)
        val badNumber = papa.copy(phoneNumber = "12")
        assertTrue(ContactsSyncDiff.desired(listOf(noRights, badNumber)).isEmpty())
        // Un seul droit suffit.
        assertEquals(1, ContactsSyncDiff.desired(listOf(maman.copy(canCallChild = false))).size)
    }

    @Test
    fun desiredFallsBackToTheLabelAndKeepsTheFirstOfDuplicateIds() {
        val d = ContactsSyncDiff.desired(listOf(papa.copy(displayName = "  "), papa.copy(displayName = "Autre")))
        assertEquals(listOf(DesiredContact("papa", "PAPA", "+33612345678")), d)
    }

    // --- diff ------------------------------------------------------------------

    @Test
    fun emptyAddressBookInsertsEverything() {
        val plan = ContactsSyncDiff.diff(listOf(dPapa, dMaman), emptyList())
        assertEquals(listOf(dPapa, dMaman), plan.inserts)
        assertTrue(plan.updates.isEmpty())
        assertTrue(plan.deletes.isEmpty())
    }

    @Test
    fun upToDateAddressBookChangesNothing() {
        val existing = listOf(
            ExistingRawContact(1, "papa", "Papa", "06 12 34 56 78"), // meme numero, autre format
            ExistingRawContact(2, "maman", "Maman", "+33698765432"),
        )
        assertTrue(ContactsSyncDiff.diff(listOf(dPapa, dMaman), existing).isEmpty)
    }

    @Test
    fun changedNameOrNumberIsUpdated() {
        val existing = listOf(
            ExistingRawContact(1, "papa", "Papou", "+33612345678"),
            ExistingRawContact(2, "maman", "Maman", "+33611111111"),
        )
        val plan = ContactsSyncDiff.diff(listOf(dPapa, dMaman), existing)
        assertEquals(listOf(1L to dPapa, 2L to dMaman), plan.updates)
        assertTrue(plan.inserts.isEmpty())
        assertTrue(plan.deletes.isEmpty())
    }

    @Test
    fun missingNameOrNumberIsUpdated() {
        val plan = ContactsSyncDiff.diff(listOf(dPapa), listOf(ExistingRawContact(1, "papa", null, null)))
        assertEquals(listOf(1L to dPapa), plan.updates)
    }

    @Test
    fun removedContactIsDeleted() {
        val existing = listOf(
            ExistingRawContact(1, "papa", "Papa", "+33612345678"),
            ExistingRawContact(2, "tonton", "Tonton", "+33622222222"),
        )
        val plan = ContactsSyncDiff.diff(listOf(dPapa), existing)
        assertEquals(listOf(2L), plan.deletes)
        assertTrue(plan.inserts.isEmpty())
        assertTrue(plan.updates.isEmpty())
    }

    @Test
    fun duplicatesAndUnreadableMarkersAreDeleted() {
        val existing = listOf(
            ExistingRawContact(7, "papa", "Papa", "+33612345678"),
            ExistingRawContact(3, "papa", "Papa", "+33612345678"),
            ExistingRawContact(9, null, "?", null),
        )
        val plan = ContactsSyncDiff.diff(listOf(dPapa), existing)
        // La plus ancienne fiche (id 3) est gardee.
        assertEquals(listOf(7L, 9L), plan.deletes.sorted())
        assertTrue(plan.updates.isEmpty())
        assertTrue(plan.inserts.isEmpty())
    }

    @Test
    fun noApprovedContactDeletesAllOurContacts() {
        val plan = ContactsSyncDiff.diff(emptyList(), listOf(ExistingRawContact(1, "papa", "Papa", "+33612345678")))
        assertEquals(listOf(1L), plan.deletes)
    }

    @Test
    fun sourceIdMarker() {
        assertEquals("fr.tablette.appels:papa", ContactsSyncDiff.sourceIdFor("papa"))
        assertEquals("papa", ContactsSyncDiff.contactIdFrom("fr.tablette.appels:papa"))
        assertNull(ContactsSyncDiff.contactIdFrom("fr.tablette.appels:"))
        assertNull(ContactsSyncDiff.contactIdFrom("com.other:papa"))
        assertNull(ContactsSyncDiff.contactIdFrom(null))
    }
}
