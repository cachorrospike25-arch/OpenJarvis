package com.openjarvis.jarvis.core

/**
 * Portuguese number words to digits, because the offline recognizer writes
 * "seis e meia" and "vinte e cinco minutos", not "6:30" and "25".
 */
object Numbers {
    private val UNITS = mapOf(
        "zero" to 0, "um" to 1, "uma" to 1, "dois" to 2, "duas" to 2, "tres" to 3, "quatro" to 4,
        "cinco" to 5, "seis" to 6, "sete" to 7, "oito" to 8, "nove" to 9,
    )
    private val TEENS = mapOf(
        "dez" to 10, "onze" to 11, "doze" to 12, "treze" to 13, "quatorze" to 14, "catorze" to 14,
        "quinze" to 15, "dezesseis" to 16, "dezasseis" to 16, "dezessete" to 17, "dezassete" to 17,
        "dezoito" to 18, "dezenove" to 19, "dezanove" to 19,
    )
    private val TENS = mapOf(
        "vinte" to 20, "trinta" to 30, "quarenta" to 40, "cinquenta" to 50, "sessenta" to 60,
        "setenta" to 70, "oitenta" to 80, "noventa" to 90,
    )
    private val HUNDREDS = mapOf(
        "cem" to 100, "cento" to 100, "duzentos" to 200, "duzentas" to 200, "trezentos" to 300,
        "quatrocentos" to 400, "quinhentos" to 500, "seiscentos" to 600, "setecentos" to 700,
        "oitocentos" to 800, "novecentos" to 900,
    )

    private fun small(word: String): Int? = UNITS[word] ?: TEENS[word]

    /** Parses a number starting at [i]; returns value and the index after it. */
    private fun parseAt(w: List<String>, i: Int): Pair<Int, Int>? {
        var j = i
        var value = 0
        var any = false
        HUNDREDS[w.getOrNull(j)]?.let { h ->
            value += h
            j++
            any = true
            if (h == 100 && w.getOrNull(i) == "cem") return value to j
            if (w.getOrNull(j) == "e" && (TENS.containsKey(w.getOrNull(j + 1)) || small(w.getOrNull(j + 1) ?: "") != null)) j++
            else return value to j
        }
        TENS[w.getOrNull(j)]?.let { t ->
            value += t
            j++
            any = true
            if (w.getOrNull(j) == "e" && UNITS.containsKey(w.getOrNull(j + 1)) && UNITS[w[j + 1]] != 0) {
                value += UNITS.getValue(w[j + 1])
                j += 2
            }
            return value to j
        }
        small(w.getOrNull(j) ?: "")?.let { s ->
            return (value + s) to (j + 1)
        }
        return if (any) value to j else null
    }

    /** "acorda às seis e meia" -> "acorda as 6 e meia" (text is folded first). */
    fun digitize(text: String): String {
        val w = Text.fold(text).replace(Regex("[^a-z0-9: ]+"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        var i = 0
        while (i < w.size) {
            val parsed = parseAt(w, i)
            if (parsed != null) {
                out.add(parsed.first.toString())
                i = parsed.second
            } else {
                out.add(w[i])
                i++
            }
        }
        return out.joinToString(" ")
    }
}
