package com.openjarvis.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** A tool failed with a message that goes back to Claude (and is fine to show). */
class ToolError(message: String) : Exception(message)

/** Pure text and protocol helpers (no Android APIs, unit-tested on the JVM). */
object Logic {
    private val YES = setOf("sim", "pode", "confirmo", "confirma", "claro", "manda", "isso", "ok", "beleza")
    private val NO = setOf("nao", "cancela", "cancelar", "negativo", "espera", "nem")
    private val SLEEP = setOf("obrigado", "obrigada", "valeu", "pode dormir", "nada", "esquece", "tchau")
    private val WAKE = Regex("^\\s*(?:(?:ei|ey|hey|ok|oi|ola|fala)[\\s,]+)?(?:jarvis|jarbas|jarvas|jarves|jervis)\\b[\\s,.!?:-]*")

    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    private fun words(text: String?): List<String> =
        Regex("[a-z]+").findAll(fold(text ?: "")).map { it.value }.toList()

    fun isYes(answer: String?): Boolean {
        val w = words(answer)
        if (w.isEmpty() || w.any { it in NO }) return false
        return w[0] in YES || (w.size > 1 && w[1] in YES)
    }

    private fun bare(text: String): String =
        fold(text).trim(' ', ',', '.', ';', ':', '!', '?', '-').replace(Regex("\\s+"), " ")

    fun isSleep(text: String): Boolean = bare(text) in SLEEP

    fun isNewConversation(text: String): Boolean =
        bare(text) in setOf("nova conversa", "comecar de novo", "esquece tudo", "limpar conversa")

    /** "Jarvis, que horas são?" -> "que horas são?" (the name is optional inside the app). */
    fun stripWakeWord(text: String): String {
        val folded = fold(text)
        val match = WAKE.find(folded) ?: return text.trim()
        // fold() keeps length for Portuguese letters (one accent each), so offsets line up.
        val rest = if (folded.length == text.length) text.substring(match.range.last + 1) else folded.substring(match.range.last + 1)
        return rest.trim()
    }

    /** Text for the voice: no markdown, no raw links. */
    fun speakable(text: String): String = text
        .replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        .replace(Regex("https?://\\S+"), "o link")
        .replace(Regex("[*_`#>|]+"), "")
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

    /**
     * Assistant content to keep in the history and act on. After a server-side
     * fallback, thinking and tool_use blocks before the last `fallback` block
     * came from the model that declined: drop them, keep everything else as is.
     */
    fun echoContent(content: JSONArray): JSONArray {
        var last = -1
        for (i in 0 until content.length()) {
            if (content.getJSONObject(i).optString("type") == "fallback") last = i
        }
        val drop = setOf("thinking", "redacted_thinking", "tool_use")
        val out = JSONArray()
        for (i in 0 until content.length()) {
            val block = content.getJSONObject(i)
            if (i >= last || block.optString("type") !in drop) out.put(block)
        }
        return out
    }

    fun describeAction(name: String, args: JSONObject): String = when (name) {
        "ligar" -> "ligar para ${args.optString("numero")}"
        "enviar_sms" -> "mandar um SMS para ${args.optString("numero")} dizendo: ${args.optString("texto")}"
        "postar" -> "preparar a postagem no ${args.optString("rede")}: ${args.optString("texto")}"
        else -> "usar $name"
    }
}
