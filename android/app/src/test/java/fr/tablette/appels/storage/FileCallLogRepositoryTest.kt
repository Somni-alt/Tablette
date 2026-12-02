package fr.tablette.appels.storage

import fr.tablette.appels.core.CallDirection
import fr.tablette.appels.core.CallLogEntry
import fr.tablette.appels.core.CallOutcome
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileCallLogRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun entry(at: Long, outcome: CallOutcome = CallOutcome.COMPLETED) =
        CallLogEntry(atEpochMs = at, contactId = "papa", direction = CallDirection.CHILD_TO_CONTACT, outcome = outcome)

    @Test
    fun entries_areNewestFirst_andSurviveARestart() {
        val log = FileCallLogRepository(tmp.root)
        log.append(entry(1_000L))
        log.append(entry(3_000L, CallOutcome.TIME_LIMIT))
        log.append(entry(2_000L, CallOutcome.SIGNAL_UNAVAILABLE))
        assertEquals(listOf(3_000L, 2_000L, 1_000L), log.recent().map { it.atEpochMs })
        assertEquals(listOf(3_000L, 2_000L), log.recent(2).map { it.atEpochMs })
        assertEquals(listOf(3_000L, 2_000L, 1_000L), FileCallLogRepository(tmp.root).recent().map { it.atEpochMs })
    }

    @Test
    fun log_isCapped() {
        val log = FileCallLogRepository(tmp.root)
        repeat(FileCallLogRepository.MAX_ENTRIES + 5) { log.append(entry(it.toLong())) }
        assertEquals(FileCallLogRepository.MAX_ENTRIES, FileCallLogRepository(tmp.root).recent(1_000).size)
    }

    @Test
    fun linphoneEraEntries_areTolerated() {
        File(tmp.root, "call_log.json").writeText(
            """
            [
              {"atEpochMs":5000,"contactId":"mamie","sipAddress":"sip:mamie@sip.linphone.org","direction":"CONTACT_TO_CHILD","outcome":"COMPLETED","durationSeconds":60},
              {"atEpochMs":4000,"contactId":"mamie","sipAddress":"sip:mamie@sip.linphone.org","direction":"CONTACT_TO_CHILD","outcome":"NOT_VERIFIED"},
              {"atEpochMs":3000,"contactId":null,"sipAddress":"sip:x@evil.com","direction":"CONTACT_TO_CHILD","outcome":"NETWORK_ERROR"},
              {"atEpochMs":2000,"contactId":null,"sipAddress":"sip:x@evil.com","direction":"CONTACT_TO_CHILD","outcome":"DENIED_BY_RULES"}
            ]
            """.trimIndent(),
        )
        val log = FileCallLogRepository(tmp.root)
        // Les issues qui n'existent plus sont abandonnees, les autres gardees.
        assertEquals(listOf(5_000L, 2_000L), log.recent().map { it.atEpochMs })
        assertEquals(60L, log.recent().first().durationSeconds)
        assertFalse(File(tmp.root, "call_log.json.bad").exists())

        // A la prochaine ecriture, plus aucune adresse SIP dans le fichier.
        log.append(entry(6_000L))
        val text = File(tmp.root, "call_log.json").readText()
        assertFalse(text.contains("sip"))
        assertEquals(listOf(6_000L, 5_000L, 2_000L), FileCallLogRepository(tmp.root).recent().map { it.atEpochMs })
    }

    @Test
    fun corruptFile_givesAnEmptyLog_andIsKeptAside() {
        File(tmp.root, "call_log.json").writeText("{ not a list")
        val log = FileCallLogRepository(tmp.root)
        assertTrue(log.recent().isEmpty())
        assertTrue(File(tmp.root, "call_log.json.bad").exists())
        log.append(entry(1_000L))
        assertEquals(1, FileCallLogRepository(tmp.root).recent().size)
    }
}
