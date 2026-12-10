package com.openjarvis.jarvis

import com.openjarvis.jarvis.core.Numbers
import com.openjarvis.jarvis.core.Router
import com.openjarvis.jarvis.core.Text
import com.openjarvis.jarvis.core.YesNo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class TextAndRouterTest {

    @Test
    fun yesNoParsing() {
        for (yes in listOf("sim", "Sim, pode ligar.", "pode", "claro que sim", "confirmo", "ok", "beleza, manda", "s", "pode sim")) {
            assertEquals(yes, YesNo.Answer.YES, YesNo.parse(yes))
        }
        for (no in listOf("não", "nao", "cancela", "não, espera", "n", "negativo", "sim... não, cancela", "pode não")) {
            assertEquals(no, YesNo.Answer.NO, YesNo.parse(no))
        }
        for (unclear in listOf("", null, "hã?", "o quê", "talvez amanhã")) {
            assertEquals(unclear.toString(), YesNo.Answer.UNCLEAR, YesNo.parse(unclear))
        }
        // "para" ("for") must not be read as "pare" (stop).
        assertEquals(YesNo.Answer.YES, YesNo.parse("sim, pode ligar para ela"))
    }

    @Test
    fun wakeWordIsStripped() {
        assertEquals("que horas são?", Text.stripWakeWord("Ei Jarvis, que horas são?"))
        assertEquals("liga a lanterna", Text.stripWakeWord("jarvis liga a lanterna"))
        assertEquals("ligação perdida", Text.stripWakeWord("Hey Jarvis: ligação perdida"))
        assertEquals("bom dia", Text.stripWakeWord("bom dia"))
    }

    @Test
    fun speakableHasNoMarkdown() {
        assertEquals("Olha o link ok", Text.speakable("**Olha** o [link](https://x.com) ok"))
        assertEquals("Pronto", Text.speakable("Pronto 🚀"))
    }

    @Test
    fun portugueseNumbers() {
        assertEquals("6 e meia", Numbers.digitize("seis e meia"))
        assertEquals("25 minutos", Numbers.digitize("vinte e cinco minutos"))
        assertEquals("as 21 horas", Numbers.digitize("às vinte e uma horas"))
        assertEquals("115", Numbers.digitize("cento e quinze"))
        assertEquals("100", Numbers.digitize("cem"))
        assertEquals("volume 10", Numbers.digitize("volume dez"))
    }

    private fun at(h: Int, m: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 10, h, m, 0)
    }.timeInMillis

    private fun call(text: String) = Router.route(text, at(14, 5)) as? Router.Route.Call

    @Test
    fun fastPathAnswersTimeAndDate() {
        assertEquals(Router.Route.Answer("São 14:05."), Router.route("Jarvis, que horas são?", at(14, 5)))
        assertEquals(Router.Route.Answer("É 1:30."), Router.route("que horas são", at(1, 30)))
        assertEquals(Router.Route.Answer("Hoje é quinta-feira, 10 de dezembro de 2026."), Router.route("que dia é hoje", at(9, 0)))
    }

    @Test
    fun fastPathPhoneCommands() {
        assertEquals("lanterna", call("liga a lanterna")!!.tool)
        assertEquals(true, call("acende a lanterna por favor")!!.args.getBoolean("ligar"))
        assertEquals(false, call("desliga a lanterna")!!.args.getBoolean("ligar"))
        assertEquals("status_celular", call("como está a bateria?")!!.tool)

        val alarm = call("coloca um alarme para as seis e meia")!!
        assertEquals("alarme", alarm.tool)
        assertEquals(6, alarm.args.getInt("hora"))
        assertEquals(30, alarm.args.getInt("minuto"))
        val night = call("me acorda às oito da noite")!!.args
        assertEquals(20, night.getInt("hora"))
        assertEquals(0, call("alarme meia noite")!!.args.getInt("hora"))
        assertEquals(7, call("alarme 7:15")!!.args.getInt("hora"))
        assertEquals(15, call("alarme 7:15")!!.args.getInt("minuto"))

        assertEquals(300, call("timer de cinco minutos")!!.args.getInt("segundos"))
        assertEquals(1800, call("me avisa em meia hora")!!.args.getInt("segundos"))
        assertEquals(5400, call("temporizador de uma hora e meia")!!.args.getInt("segundos"))

        assertEquals(10, call("volume dez")!!.args.getInt("nivel"))
        assertEquals(15, call("volume no máximo")!!.args.getInt("nivel"))
        assertEquals(8, call("volume em 50 por cento")!!.args.getInt("nivel"))
        assertTrue(Router.route("nova conversa") is Router.Route.NewConversation)
    }

    @Test
    fun otherRequestsGoToTheModel() {
        assertNull(Router.route("qual a capital da França?"))
        assertNull(Router.route("liga pra minha mãe"))
        assertNull(Router.route("me conta uma piada"))
        assertNull(Router.route("coloca um alarme"))
    }
}
