package com.example.faceanonymizer

/**
 * Heuristika „vypadá to jako SPZ“ pro řádek textu z OCR. Čistě JVM.
 *
 * Pravidla:
 *  - po odstranění mezer/pomlček 5–8 znaků A–Z / 0–9, aspoň 1 písmeno a aspoň 2 číslice
 *    (nebo přesný český vzor `1AB 2345`),
 *  - volitelná předpona státu (1–3 písmena, např. `CZ`) se při hledání vzoru zahodí,
 *  - nejvýše 4 slova,
 *  - poměr stran rámečku řádku (šířka / výška) 1,8–9 (SPZ je široká a nízká).
 */
object PlateFilter {
    const val MIN_ASPECT = 1.8f
    const val MAX_ASPECT = 9f
    const val MAX_TOKENS = 4
    const val MIN_CHARS = 5
    const val MAX_CHARS = 8

    /** Aktuální český formát: číslice, dvě písmena, čtyři číslice (1AB2345). */
    private val CZECH_CURRENT = Regex("^[0-9][A-Z]{2}[0-9]{4}$")
    private val GENERIC = Regex("^[A-Z0-9]{5,8}$")

    /** Velká písmena a číslice ASCII; vše ostatní (mezery, pomlčky, diakritika) se zahodí. */
    fun normalize(text: String): String =
        buildString {
            for (c in text.uppercase()) {
                if (c in 'A'..'Z' || c in '0'..'9') append(c)
            }
        }

    fun isPlateText(text: String): Boolean {
        val tokens = text.trim().split(Regex("[\\s\\-·.]+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty() || tokens.size > MAX_TOKENS) return false
        val candidates = ArrayList<String>(2)
        candidates += normalize(tokens.joinToString(""))
        // Předpona státu (např. „CZ“) z modrého pruhu: 1–3 písmena samostatně.
        val first = tokens.first()
        if (tokens.size > 1 && first.length in 1..3 && first.all { it.isLetter() }) {
            candidates += normalize(tokens.drop(1).joinToString(""))
        }
        return candidates.any { matches(it) }
    }

    fun matches(normalized: String): Boolean {
        if (normalized.length !in MIN_CHARS..MAX_CHARS) return false
        if (CZECH_CURRENT.matches(normalized)) return true
        if (!GENERIC.matches(normalized)) return false
        val digits = normalized.count { it in '0'..'9' }
        val letters = normalized.length - digits
        return letters >= 1 && digits >= 2
    }

    fun aspectOk(width: Float, height: Float): Boolean {
        if (width <= 0f || height <= 0f) return false
        val ratio = width / height
        return ratio in MIN_ASPECT..MAX_ASPECT
    }

    /** Text i tvar rámečku musí odpovídat SPZ. */
    fun looksLikePlate(text: String, width: Float, height: Float): Boolean =
        aspectOk(width, height) && isPlateText(text)
}
