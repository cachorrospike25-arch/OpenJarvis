package com.openjarvis.jarvis

import com.openjarvis.jarvis.core.Brain
import com.openjarvis.jarvis.core.ChatModel
import com.openjarvis.jarvis.core.Gate
import com.openjarvis.jarvis.core.InMemoryMemoryStore
import com.openjarvis.jarvis.core.InMemorySkillStorage
import com.openjarvis.jarvis.core.JarvisTools
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.Param
import com.openjarvis.jarvis.core.Permission
import com.openjarvis.jarvis.core.Role
import com.openjarvis.jarvis.core.SkillBook
import com.openjarvis.jarvis.core.ToolRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GateAndBrainTest {
    private val log = MemoryLog()
    private val gate = Gate(log) { 1000L }

    // ---------------------------------------------------- connector permissions

    @Test
    fun readOnlyConnectorCannotAct() {
        val act = CountingTool("agenda_criar", Kind.ACT, connector = connector(Permission.READ_ONLY))
        val talk = FakeConversation(answer = true)
        val r = gate.execute(act, JSONObject(), talk)
        assertEquals(Gate.Outcome.BLOCKED, r.outcome)
        assertEquals(0, act.runs)
        assertTrue(talk.questions.isEmpty())
        assertTrue(r.text.contains("só ler"))
        assertEquals("bloqueado", log.entries.single().result)
    }

    @Test
    fun readOnlyConnectorCanRead() {
        val read = CountingTool("agenda_ler", Kind.READ, connector = connector(Permission.READ_ONLY))
        val talk = FakeConversation(answer = false)
        assertEquals(Gate.Outcome.DONE, gate.execute(read, JSONObject(), talk).outcome)
        assertEquals(1, read.runs)
        assertTrue("reading needs no confirmation", talk.questions.isEmpty())
    }

    @Test
    fun switchedOffConnectorDoesNothing() {
        val read = CountingTool("agenda_ler", Kind.READ, connector = connector(Permission.READ_AND_ACT, enabled = false))
        assertEquals(Gate.Outcome.BLOCKED, gate.execute(read, JSONObject(), FakeConversation(true)).outcome)
        assertEquals(0, read.runs)
    }

    // ------------------------------------------------ confirmation before acting

    @Test
    fun connectorActionWaitsForYes() {
        val act = CountingTool("agenda_criar", Kind.ACT, connector = connector(Permission.READ_AND_ACT))
        val talk = FakeConversation(answer = false)
        assertEquals(Gate.Outcome.CANCELLED, gate.execute(act, JSONObject(), talk).outcome)
        assertEquals(0, act.runs)
        assertEquals("Posso fazer agenda_criar (no Agenda Web)?", talk.questions.single())

        talk.answer = true
        assertEquals(Gate.Outcome.DONE, gate.execute(act, JSONObject(), talk).outcome)
        assertEquals(1, act.runs)
        assertEquals(listOf("cancelado", "feito"), log.entries.map { it.result })
    }

    @Test
    fun phoneCallAsksFirst() {
        val call = CountingTool("ligar", Kind.ACT, confirm = true)
        val talk = FakeConversation(answer = false)
        gate.execute(call, JSONObject(), talk)
        assertEquals(0, call.runs)
        assertEquals(1, talk.questions.size)
    }

    @Test
    fun badArgumentsNeverRun() {
        val tool = CountingTool("alarme", Kind.ACT, params = listOf(Param("hora", "integer", required = true)))
        val r = gate.execute(tool, JSONObject().put("hora", "sete").put("extra", 1), FakeConversation(true))
        assertEquals(Gate.Outcome.FAILED, r.outcome)
        assertEquals(0, tool.runs)
    }

    // -------------------------------------------------------------- the brain

    /** Replies from a script, like the real model constrained by the grammar. */
    class ScriptedModel(vararg replies: String) : ChatModel {
        private val queue = ArrayDeque(replies.toList())
        val sent = mutableListOf<Pair<Role, String>>()
        var primed = 0
        override fun prime(system: String) {
            primed++
        }

        override fun reset() {}
        override fun append(role: Role, text: String) {
            sent.add(role to text)
        }

        override fun send(role: Role, text: String, grammar: String): String {
            sent.add(role to text)
            return queue.removeFirst()
        }

        override fun stop() {}
    }

    private fun brain(model: ChatModel?, vararg tools: CountingTool): Brain {
        val registry = ToolRegistry()
        tools.forEach(registry::add)
        val memory = InMemoryMemoryStore { 1L }
        val skills = SkillBook(InMemorySkillStorage()) { 1L }
        JarvisTools.register(registry, memory, skills, gate) { _, _ -> }
        return Brain({ model }, registry, gate, memory, skills) { 1000L }
    }

    @Test
    fun brainNeverActsWithoutConfirmation() {
        val post = CountingTool("rede_postar", Kind.ACT, connector = connector(Permission.READ_AND_ACT))
        val model = ScriptedModel("""{"ferramenta": "rede_postar", "args": {}}""")
        val talk = FakeConversation(answer = false)
        val answer = brain(model, post).handle("posta bom dia", talk)
        assertEquals(0, post.runs)
        assertEquals(1, talk.questions.size)
        assertEquals("Tudo bem, não fiz nada.", answer)
    }

    @Test
    fun brainUsesToolResultThenAnswers() {
        val read = CountingTool("agenda_ler", Kind.READ, connector = connector(Permission.READ_ONLY))
        val model = ScriptedModel(
            """{"ferramenta": "agenda_ler", "args": {}}""",
            """{"resposta": "Você tem dentista às 15h."}""",
        )
        val answer = brain(model, read).handle("o que tenho hoje?", FakeConversation())
        assertEquals("Você tem dentista às 15h.", answer)
        assertEquals(1, read.runs)
        assertEquals(Role.TOOL, model.sent[1].first)
        assertEquals("agenda_ler feito", model.sent[1].second)
    }

    @Test
    fun fastPathSkipsTheModel() {
        val model = ScriptedModel()
        val answer = brain(model).handle("Jarvis, que horas são?", FakeConversation())
        assertTrue(answer.startsWith("São ") || answer.startsWith("É "))
        assertEquals(0, model.primed)
    }

    @Test
    fun withoutModelItSaysSo() {
        val answer = brain(null).handle("me conta uma piada", FakeConversation())
        assertEquals(Brain.NO_MODEL, answer)
    }

    @Test
    fun learnsFacts() {
        val model = ScriptedModel(
            """{"ferramenta": "lembrar", "args": {"fato": "O usuário mora em Recife."}}""",
            """{"resposta": "Anotado!"}""",
        )
        val b = brain(model)
        assertEquals("Anotado!", b.handle("eu moro em Recife", FakeConversation()))
        assertEquals("O usuário mora em Recife", b.memory.list().single().text)
    }

    @Test
    fun skillProposalNeedsApproval() {
        val model = ScriptedModel(
            """{"ferramenta": "criar_habilidade", "args": {"nome": "Bom dia", "gatilho": {"tipo": "frase", "valor": "bom dia jarvis"}, "passos": [{"dizer": "Bom dia!"}]}}""",
            """{"resposta": "Pronto, é só aprovar."}""",
        )
        val b = brain(model)
        b.handle("quando eu disser bom dia jarvis, me responde bom dia", FakeConversation())
        assertEquals(1, b.skills.pending().size)
        // Not approved yet: the phrase does nothing special.
        assertFalse(b.skills.running().isNotEmpty())
        val v = b.skills.pending().single()
        b.skills.approve(v.skillId, v.version)
        assertEquals("Bom dia!", b.handle("bom dia jarvis", FakeConversation()))
    }
}
