package com.openjarvis.jarvis.core

import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Fast path for the most common requests: answered without the language
 * model, in milliseconds, so "que horas são?" works in under a second even
 * on a slow phone. Anything not recognized here goes to the model.
 */
object Router {
    sealed class Route {
        data class Answer(val text: String) : Route()
        data class Call(val tool: String, val args: JSONObject) : Route()
        object NewConversation : Route()

        /** Look it up on the internet, then let the model answer with the results. */
        data class Search(val query: String) : Route()
    }

    private val br = Locale.forLanguageTag("pt-BR")
    private val MONTHS = listOf(
        "janeiro", "fevereiro", "março", "abril", "maio", "junho",
        "julho", "agosto", "setembro", "outubro", "novembro", "dezembro",
    )
    private val WEEKDAYS = listOf("domingo", "segunda-feira", "terça-feira", "quarta-feira", "quinta-feira", "sexta-feira", "sábado")

    private val TIME_Q = Regex("\\b(que horas|que hora e|horas sao|horas agora|me (diz|diga|fala) as horas|qual (e )?a hora)\\b")
    private val DATE_Q = Regex("\\b(que dia e hoje|que dia (e )?hoje|hoje e que dia|qual (e )?a data|data de hoje|que data e hoje|dia da semana e hoje)\\b")
    private val TORCH_ON = Regex("\\b(liga|ligar|ligue|acende|acender|acenda)\\b.*\\blanterna\\b")
    private val TORCH_OFF = Regex("\\b(desliga|desligar|desligue|apaga|apagar|apague)\\b.*\\blanterna\\b")
    private val BATTERY = Regex("\\b(bateria|carga do celular)\\b")
    private val ALARM = Regex("\\b(alarme|despertador|desperta|me acorda|me acorde|acordar)\\b")
    private val TIMER = Regex("\\b(timer|temporizador|cronometro|contagem regressiva|me avisa em|me avise em|daqui a)\\b")
    private val VOLUME = Regex("\\bvolume\\b")
    private val SEARCH = Regex("^(?:pesquis[ae]r?|procur[ae]r?|busc[ae]r?|ve|veja)\\s+(?:na internet|no google|na web|online)\\s+(?:sobre |por )?(.{2,})$|^(?:pesquis[ae]r?)\\s+(?:sobre |por )?(.{2,})$")
    private val VPN = Regex("\\bvpn\\b")
    private val VPN_ON = Regex("\\b(liga|ligar|ligue|ativa|ativar|ative|conecta|conectar|abre|abrir|abra)\\b")
    private val VPN_OFF = Regex("\\b(desliga|desligar|desligue|desativa|desativar|desconecta|desconectar)\\b")
    private val LOGIN = Regex(
        "^(?:faz|faca|fazer|fazendo)\\s+(?:o\\s+)?login\\s+(?:no|na|em)\\s+(.{2,40})$" +
            "|^(?:loga|logar|logue|loge)\\s+(?:no|na|em)\\s+(.{2,40})$" +
            "|^(?:entra|entrar|entre|abre|abrir|abra)\\s+(?:no|na|em|o|a)?\\s*(.{2,40}?)\\s+(?:com|usando)\\s+(?:o\\s+|a\\s+)?(?:meu\\s+|minha\\s+)?(?:login|senha|conta)$",
    )
    private val WEATHER = Regex("\\b(previsao do tempo|como (esta|ta) o tempo|como vai estar o tempo|vai chover|esta chovendo|ta chovendo|temperatura (de |em |la |aqui|hoje|agora|amanha|lá)|quantos graus|clima (de |em |hoje|agora|amanha))")
    private val NEW_CHAT = setOf("nova conversa", "comecar de novo", "esquece a conversa", "limpar conversa", "limpa a conversa")

    fun route(said: String, now: Long = System.currentTimeMillis()): Route? {
        val raw = Text.stripWakeWord(said).trim().trimEnd('?', '.', '!')
        val folded = Text.fold(raw)
        SEARCH.find(folded)?.let { m ->
            val g = m.groups[1] ?: m.groups[2]!!
            // Keep the user's own spelling (accents) for the search when folding kept the length.
            val q = if (folded.length == raw.length) raw.substring(g.range) else g.value
            return Route.Search(q.trim())
        }
        LOGIN.find(folded)?.let { m ->
            val app = (m.groups[1] ?: m.groups[2] ?: m.groups[3])!!.value.trim()
            return Route.Call("entrar_no_app", JSONObject().put("app", app))
        }
        val text = Numbers.digitize(Text.stripWakeWord(said))
        if (text.isBlank()) return null
        if (text in NEW_CHAT) return Route.NewConversation
        if (VPN.containsMatchIn(text) && text.split(' ').size <= 8) {
            val acao = when {
                VPN_OFF.containsMatchIn(text) -> "desligar"
                VPN_ON.containsMatchIn(text) && !Regex("\\b(esta|ta|tá)\\s+(ligada|ativa|conectada)").containsMatchIn(text) -> "ligar"
                else -> "status"
            }
            return Route.Call("vpn", JSONObject().put("acao", acao))
        }
        if (WEATHER.containsMatchIn(text) && text.split(' ').size <= 12) {
            val city = Regex("\\b(?:em|no|na|de)\\s+([a-z][a-z ]{1,40}?)\\s*(?:hoje|amanha|agora|essa semana|esta semana)?$").find(text)
                ?.groupValues?.get(1)?.trim()?.takeUnless { it in setOf("tempo", "hoje", "amanha", "agora", "chuva") || it.startsWith("tempo") }
            return Route.Call("previsao_tempo", JSONObject().apply { if (city != null) put("cidade", city) })
        }
        // Long or compound requests go to the model.
        if (text.split(' ').size > 14 || Regex("\\b(e depois|e tambem|e me|e manda|e liga)\\b").containsMatchIn(text)) return null

        val cal = Calendar.getInstance(br).apply { timeInMillis = now }
        if (TIME_Q.containsMatchIn(text)) return Route.Answer(timeSentence(cal))
        if (DATE_Q.containsMatchIn(text)) return Route.Answer(dateSentence(cal))
        if (TORCH_OFF.containsMatchIn(text)) return Route.Call("lanterna", JSONObject().put("ligar", false))
        if (TORCH_ON.containsMatchIn(text)) return Route.Call("lanterna", JSONObject().put("ligar", true))
        if (BATTERY.containsMatchIn(text) && !Regex("\\b(economia|modo)\\b").containsMatchIn(text)) {
            return Route.Call("status_celular", JSONObject())
        }
        if (TIMER.containsMatchIn(text)) {
            duration(text)?.let { return Route.Call("timer", JSONObject().put("segundos", it)) }
        }
        if (ALARM.containsMatchIn(text)) {
            clock(text)?.let { (h, m) -> return Route.Call("alarme", JSONObject().put("hora", h).put("minuto", m)) }
        }
        if (VOLUME.containsMatchIn(text)) volume(text)?.let { return Route.Call("volume", JSONObject().put("nivel", it)) }
        return null
    }

    fun timeSentence(cal: Calendar): String {
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        val hm = "%d:%02d".format(h, m)
        return if (h == 1) "É $hm." else "São $hm."
    }

    fun dateSentence(cal: Calendar): String {
        val wd = WEEKDAYS[cal.get(Calendar.DAY_OF_WEEK) - 1]
        return "Hoje é $wd, ${cal.get(Calendar.DAY_OF_MONTH)} de ${MONTHS[cal.get(Calendar.MONTH)]} de ${cal.get(Calendar.YEAR)}."
    }

    /** "6 e meia", "7:15", "7 horas", "meio dia", "8 da noite" -> (hour, minute). */
    fun clock(text: String): Pair<Int, Int>? {
        if (Regex("\\bmeio dia\\b").containsMatchIn(text)) return 12 to (if (Regex("\\bmeio dia e meia\\b").containsMatchIn(text)) 30 else 0)
        if (Regex("\\bmeia noite\\b").containsMatchIn(text)) return 0 to (if (Regex("\\bmeia noite e meia\\b").containsMatchIn(text)) 30 else 0)
        val candidates = Regex("\\b(as |para |pra |a )?(\\d{1,2})(?:\\s*(?::|h|horas?)\\s*(\\d{1,2})?)?(?:\\s+e\\s+(meia|\\d{1,2})(?:\\s+minutos?)?)?\\b")
            .findAll(text)
            .filter { it.groupValues[2].toInt() in 0..23 }
            // "1 alarme" is the article "um", not a time.
            .filterNot { Regex("^\\s*(alarme|despertador)").containsMatchIn(text.substring(it.range.last + 1)) }
            .toList()
        val m = candidates.firstOrNull { it.groupValues[1].isNotEmpty() } ?: candidates.firstOrNull() ?: return null
        var h = m.groupValues[2].toInt()
        val minute = when {
            m.groupValues[3].isNotEmpty() -> m.groupValues[3].toInt()
            m.groupValues[4] == "meia" -> 30
            m.groupValues[4].isNotEmpty() -> m.groupValues[4].toInt()
            else -> 0
        }
        if (minute !in 0..59) return null
        if (h in 1..11 && Regex("\\b(da tarde|da noite)\\b").containsMatchIn(text)) h += 12
        if (h == 12 && Regex("\\b(da madrugada|da noite)\\b").containsMatchIn(text)) h = 0
        return h to minute
    }

    /** "5 minutos", "meia hora", "1 hora e 30 minutos", "90 segundos" -> seconds. */
    fun duration(text: String): Int? {
        var total = 0
        var found = false
        if (Regex("\\bmeia hora\\b").containsMatchIn(text)) {
            total += 1800
            found = true
        }
        for (m in Regex("(\\d+)\\s*(segundos?|minutos?|min|horas?|h)\\b").findAll(text)) {
            val n = m.groupValues[1].toInt()
            total += when {
                m.groupValues[2].startsWith("seg") -> n
                m.groupValues[2].startsWith("min") -> n * 60
                else -> n * 3600
            }
            found = true
        }
        if (Regex("\\be meia\\b").containsMatchIn(text) && Regex("\\bhoras?\\b").containsMatchIn(text)) total += 1800
        return if (found && total in 1..86_400) total else null
    }

    /** Level 0..15 from "volume 10", "volume no máximo", "volume em 50 por cento". */
    fun volume(text: String): Int? {
        if (Regex("\\b(maximo|tudo|alto ao maximo)\\b").containsMatchIn(text)) return 15
        if (Regex("\\b(minimo|mudo|zero|sem som)\\b").containsMatchIn(text)) return 0
        val m = Regex("\\b(\\d{1,3})\\s*(por cento|%)?").find(text) ?: return null
        val n = m.groupValues[1].toInt()
        return when {
            m.groupValues[2].isNotEmpty() || n > 15 -> (n.coerceIn(0, 100) * 15 + 50) / 100
            else -> n
        }
    }
}
