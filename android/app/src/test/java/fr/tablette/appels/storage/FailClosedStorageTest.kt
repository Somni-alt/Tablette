package fr.tablette.appels.storage

import fr.tablette.appels.core.AdminSlot
import fr.tablette.appels.core.Contact
import fr.tablette.appels.core.DailyWindow
import fr.tablette.appels.core.Settings
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Constat 4 : un fichier de codes, d'horaires ou de contacts illisible ne doit jamais ouvrir l'acces. */
class FailClosedStorageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val pin = "246813"

    private fun manager(dir: File) = Pbkdf2PinManager(FilePinStore(dir), iterations = 1_000)

    private class BrokenStore : PinStore {
        override fun read(): PinState = throw IOException("unreadable")
        override fun write(state: PinState) = throw IOException("unwritable")
    }

    @Test
    fun unreadableStore_neverLooksLikeAFirstRun() {
        val pins = Pbkdf2PinManager(BrokenStore(), iterations = 1_000)
        assertTrue(pins.hasAnyPin())
        assertTrue(pins.hasPin(AdminSlot.PARENT_B))
        assertNull(pins.verify(pin, 1_000L))
        assertEquals(0L, pins.lockoutRemainingMs(1_000L))
        try {
            pins.setPin(AdminSlot.PARENT_A, pin)
            fail("setPin must fail when the state cannot be read")
        } catch (e: IOException) {
            // attendu
        }
    }

    @Test
    fun freshDirectory_isAFirstRun() {
        val pins = manager(tmp.root)
        assertFalse(pins.hasAnyPin())
        assertFalse(pins.hasPin(AdminSlot.PARENT_A))
    }

    @Test
    fun savedPin_survivesARestart() {
        manager(tmp.root).setPin(AdminSlot.PARENT_A, pin)
        val again = manager(tmp.root)
        assertTrue(again.hasAnyPin())
        assertTrue(again.hasPin(AdminSlot.PARENT_A))
        assertFalse(again.hasPin(AdminSlot.PARENT_B))
        assertEquals(AdminSlot.PARENT_A, again.verify(pin, 1_000L))
    }

    @Test
    fun corruptPinFile_failsClosed_nowAndAfterARestart() {
        manager(tmp.root).setPin(AdminSlot.PARENT_A, pin)
        File(tmp.root, "pins.json").writeText("{ not json")

        val pins = manager(tmp.root)
        assertTrue(pins.hasAnyPin())
        assertNull(pins.verify(pin, 1_000L))
        // Le fichier illisible est mis de cote, jamais detruit.
        assertTrue(File(tmp.root, "pins.json.bad").exists())

        // Au demarrage suivant, pins.json est absent mais ce n'est toujours pas un premier demarrage.
        val again = manager(tmp.root)
        assertTrue(again.hasAnyPin())
        assertNull(again.verify(pin, 1_000L))
    }

    @Test
    fun schemaChange_failsClosed() {
        manager(tmp.root).setPin(AdminSlot.PARENT_A, pin)
        File(tmp.root, "pins.json").writeText("""{"slots":{"PARENT_A":"not an object"}}""")
        assertTrue(manager(tmp.root).hasAnyPin())
    }

    @Test
    fun deletedPinFile_afterProvisioning_failsClosed() {
        manager(tmp.root).setPin(AdminSlot.PARENT_A, pin)
        assertTrue(File(tmp.root, "pins.json").delete())
        val pins = manager(tmp.root)
        assertTrue(pins.hasAnyPin())
        assertNull(pins.verify(pin, 1_000L))
    }

    @Test
    fun corruptSettings_meanNoCallHours() {
        File(tmp.root, "settings.json").writeText("garbage")
        val repo = FileSettingsRepository(tmp.root)
        assertEquals(FileSettingsRepository.CLOSED_SETTINGS, repo.settings.value)
        assertTrue(repo.settings.value.callWindows.isEmpty())
        // Toujours ferme au demarrage suivant (copie .bad presente, fichier absent).
        assertTrue(FileSettingsRepository(tmp.root).settings.value.callWindows.isEmpty())
    }

    @Test
    fun missingSettings_onFirstRun_useTheDefaults() {
        assertEquals(Settings(), FileSettingsRepository(tmp.root).settings.value)
    }

    @Test
    fun corruptSettings_areFixedBySavingNewHours() {
        File(tmp.root, "settings.json").writeText("garbage")
        val repo = FileSettingsRepository(tmp.root)
        repo.update { Settings() }
        assertEquals(Settings(), FileSettingsRepository(tmp.root).settings.value)
    }

    @Test
    fun oldSettingsFile_withLinphoneKeys_isStillRead() {
        File(tmp.root, "settings.json").writeText(
            """{"callWindows":{"1":[{"startMinute":540,"endMinute":600}]},"maxCallMinutes":15,"zrtpGateTimeoutSeconds":10}""",
        )
        val s = FileSettingsRepository(tmp.root).settings.value
        assertEquals(15, s.maxCallMinutes)
        assertEquals(mapOf(1 to listOf(DailyWindow(540, 600))), s.callWindows)
        assertFalse(File(tmp.root, "settings.json.bad").exists())
    }

    @Test
    fun corruptContacts_meanNobodyIsWhitelisted_nowAndAfterARestart() {
        val papa = Contact(id = "papa", displayName = "Papa", label = "PAPA", phoneNumber = "+33612345678")
        FileContactRepository(tmp.root).upsert(papa)
        File(tmp.root, "contacts.json").writeText("[{ not json")

        val repo = FileContactRepository(tmp.root)
        assertTrue(repo.contacts.value.isEmpty())
        assertNull(repo.findByPhone("+33612345678"))
        assertNull(repo.findByDisplayName("Papa"))
        assertNull(repo.findById("papa"))
        assertTrue(File(tmp.root, "contacts.json.bad").exists())
        assertTrue(FileContactRepository(tmp.root).contacts.value.isEmpty())
    }

    @Test
    fun contactsFileThatIsNotAList_meansNobodyIsWhitelisted() {
        File(tmp.root, "contacts.json").writeText("""{"id":"papa","displayName":"Papa","label":"PAPA","phoneNumber":"+33612345678"}""")
        assertTrue(FileContactRepository(tmp.root).contacts.value.isEmpty())
    }

    @Test
    fun legacySipAccountFile_isDeleted() {
        File(tmp.root, "sip_account.json").writeText("""{"username":"u","password":"p","domain":"d"}""")
        File(tmp.root, "sip_account.json.bad").writeText("x")
        File(tmp.root, "linphonerc").writeText("[auth_info_0]\npasswd=p")
        File(tmp.root, "zrtp-secrets.db").writeText("x")
        File(tmp.root, "contacts.json").writeText("[]")
        assertEquals(4, LegacyCleanup.deleteObsoleteFiles(tmp.root))
        assertFalse(File(tmp.root, "sip_account.json").exists())
        assertFalse(File(tmp.root, "sip_account.json.bad").exists())
        assertFalse(File(tmp.root, "linphonerc").exists())
        assertFalse(File(tmp.root, "zrtp-secrets.db").exists())
        assertTrue(File(tmp.root, "contacts.json").exists())
        // Deuxieme appel : rien a faire, aucune erreur.
        assertEquals(0, LegacyCleanup.deleteObsoleteFiles(tmp.root))
    }
}
