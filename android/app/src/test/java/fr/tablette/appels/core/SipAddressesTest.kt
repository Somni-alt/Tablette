package fr.tablette.appels.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SipAddressesTest {

    private val mamie = "sip:mamie@sip.linphone.org"

    private fun n(raw: String?) = SipAddresses.normalize(raw)

    // --- Formes acceptees --------------------------------------------------

    @Test
    fun plainAddress_isUnchanged() {
        assertEquals(mamie, n("sip:mamie@sip.linphone.org"))
    }

    @Test
    fun displayName_isRemoved() {
        assertEquals(mamie, n("\"Mamie\" <sip:mamie@sip.linphone.org>"))
        assertEquals(mamie, n("Mamie <sip:mamie@sip.linphone.org>"))
    }

    @Test
    fun displayNameThatLooksLikeAnAddress_isIgnored() {
        // Seule l'adresse entre chevrons compte, jamais le nom affiche.
        assertEquals(mamie, n("\"sip:evil@evil.com\" <sip:mamie@sip.linphone.org>"))
        assertEquals("sip:evil@evil.com", n("\"sip:mamie@sip.linphone.org\" <sip:evil@evil.com>"))
    }

    @Test
    fun uriParametersAndHeaders_areRemoved() {
        assertEquals(mamie, n("sip:mamie@sip.linphone.org;transport=tls"))
        assertEquals(mamie, n("sip:mamie@sip.linphone.org?subject=x"))
        assertEquals(mamie, n("<sip:mamie@sip.linphone.org;transport=tls;gr=abc>;tag=123"))
        assertEquals(mamie, n("sip:mamie@sip.linphone.org;transport=tls?h=v"))
    }

    @Test
    fun port_isRemoved() {
        assertEquals(mamie, n("sip:mamie@sip.linphone.org:5061"))
        assertEquals(mamie, n("sip:mamie@sip.linphone.org:5061;transport=tls"))
    }

    @Test
    fun uppercase_isLowered() {
        assertEquals(mamie, n("SIP:MAMIE@SIP.LINPHONE.ORG"))
        assertEquals(mamie, n("sip:Mamie@Sip.Linphone.Org"))
    }

    @Test
    fun sipsScheme_isMappedToSip() {
        assertEquals(mamie, n("sips:mamie@sip.linphone.org"))
        assertEquals(mamie, n("SIPS:mamie@sip.linphone.org"))
    }

    @Test
    fun surroundingWhitespace_isTrimmed() {
        assertEquals(mamie, n("  sip:mamie@sip.linphone.org \n"))
    }

    @Test
    fun allowedUserCharacters_areKept() {
        assertEquals("sip:jean-paul.dupont_2+x@sip.linphone.org", n("sip:jean-paul.dupont_2+x@sip.linphone.org"))
    }

    // --- Formes refusees ---------------------------------------------------

    @Test
    fun nullOrBlank_isRejected() {
        assertNull(n(null))
        assertNull(n(""))
        assertNull(n("   "))
    }

    @Test
    fun missingOrOtherScheme_isRejected() {
        assertNull(n("mamie@sip.linphone.org"))
        assertNull(n("tel:+33612345678"))
        assertNull(n("http://sip.linphone.org"))
    }

    @Test
    fun missingAt_isRejected() {
        assertNull(n("sip:mamie.sip.linphone.org"))
        assertNull(n("sip:sip.linphone.org"))
    }

    @Test
    fun emptyUserOrHost_isRejected() {
        assertNull(n("sip:@sip.linphone.org"))
        assertNull(n("sip:mamie@"))
        assertNull(n("sip:mamie@:5061"))
    }

    @Test
    fun percentEscapes_areRejected() {
        assertNull(n("sip:ma%6Dmie@sip.linphone.org"))
        assertNull(n("sip:mamie%40sip.linphone.org@evil.com"))
        assertNull(n("sip:mamie@sip.linphone.org%40evil.com"))
    }

    @Test
    fun secondAtSign_isRejected() {
        // Tentative d'usurpation : le vrai domaine serait evil.com.
        assertNull(n("sip:mamie@sip.linphone.org@evil.com"))
        assertNull(n("<sip:mamie@sip.linphone.org@evil.com>"))
    }

    @Test
    fun userInfoWithPassword_isRejected() {
        assertNull(n("sip:mamie:secret@sip.linphone.org"))
        assertNull(n("sip:sip.linphone.org:5061@evil.com"))
    }

    @Test
    fun parameterCannotSmuggleTheWhitelistedDomain() {
        // Le domaine reel reste evil.com : l'adresse ne correspondra jamais a celle de mamie.
        assertEquals("sip:mamie@evil.com", n("sip:mamie@evil.com;x=@sip.linphone.org"))
        assertEquals("sip:mamie@evil.com", n("sip:mamie@evil.com?h=mamie@sip.linphone.org"))
    }

    @Test
    fun twoAddresses_areRejected() {
        assertNull(n("<sip:mamie@sip.linphone.org> <sip:evil@evil.com>"))
        assertNull(n("sip:mamie@sip.linphone.org, sip:evil@evil.com"))
    }

    @Test
    fun unbalancedAngleBracket_isRejected() {
        assertNull(n("Mamie <sip:mamie@sip.linphone.org"))
    }

    @Test
    fun whitespaceOrControlCharactersInside_areRejected() {
        assertNull(n("sip:ma mie@sip.linphone.org"))
        assertNull(n("sip:mamie@sip.linphone.org\r\nVia: evil"))
        assertNull(n("sip:mamie@sip.linphone.org\u0000@evil.com"))
        assertNull(n("sip:mamie\t@sip.linphone.org"))
    }

    @Test
    fun nonAsciiLookalikes_areRejected() {
        // "а" cyrillique a la place du "a" latin.
        assertNull(n("sip:mаmie@sip.linphone.org"))
        assertNull(n("sip:mamie@sip.lіnphone.org"))
    }

    @Test
    fun ipv6Host_isRejected() {
        assertNull(n("sip:mamie@[2001:db8::1]"))
    }
}
