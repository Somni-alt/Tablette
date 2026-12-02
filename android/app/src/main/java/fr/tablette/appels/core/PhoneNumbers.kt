package fr.tablette.appels.core

/**
 * Normalisation des numeros de telephone pour la liste blanche (format E.164).
 * Les numeros francais nationaux (10 chiffres commencant par 0) deviennent +33...
 * Un numero invalide renvoie null (et sera refuse).
 */
object PhoneNumbers {
    private const val DEFAULT_COUNTRY_CODE = "33"

    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        // Seuls chiffres, espaces, points, tirets, parentheses et un "+" initial sont admis.
        if (!trimmed.matches(Regex("^\\+?[0-9 .()\\-]+$"))) return null
        val plus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        val e164Digits = when {
            plus -> digits
            digits.startsWith("00") -> digits.drop(2)
            digits.length == 10 && digits.startsWith("0") -> DEFAULT_COUNTRY_CODE + digits.drop(1)
            else -> return null
        }
        if (e164Digits.startsWith("0")) return null
        if (e164Digits.length !in 8..15) return null
        // Numero francais : exactement 9 chiffres apres +33, sans 0 initial.
        if (e164Digits.startsWith(DEFAULT_COUNTRY_CODE)) {
            val national = e164Digits.drop(2)
            if (national.length != 9 || national.startsWith("0")) return null
        }
        return "+$e164Digits"
    }
}
