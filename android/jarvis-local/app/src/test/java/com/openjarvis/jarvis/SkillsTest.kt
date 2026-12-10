package com.openjarvis.jarvis

import com.openjarvis.jarvis.core.Gate
import com.openjarvis.jarvis.core.Grammar
import com.openjarvis.jarvis.core.InMemorySkillStorage
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.Param
import com.openjarvis.jarvis.core.Permission
import com.openjarvis.jarvis.core.SkillBook
import com.openjarvis.jarvis.core.SkillStatus
import com.openjarvis.jarvis.core.Skills
import com.openjarvis.jarvis.core.Step
import com.openjarvis.jarvis.core.ToolRegistry
import com.openjarvis.jarvis.core.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SkillsTest {
    private val gate = Gate(MemoryLog())
    private val tools = ToolRegistry().apply {
        add(CountingTool("agenda", Kind.READ, params = listOf(Param("dias", "integer"))))
        add(CountingTool("lanterna", Kind.ACT, params = listOf(Param("ligar", "boolean"))))
        add(CountingTool("ligar", Kind.ACT, confirm = true, params = listOf(Param("numero", "string", required = true))))
        add(CountingTool("casa_luz", Kind.ACT, connector = connector(Permission.READ_AND_ACT)))
        add(CountingTool("abrir", Kind.ACT, params = listOf(Param("app_ou_link", "string", required = true))))
    }

    private fun check(json: String) = Skills.check(json, tools, gate)

    private val good = """
        {"nome": "Bom dia", "gatilho": {"tipo": "horario", "valor": "07:00", "dias": "uteis"},
         "passos": [{"dizer": "Bom dia!"}, {"ferramenta": "agenda", "args": {"dias": 1}},
                    {"ferramenta": "casa_luz", "args": {}}]}
    """

    @Test
    fun validSkillIsAcceptedAndExplained() {
        val c = check(good)
        assertTrue(c.errors.toString(), c.ok)
        val skill = c.skill!!
        assertEquals(Trigger("horario", "07:00", "uteis"), skill.trigger)
        assertEquals(3, skill.steps.size)
        // The connector action asks for confirmation even though the recipe did not say so.
        assertTrue((skill.steps[2] as Step.Use).confirm)
        val text = Skills.explain(skill, tools)
        assertTrue(text, text.startsWith("Quando: de segunda a sexta às 07:00."))
        assertTrue(text, text.contains("pergunta se pode e, se você disser sim, fazer casa_luz no Agenda Web"))
    }

    @Test
    fun rejectsAnythingThatIsNotARecipe() {
        assertFalse(check("""{"nome": "x", "gatilho": {"tipo": "frase", "valor": "oi oi"}, "passos": [{"dizer": "a"}], "codigo": "rm -rf /"}""").ok)
        assertFalse(check("""{"nome": "x", "gatilho": {"tipo": "frase", "valor": "oi oi"}, "passos": [{"baixar": "https://x.com/a.apk"}]}""").ok)
        assertFalse(check("""{"nome": "x", "gatilho": {"tipo": "frase", "valor": "oi oi"}, "passos": [{"ferramenta": "shell", "args": {}}]}""").ok)
        assertFalse(check("not json").ok)
    }

    @Test
    fun reportsClearErrors() {
        val c = check("""{"nome": "", "gatilho": {"tipo": "horario", "valor": "25:00"}, "passos": []}""")
        assertFalse(c.ok)
        assertTrue(c.errors.toString(), c.errors.any { it.contains("nome") })
        assertTrue(c.errors.toString(), c.errors.any { it.contains("horário inválido") })
        assertTrue(c.errors.toString(), c.errors.any { it.contains("pelo menos um passo") })
    }

    @Test
    fun actionsCannotSkipConfirmation() {
        val c = check("""{"nome": "x", "gatilho": {"tipo": "evento", "valor": "carregador_conectado"}, "passos": [{"ferramenta": "ligar", "args": {"numero": "190"}, "confirmar": false}]}""")
        assertFalse(c.ok)
        assertTrue(c.errors.toString(), c.errors.single().contains("sempre pede confirmação"))
    }

    @Test
    fun checksToolArgumentsAndLinks() {
        assertFalse(check("""{"nome": "x", "gatilho": {"tipo": "frase", "valor": "oi oi"}, "passos": [{"ferramenta": "agenda", "args": {"dias": "um"}}]}""").ok)
        assertFalse(check("""{"nome": "x", "gatilho": {"tipo": "frase", "valor": "oi oi"}, "passos": [{"ferramenta": "abrir", "args": {"app_ou_link": "javascript:alert(1)"}}]}""").ok)
        assertFalse(check("""{"nome": "x", "gatilho": {"tipo": "frase", "valor": "oi oi"}, "passos": [{"ferramenta": "${Grammar.SKILL_TOOL}", "args": {}}]}""").ok)
        assertFalse(check("""{"nome": "x", "gatilho": {"tipo": "evento", "valor": "chegou_sms"}, "passos": [{"dizer": "a"}]}""").ok)
    }

    @Test
    fun versionsApprovalAndUndo() {
        val book = SkillBook(InMemorySkillStorage()) { 1L }
        val v1 = book.propose(good)
        assertTrue(book.running().isEmpty())
        assertTrue(book.approve(v1.skillId, 1))
        assertEquals(1, book.running().single().version)

        val v2 = book.propose(good.replace("07:00", "08:00"), v1.skillId)
        assertEquals(2, v2.version)
        assertEquals("pending changes do not replace the approved version", 1, book.running().single().version)
        book.approve(v1.skillId, 2)
        assertEquals(2, book.running().single().version)

        assertTrue(book.undo(v1.skillId))
        assertEquals("undo goes back to the previous approved version", 1, book.running().single().version)
        assertEquals(SkillStatus.UNDONE, book.history(v1.skillId).first().status)

        book.setPaused(v1.skillId, true)
        assertTrue(book.running().isEmpty())
        book.setPaused(v1.skillId, false)
        assertFalse(book.approve(v1.skillId, 1))
        book.delete(v1.skillId)
        assertTrue(book.history(v1.skillId).isEmpty())
    }

    @Test
    fun timeTriggers() {
        val wed = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 9, 7, 30, 0); set(Calendar.MILLISECOND, 0) }
        val next = Calendar.getInstance().apply { timeInMillis = Skills.nextTime(Trigger("horario", "07:00", "uteis"), wed.timeInMillis)!! }
        assertEquals(Calendar.THURSDAY, next.get(Calendar.DAY_OF_WEEK))
        assertEquals(7, next.get(Calendar.HOUR_OF_DAY))
        val weekend = Calendar.getInstance().apply { timeInMillis = Skills.nextTime(Trigger("horario", "09:15", "fim_de_semana"), wed.timeInMillis)!! }
        assertEquals(Calendar.SATURDAY, weekend.get(Calendar.DAY_OF_WEEK))
        assertNull(Skills.nextTime(Trigger("frase", "oi oi"), wed.timeInMillis))
    }

    @Test
    fun phraseTriggers() {
        val t = Trigger("frase", "modo cinema")
        assertTrue(Skills.matchesPhrase(t, "Jarvis, modo cinema"))
        assertTrue(Skills.matchesPhrase(t, "ativa o modo cinema"))
        assertFalse(Skills.matchesPhrase(t, "cinema"))
        assertFalse(Skills.matchesPhrase(Trigger("frase", "luz"), "desliga a luz da sala"))
    }
}
