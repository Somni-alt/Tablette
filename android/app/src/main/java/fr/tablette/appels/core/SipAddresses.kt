package fr.tablette.appels.core

/**
 * Normalisation des adresses SIP pour la liste blanche.
 * On compare uniquement "sip:utilisateur@domaine" en minuscules, sans nom affiche,
 * sans parametres, sans port. Une adresse invalide renvoie null (et sera refusee).
 */
object SipAddresses {
    private val allowed = Regex("^[a-z0-9._+\\-]+@[a-z0-9.\\-]+$")

    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var s = raw.trim()
        // Retire un eventuel nom affiche : "Mamie" <sip:x@y>
        val lt = s.indexOf('<')
        val gt = s.lastIndexOf('>')
        if (lt >= 0 && gt > lt) s = s.substring(lt + 1, gt)
        s = s.lowercase()
        if (s.startsWith("sips:")) s = s.removePrefix("sips:")
        else if (s.startsWith("sip:")) s = s.removePrefix("sip:")
        else return null
        // Retire parametres et en-tetes : ;transport=tls ?x=y
        s = s.substringBefore(';').substringBefore('?')
        // Retire un port eventuel
        val at = s.indexOf('@')
        if (at < 0) return null
        val user = s.substring(0, at)
        val host = s.substring(at + 1).substringBefore(':')
        if (user.contains('%')) return null // pas de caracteres echappes dans la liste blanche
        val candidate = "$user@$host"
        if (!allowed.matches(candidate)) return null
        return "sip:$candidate"
    }
}
