package com.openjarvis.jarvis.core

import java.text.Normalizer

/** A tool failed with a message that is fine to show and to speak. */
class ToolError(message: String) : Exception(message)

/** Text helpers with no Android APIs (unit-tested on the computer). */
object Text {
    private val WAKE = Regex(
        "^\\s*(?:(?:ei|ey|hey|hei|ok|oi|ola|fala|e ai)[\\s,]+)?(?:jarvis|jarbas|jarvas|jarves|jervis|javis)\\b[\\s,.!?:-]*",
    )

    /** Lowercase without accents: "Ligação" -> "ligacao". */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    fun words(text: String?): List<String> =
        Regex("[a-z0-9]+").findAll(fold(text ?: "")).map { it.value }.toList()

    /** Folded, trimmed of punctuation, single spaces. */
    fun bare(text: String): String =
        fold(text).replace(Regex("[^a-z0-9: ]+"), " ").replace(Regex("\\s+"), " ").trim()

    /** "Ei Jarvis, que horas são?" -> "que horas são?" (the name is optional). */
    fun stripWakeWord(text: String): String {
        val folded = fold(text)
        val match = WAKE.find(folded) ?: return text.trim()
        // fold() keeps the length for Portuguese letters (one accent each).
        val rest = if (folded.length == text.length) text.substring(match.range.last + 1)
        else folded.substring(match.range.last + 1)
        return rest.trim()
    }

    /** Text for the voice: no markdown, no raw links, no emoji. */
    fun speakable(text: String): String = text
        .replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        .replace(Regex("https?://\\S+"), "o link")
        .replace(Regex("[*_`#>|]+"), "")
        .replace(Regex("[\\x{1F000}-\\x{1FFFF}\\x{2600}-\\x{27BF}\\x{FE0F}]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Text for the chat bubble: keep links, drop markdown emphasis. */
    fun displayable(text: String): String = text
        .replace(Regex("\\*\\*|__|`"), "")
        .replace(Regex("(?m)^#+\\s*"), "")
        .trim()

    fun normalizeNumber(value: Any?): String {
        val raw = (value ?: "").toString().trim()
        if (!Regex("\\+?[0-9][0-9 ().-]{2,24}").matches(raw)) throw ToolError("Número inválido: $raw")
        val digits = raw.filter { it.isDigit() }
        return (if (raw.startsWith("+")) "+" else "") + digits
    }

    fun clip(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"
}

/** Spoken or typed answers to a yes/no question. */
object YesNo {
    enum class Answer { YES, NO, UNCLEAR }

    private val YES = setOf(
        "sim", "pode", "confirmo", "confirma", "confirmar", "claro", "manda", "isso", "ok", "okay",
        "beleza", "positivo", "certo", "faz", "faca", "vai", "bora", "yes", "aprovo", "quero",
    )
    private val NO = setOf(
        "nao", "cancela", "cancelar", "cancele", "negativo", "espera", "nem", "pare",
        "nunca", "jamais", "esquece",
    )

    fun parse(answer: String?): Answer {
        val w = Text.words(answer)
        if (w.isEmpty()) return Answer.UNCLEAR
        if (w == listOf("s")) return Answer.YES
        if (w == listOf("n")) return Answer.NO
        // Any "no" wins: "sim, quer dizer, não" must not run the action.
        if (w.any { it in NO }) return Answer.NO
        if (w.take(3).any { it in YES }) return Answer.YES
        return Answer.UNCLEAR
    }

    fun isYes(answer: String?): Boolean = parse(answer) == Answer.YES
}
