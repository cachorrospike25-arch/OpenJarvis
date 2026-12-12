package com.openjarvis.jarvis

import com.openjarvis.jarvis.core.Http
import com.openjarvis.jarvis.core.HttpResponse
import com.openjarvis.jarvis.core.Login
import com.openjarvis.jarvis.core.Logins
import com.openjarvis.jarvis.core.Prompt
import com.openjarvis.jarvis.core.Router
import com.openjarvis.jarvis.core.ToolError
import com.openjarvis.jarvis.core.Web
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Version 4.0: internet, VPN, logins and the user's own rules. */
class V4Test {

    private val ddgHtml = """
<div class="result results_links results_links_deep web-result ">
 <div class="links_main links_deep result__body">
  <h2 class="result__title">
   <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fpt.wikipedia.org%2Fwiki%2FRecife&amp;rut=abc">Recife &ndash; <b>Wikipédia</b></a>
  </h2>
  <a class="result__snippet" href="//duckduckgo.com/l/?uddg=x">O <b>Recife</b> é a capital de Pernambuco &amp; fica no Nordeste.</a>
 </div>
</div>
<div class="result results_links web-result">
  <h2 class="result__title"><a class="result__a" href="https://www.recife.pe.gov.br/">Prefeitura do Recife</a></h2>
  <div class="result__snippet">Site oficial da prefeitura.</div>
</div>
""".trimIndent()

    private class FakeHttp(val answer: (String) -> HttpResponse) : Http {
        val urls = mutableListOf<String>()
        override fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
            urls.add(url)
            return answer(url)
        }
    }

    @Test
    fun duckDuckGoResultsAreParsed() {
        val r = Web.parseDuckDuckGo(ddgHtml)
        assertEquals(2, r.size)
        assertEquals("https://pt.wikipedia.org/wiki/Recife", r[0].url)
        assertEquals("Recife – Wikipédia", r[0].title)
        assertEquals("O Recife é a capital de Pernambuco & fica no Nordeste.", r[0].snippet)
        assertEquals("https://www.recife.pe.gov.br/", r[1].url)
        assertEquals("Site oficial da prefeitura.", r[1].snippet)
    }

    @Test
    fun searchFallsBackToWikipedia() {
        val http = FakeHttp { url ->
            if (url.contains("duckduckgo")) HttpResponse(403, emptyMap(), "bloqueado")
            else HttpResponse(200, emptyMap(), """{"query":{"search":[{"title":"Recife","snippet":"O <span class=\"searchmatch\">Recife</span> é um município"}]}}""")
        }
        val out = Web(http).search("recife")
        assertTrue(out, out.startsWith("1. Recife (pt.wikipedia.org): O Recife é um município"))
        assertEquals(2, http.urls.size)
    }

    @Test
    fun internetOffIsRespected() {
        val http = FakeHttp { fail("não devia chamar a internet"); HttpResponse(500, emptyMap(), "") }
        try {
            Web(http) { false }.search("teste")
            fail("devia recusar")
        } catch (e: ToolError) {
            assertTrue(e.message!!.contains("desligada"))
        }
    }

    @Test
    fun weatherSentence() {
        val http = FakeHttp { url ->
            if (url.contains("geocoding")) {
                HttpResponse(200, emptyMap(), """{"results":[{"name":"Recife","admin1":"Pernambuco","latitude":-8.05,"longitude":-34.88}]}""")
            } else {
                HttpResponse(
                    200, emptyMap(),
                    """{"current":{"temperature_2m":28.4,"apparent_temperature":31.2,"weather_code":2},
                       "daily":{"weather_code":[3,61,0],"temperature_2m_max":[30.1,29.6,31],"temperature_2m_min":[24.2,23.8,24],"precipitation_probability_max":[20,80,null]}}""",
                )
            }
        }
        val s = Web(http).weather("recife")
        assertTrue(s, s.startsWith("Recife, Pernambuco agora: 28 graus, parcialmente nublado (sensação de 31)."))
        assertTrue(s, s.contains("Amanhã: chuva, de 24 a 30 graus, 80% de chance de chuva."))
        assertTrue(s, s.contains("Depois de amanhã: céu limpo, de 24 a 31 graus."))
        assertTrue(http.urls[1].contains("latitude=-8.05"))
    }

    @Test
    fun pageTextHasNoScriptsOrTags() {
        val t = Web.stripHtml("<html><head><style>p{}</style><script>alert(1)</script></head><body><nav>menu</nav><h1>Título</h1><p>Olá&nbsp;mundo &amp; cia</p></body></html>")
        assertEquals("Título\nOlá mundo & cia", t)
    }

    @Test
    fun routerFastPaths() {
        fun call(s: String) = Router.route(s) as? Router.Route.Call
        assertEquals("quem ganhou o jogo", (Router.route("Jarvis, pesquisa na internet quem ganhou o jogo?") as Router.Route.Search).query)
        assertEquals("previsão do tempo em Recife", (Router.route("pesquise previsão do tempo em Recife") as Router.Route.Search).query)
        assertEquals("ligar", call("liga a VPN")!!.args.getString("acao"))
        assertEquals("desligar", call("desliga a vpn")!!.args.getString("acao"))
        assertEquals("status", call("a vpn está ligada?")!!.args.getString("acao"))
        assertEquals("instagram", call("faz login no Instagram")!!.args.getString("app"))
        assertEquals("banco do brasil", call("entra no banco do brasil com meu login")!!.args.getString("app"))
        assertEquals("nubank", call("abre o nubank com a minha senha")!!.args.getString("app"))
        val w = call("vai chover hoje em recife")!!
        assertEquals("previsao_tempo", w.tool)
        assertEquals("recife", w.args.getString("cidade"))
        assertFalse(call("como está o tempo hoje")!!.args.has("cidade"))
        // Not every "entra"/"procura" is a login or a web search.
        assertNull(Router.route("entra em contato com o João"))
        assertNull(Router.route("procura o contato da Maria"))
    }

    @Test
    fun loginMatching() {
        val all = listOf(Login(1, "Instagram", null, "eu", "x"), Login(2, "Banco do Brasil", null, "eu", "y"), Login(3, "X", null, "eu", "z"))
        assertEquals(1L, Logins.match(all, "instagram")!!.id)
        assertEquals(1L, Logins.match(all, "o insta")!!.id)
        assertEquals(2L, Logins.match(all, "banco do brasil")!!.id)
        assertEquals(3L, Logins.match(all, "x")!!.id)
        assertNull(Logins.match(all, "nubank"))
    }

    @Test
    fun userRulesReplaceTheDefaultButKeepTheProtocol() {
        val mine = Prompt.system(emptyList(), listOf("Mora em Recife."), "Você é a Sexta. Fale gírias de Recife.")
        assertTrue(mine.startsWith("Você é a Sexta. Fale gírias de Recife."))
        assertFalse(mine.contains(Prompt.DEFAULT_RULES))
        assertTrue(mine.contains("responda SEMPRE com um único JSON"))
        assertTrue(mine.contains("- Mora em Recife."))
        assertTrue(Prompt.system(emptyList(), emptyList(), null).startsWith(Prompt.DEFAULT_RULES))
        assertTrue(Prompt.system(emptyList(), emptyList(), "   ").startsWith(Prompt.DEFAULT_RULES))
        assertTrue(JSONObject().put("a", 1).has("a"))
    }

    private fun zip(vararg entries: Pair<String, String>): java.io.ByteArrayInputStream {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use { z ->
            for ((name, body) in entries) {
                z.putNextEntry(java.util.zip.ZipEntry(name))
                z.write(body.toByteArray())
                z.closeEntry()
            }
        }
        return java.io.ByteArrayInputStream(bytes.toByteArray())
    }

    @Test
    fun builtInVoiceUnpacksWithoutTopFolder() {
        val root = kotlin.io.path.createTempDirectory("vosk").toFile()
        val dest = java.io.File(root, "vosk-pt")
        com.openjarvis.jarvis.llm.Files.installVosk(zip("vosk-model/am/final.mdl" to "x", "vosk-model/conf/mfcc.conf" to "y"), dest)
        assertTrue(java.io.File(dest, "am/final.mdl").exists())
        assertTrue(java.io.File(dest, "conf/mfcc.conf").exists())
        assertFalse(java.io.File(root, "vosk-pt.tmp").exists())
        try {
            com.openjarvis.jarvis.llm.Files.installVosk(zip("m/../../fora.txt" to "x"), java.io.File(root, "outro"))
            fail("zip com caminho para fora deveria falhar")
        } catch (e: java.io.IOException) {
            assertFalse(java.io.File(root.parentFile, "fora.txt").exists())
        }
        root.deleteRecursively()
    }
}
