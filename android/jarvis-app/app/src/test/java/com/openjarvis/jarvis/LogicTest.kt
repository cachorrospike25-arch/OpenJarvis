package com.openjarvis.jarvis

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {

    @Test
    fun yesAndNo() {
        listOf("sim", "Sim, pode", "pode mandar", "claro", "ok").forEach { assertTrue(it, Logic.isYes(it)) }
        listOf(null, "", "não", "sim, não, espera", "talvez").forEach { assertFalse("$it", Logic.isYes(it)) }
    }

    @Test
    fun wakeWordIsOptional() {
        assertEquals("que horas são?", Logic.stripWakeWord("Jarvis, que horas são?"))
        assertEquals("liga pra mãe", Logic.stripWakeWord("ei Jarbas liga pra mãe"))
        assertEquals("", Logic.stripWakeWord("Olá, Jarvis!"))
        assertEquals("abre o Spotify", Logic.stripWakeWord("abre o Spotify"))
        assertEquals("jarvisson", Logic.stripWakeWord("jarvisson"))
    }

    @Test
    fun sleepAndNewConversation() {
        assertTrue(Logic.isSleep("Obrigado!"))
        assertTrue(Logic.isSleep("pode dormir"))
        assertFalse(Logic.isSleep("obrigado pela ajuda com o texto"))
        assertTrue(Logic.isNewConversation("Nova conversa."))
    }

    @Test
    fun speakableAndDisplayable() {
        assertEquals("Pronto! Veja aqui e o link x", Logic.speakable("**Pronto!** Veja [aqui](https://x.com) e https://a.b/c `x`"))
        assertEquals("Título\nTexto forte", Logic.displayable("## Título\nTexto **forte**"))
    }

    @Test
    fun numbers() {
        assertEquals("+5511999998888", Logic.normalizeNumber("+55 (11) 99999-8888"))
        assertEquals("11999998888", Logic.normalizeNumber("11 99999 8888"))
        listOf("", "abc", "11; rm -rf /", "12").forEach {
            try {
                Logic.normalizeNumber(it)
                throw AssertionError("accepted $it")
            } catch (expected: ToolError) {
            }
        }
    }

    @Test
    fun echoKeepsEverythingWithoutFallback() {
        val content = JSONArray()
            .put(JSONObject().put("type", "thinking").put("thinking", "").put("signature", "s"))
            .put(JSONObject().put("type", "tool_use").put("id", "t1"))
        assertEquals(content.toString(), Logic.echoContent(content).toString())
    }

    @Test
    fun echoDropsBlocksOfTheDecliningModel() {
        val content = JSONArray()
            .put(JSONObject().put("type", "thinking").put("signature", "a"))
            .put(JSONObject().put("type", "tool_use").put("id", "old"))
            .put(JSONObject().put("type", "text").put("text", "oi"))
            .put(JSONObject().put("type", "fallback"))
            .put(JSONObject().put("type", "tool_use").put("id", "new"))
        val types = Logic.echoContent(content).let { out -> (0 until out.length()).map { out.getJSONObject(it).getString("type") } }
        assertEquals(listOf("text", "fallback", "tool_use"), types)
    }

    @Test
    fun confirmationQuestion() {
        assertEquals(
            "ligar para +5511999998888",
            Logic.describeAction("ligar", JSONObject().put("numero", "+5511999998888")),
        )
    }
}
