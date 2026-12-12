package com.openjarvis.jarvis.core

import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Internet for the phone's own model, with no account and no key:
 * DuckDuckGo for searches (Wikipedia when it refuses), any page as plain
 * text, and Open-Meteo for the weather. Results are kept short because the
 * local model has a small context.
 */
class Web(private val http: Http, private val enabled: () -> Boolean = { true }) {

    data class Result(val title: String, val url: String, val snippet: String)

    fun search(query: String): String {
        check()
        val q = query.trim().ifEmpty { throw ToolError("Falta o que pesquisar.") }
        val found = runCatching { duckDuckGo(q) }.getOrDefault(emptyList()).ifEmpty { runCatching { wikipedia(q) }.getOrDefault(emptyList()) }
        if (found.isEmpty()) throw ToolError("Não achei nada na internet sobre \"$q\" (ou a internet está fora).")
        return found.take(MAX_RESULTS).mapIndexed { i, r -> "${i + 1}. ${r.title} (${host(r.url)}): ${r.snippet}" }
            .joinToString("\n").take(MAX_CHARS)
    }

    fun page(url: String): String {
        check()
        val u = url.trim()
        if (!u.startsWith("https://") && !u.startsWith("http://")) throw ToolError("Isso não é um endereço de site.")
        val r = http.request("GET", u, HEADERS, null)
        if (r.status >= 400) throw ToolError("O site respondeu com erro ${r.status}.")
        return stripHtml(r.body).take(MAX_PAGE).ifBlank { throw ToolError("A página não tem texto que eu consiga ler.") }
    }

    /** Current weather and the next two days for a city, or for [lat]/[lon] when the city is blank. */
    fun weather(city: String?, lat: Double? = null, lon: Double? = null): String {
        check()
        var place = city?.trim().orEmpty()
        var la = lat
        var lo = lon
        if (place.isNotEmpty()) {
            val g = http.request("GET", "https://geocoding-api.open-meteo.com/v1/search?count=1&language=pt&name=" + enc(place), HEADERS, null)
            val first = runCatching { JSONObject(g.body).getJSONArray("results").getJSONObject(0) }.getOrNull()
                ?: throw ToolError("Não achei a cidade \"$place\".")
            la = first.getDouble("latitude")
            lo = first.getDouble("longitude")
            place = listOfNotNull(first.optString("name").ifBlank { null }, first.optString("admin1").ifBlank { null }).joinToString(", ")
        }
        if (la == null || lo == null) throw ToolError("Diga a cidade (ou permita a localização) para eu ver o tempo.")
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$la&longitude=$lo" +
            "&current=temperature_2m,apparent_temperature,weather_code" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=3"
        val r = http.request("GET", url, HEADERS, null)
        if (r.status >= 400) throw ToolError("O serviço do tempo não respondeu.")
        return weatherSentence(JSONObject(r.body), place.ifBlank { "aqui" })
    }

    private fun check() {
        if (!enabled()) throw ToolError("A internet do Jarvis está desligada. Ligue em Menu › Internet e VPN.")
    }

    private fun duckDuckGo(q: String): List<Result> {
        val r = http.request("GET", "https://html.duckduckgo.com/html/?kl=br-pt&q=" + enc(q), HEADERS, null)
        return if (r.status >= 400) emptyList() else parseDuckDuckGo(r.body)
    }

    private fun wikipedia(q: String): List<Result> {
        val r = http.request(
            "GET",
            "https://pt.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=$MAX_RESULTS&srsearch=" + enc(q),
            HEADERS, null,
        )
        return if (r.status >= 400) emptyList() else parseWikipedia(r.body)
    }

    companion object {
        const val MAX_RESULTS = 5
        const val MAX_CHARS = 1800
        const val MAX_PAGE = 2500
        private val HEADERS = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 14) JarvisAndroid/4.0",
            "Accept-Language" to "pt-BR,pt;q=0.9",
        )

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        fun host(url: String) = Regex("^https?://(?:www\\.)?([^/:?#]+)").find(url)?.groupValues?.get(1) ?: url

        /** Results of html.duckduckgo.com: titles, real links (unwrapped from /l/?uddg=) and snippets. */
        fun parseDuckDuckGo(html: String): List<Result> {
            val out = mutableListOf<Result>()
            val anchors = Regex("<a\\b([^>]*\\bclass=\"[^\"]*result__a[^\"]*\"[^>]*)>([\\s\\S]*?)</a>").findAll(html).toList()
            for ((i, a) in anchors.withIndex()) {
                val href = Regex("\\bhref=\"([^\"]+)\"").find(a.groupValues[1])?.groupValues?.get(1) ?: continue
                val url = realUrl(unescape(href)) ?: continue
                if (url.contains("duckduckgo.com/y.js")) continue // ads
                val end = if (i + 1 < anchors.size) anchors[i + 1].range.first else html.length
                val rest = html.substring(a.range.last + 1, end)
                val snippet = Regex("class=\"[^\"]*result__snippet[^\"]*\"[^>]*>([\\s\\S]*?)</(?:a|div|td)>").find(rest)?.groupValues?.get(1).orEmpty()
                out.add(Result(clean(a.groupValues[2]), url, clean(snippet)))
            }
            return out.filter { it.title.isNotBlank() }
        }

        private fun realUrl(href: String): String? {
            val full = if (href.startsWith("//")) "https:$href" else href
            Regex("[?&]uddg=([^&]+)").find(full)?.let { return URLDecoder.decode(it.groupValues[1], "UTF-8") }
            return full.takeIf { it.startsWith("http") }
        }

        fun parseWikipedia(json: String): List<Result> {
            val list = JSONObject(json).optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
            return (0 until list.length()).map {
                val o = list.getJSONObject(it)
                val title = o.optString("title")
                Result(title, "https://pt.wikipedia.org/wiki/" + title.replace(' ', '_'), clean(o.optString("snippet")))
            }
        }

        /** Page text without scripts, styles, menus and tags. */
        fun stripHtml(html: String): String {
            var s = html
            for (tag in listOf("script", "style", "noscript", "svg", "nav", "footer", "header", "form")) {
                s = s.replace(Regex("<$tag\\b[\\s\\S]*?</$tag>", RegexOption.IGNORE_CASE), " ")
            }
            s = s.replace(Regex("<!--[\\s\\S]*?-->"), " ")
                .replace(Regex("<(br|/p|/div|/li|/h[1-6]|/tr)\\b[^>]*>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), " ")
            return unescape(s).lines().map { it.replace(Regex("[ \\t\\u00a0]+"), " ").trim() }.filter { it.length > 1 }.joinToString("\n")
        }

        private fun clean(s: String) = unescape(s.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()

        fun unescape(s: String): String = s
            .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toInt(16).toChar().toString() }
            .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toInt().toChar().toString() }
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&nbsp;", " ").replace("&ndash;", "–").replace("&mdash;", "—").replace("&hellip;", "…").replace("&amp;", "&")

        /** "Recife agora: 28 graus, parcialmente nublado (sensação 31). Amanhã: ..." */
        fun weatherSentence(o: JSONObject, place: String): String {
            val br = Locale.forLanguageTag("pt-BR")
            val sb = StringBuilder()
            o.optJSONObject("current")?.let { c ->
                sb.append("$place agora: ${c.getDouble("temperature_2m").roundToInt()} graus, ${sky(c.optInt("weather_code"))}")
                if (c.has("apparent_temperature")) sb.append(" (sensação de ${c.getDouble("apparent_temperature").roundToInt()})")
                sb.append(". ")
            }
            o.optJSONObject("daily")?.let { d ->
                val names = listOf("Hoje", "Amanhã", "Depois de amanhã")
                val max = d.getJSONArray("temperature_2m_max")
                val min = d.getJSONArray("temperature_2m_min")
                val rain = d.optJSONArray("precipitation_probability_max")
                val code = d.optJSONArray("weather_code")
                for (i in 0 until minOf(3, max.length())) {
                    sb.append("${names[i]}: ")
                    code?.let { sb.append(sky(it.optInt(i))).append(", ") }
                    sb.append("de ${min.getDouble(i).roundToInt()} a ${max.getDouble(i).roundToInt()} graus")
                    rain?.takeIf { !it.isNull(i) }?.let { sb.append(", ${it.getInt(i)}% de chance de chuva") }
                    sb.append(". ")
                }
            }
            return sb.toString().trim().replaceFirstChar { it.titlecase(br) }
        }

        /** WMO weather codes, in Portuguese. */
        fun sky(code: Int): String = when (code) {
            0 -> "céu limpo"
            1 -> "quase sem nuvens"
            2 -> "parcialmente nublado"
            3 -> "nublado"
            45, 48 -> "com neblina"
            51, 53, 55, 56, 57 -> "garoa"
            61, 63, 66 -> "chuva"
            65, 67 -> "chuva forte"
            71, 73, 75, 77 -> "neve"
            80, 81 -> "pancadas de chuva"
            82 -> "pancadas fortes de chuva"
            85, 86 -> "pancadas de neve"
            95 -> "trovoadas"
            96, 99 -> "trovoadas com granizo"
            else -> "tempo variável"
        }
    }
}
