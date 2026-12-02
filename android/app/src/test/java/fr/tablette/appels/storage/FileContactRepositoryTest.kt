package fr.tablette.appels.storage

import fr.tablette.appels.core.Contact
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileContactRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val papa = Contact(id = "papa", displayName = "Papa", label = "PAPA", phoneNumber = "06 12 34 56 78", position = 0)
    private val maman = Contact(id = "maman", displayName = "Maman", label = "MAMAN", phoneNumber = "+33698765432", position = 1)

    private fun repo() = FileContactRepository(tmp.root)

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            fail("IllegalArgumentException expected")
        } catch (e: IllegalArgumentException) {
            // attendu
        }
    }

    // --- Enregistrement ------------------------------------------------------

    @Test
    fun upsert_storesTheNormalisedNumber() {
        val r = repo()
        r.upsert(papa)
        assertEquals("+33612345678", r.findById("papa")?.phoneNumber)
        assertEquals("+33612345678", r.contacts.value.single().phoneNumber)
    }

    @Test
    fun upsert_trimsTheDisplayName() {
        val r = repo()
        r.upsert(papa.copy(displayName = "  Papa   Jean "))
        assertEquals("Papa Jean", r.findById("papa")?.displayName)
    }

    @Test
    fun upsert_invalidNumber_isRejected() {
        val r = repo()
        for (phone in listOf("", "06 12 34 56 7a", "612345678", "+330612345678", "123")) {
            assertRejected { r.upsert(papa.copy(phoneNumber = phone)) }
        }
        assertTrue(r.contacts.value.isEmpty())
        assertTrue(!File(tmp.root, "contacts.json").exists())
    }

    @Test
    fun upsert_blankIdOrName_isRejected() {
        val r = repo()
        assertRejected { r.upsert(papa.copy(id = " ")) }
        assertRejected { r.upsert(papa.copy(displayName = "   ")) }
        assertTrue(r.contacts.value.isEmpty())
    }

    @Test
    fun upsert_duplicateDisplayName_isRejected() {
        val r = repo()
        r.upsert(papa)
        for (name in listOf("Papa", "papa", " PAPA ", "pApA")) {
            assertRejected { r.upsert(maman.copy(displayName = name)) }
        }
        assertEquals(listOf("papa"), r.contacts.value.map { it.id })
    }

    @Test
    fun upsert_duplicateNumber_isRejected() {
        val r = repo()
        r.upsert(papa)
        assertRejected { r.upsert(maman.copy(phoneNumber = "+33 6 12 34 56 78")) }
        assertEquals(listOf("papa"), r.contacts.value.map { it.id })
    }

    @Test
    fun upsert_sameId_replacesTheContact() {
        val r = repo()
        r.upsert(papa)
        // Meme nom et meme numero pour le meme identifiant : pas un doublon.
        r.upsert(papa.copy(label = "PAPOU", displayName = "PAPA"))
        r.upsert(papa.copy(phoneNumber = "07 11 22 33 44"))
        assertEquals(1, r.contacts.value.size)
        assertEquals("+33711223344", r.findById("papa")?.phoneNumber)
        assertNull(r.findByPhone("+33612345678"))
    }

    @Test
    fun contacts_areSortedByPosition() {
        val r = repo()
        r.upsert(maman.copy(position = 0))
        r.upsert(papa.copy(position = 1))
        assertEquals(listOf("maman", "papa"), r.contacts.value.map { it.id })
    }

    @Test
    fun remove_deletesTheContact() {
        val r = repo()
        r.upsert(papa)
        r.upsert(maman)
        r.remove("papa")
        r.remove("inconnu")
        assertEquals(listOf("maman"), r.contacts.value.map { it.id })
        assertEquals(listOf("maman"), repo().contacts.value.map { it.id })
    }

    @Test
    fun contacts_surviveARestart() {
        repo().apply {
            upsert(papa)
            upsert(maman)
        }
        val again = repo()
        assertEquals(listOf("papa", "maman"), again.contacts.value.map { it.id })
        assertEquals("+33612345678", again.findById("papa")?.phoneNumber)
    }

    // --- Recherche -----------------------------------------------------------

    @Test
    fun findByPhone_acceptsEveryWritingOfTheNumber() {
        val r = repo()
        r.upsert(papa)
        for (raw in listOf("+33612345678", "06 12 34 56 78", "0033 6 12 34 56 78", "06.12.34.56.78")) {
            assertEquals(raw, "papa", r.findByPhone(raw)?.id)
        }
    }

    @Test
    fun findByPhone_unknownOrInvalidNumber_returnsNull() {
        val r = repo()
        r.upsert(papa)
        for (raw in listOf("+33612345679", "612345678", "", "papa", "+330612345678")) {
            assertNull(raw, r.findByPhone(raw))
        }
    }

    @Test
    fun findByDisplayName_ignoresCaseAndExtraSpaces() {
        val r = repo()
        r.upsert(papa)
        r.upsert(maman.copy(displayName = "Maman Claire"))
        assertEquals("papa", r.findByDisplayName("Papa")?.id)
        assertEquals("papa", r.findByDisplayName("  PAPA ")?.id)
        assertEquals("maman", r.findByDisplayName("maman  claire")?.id)
    }

    @Test
    fun findByDisplayName_isAnExactMatch() {
        val r = repo()
        r.upsert(papa)
        for (name in listOf("Pap", "Papa2", "Papa Jean", "Papà", "", "   ")) {
            assertNull(name, r.findByDisplayName(name))
        }
    }

    // --- Ancien format (Linphone) ---------------------------------------------

    @Test
    fun linphoneEraFile_contactsWithoutPhoneAreDropped() {
        File(tmp.root, "contacts.json").writeText(
            """
            [
              {"id":"mamie","displayName":"Mamie","label":"MAMIE","sipAddress":"sip:mamie@sip.linphone.org","zrtpVerifiedOnce":true},
              {"id":"papa","displayName":"Papa","label":"PAPA","sipAddress":"sip:papa@sip.linphone.org","phoneNumber":"06 12 34 56 78"}
            ]
            """.trimIndent(),
        )
        val r = repo()
        // Le contact sans numero disparait ; l'autre est garde (cles inconnues ignorees), numero normalise.
        assertEquals(listOf("papa"), r.contacts.value.map { it.id })
        assertEquals("+33612345678", r.findById("papa")?.phoneNumber)
        // Ce n'est pas un fichier illisible : pas de copie .bad.
        assertTrue(!File(tmp.root, "contacts.json.bad").exists())
    }

    @Test
    fun linphoneEraFile_withOnlySipContacts_givesAnEmptyWhitelist() {
        File(tmp.root, "contacts.json").writeText(
            """[{"id":"mamie","displayName":"Mamie","label":"MAMIE","sipAddress":"sip:mamie@sip.linphone.org"}]""",
        )
        val r = repo()
        assertTrue(r.contacts.value.isEmpty())
        assertNull(r.findByDisplayName("Mamie"))
        // Le fichier est reecrit au premier changement, sans l'ancienne adresse SIP.
        r.upsert(papa)
        val text = File(tmp.root, "contacts.json").readText()
        assertTrue(!text.contains("sip"))
        assertEquals(listOf("papa"), repo().contacts.value.map { it.id })
    }

    @Test
    fun fileWithInvalidOrDuplicateEntries_keepsOnlyTheFirstValidOnes() {
        File(tmp.root, "contacts.json").writeText(
            """
            [
              {"id":"papa","displayName":"Papa","label":"PAPA","phoneNumber":"+33612345678"},
              {"id":"bad","displayName":"Bad","label":"BAD","phoneNumber":"not a number"},
              {"id":"blank","displayName":"  ","label":"","phoneNumber":"+33600000001"},
              {"id":"","displayName":"Vide","label":"","phoneNumber":"+33600000002"},
              {"id":"papa","displayName":"Papa bis","label":"","phoneNumber":"+33600000003"},
              {"id":"sameNumber","displayName":"Autre","label":"","phoneNumber":"06 12 34 56 78"},
              {"id":"sameName","displayName":" PAPA ","label":"","phoneNumber":"+33600000004"},
              {"id":"maman","displayName":"Maman","label":"MAMAN","phoneNumber":"0698765432","position":1},
              42,
              {"id":"typo","displayName":"Typo","label":"","phoneNumber":612345678}
            ]
            """.trimIndent(),
        )
        assertEquals(listOf("papa", "maman"), repo().contacts.value.map { it.id })
    }
}
