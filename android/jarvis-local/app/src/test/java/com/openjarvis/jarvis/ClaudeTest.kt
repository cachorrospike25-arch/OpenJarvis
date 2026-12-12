package com.openjarvis.jarvis

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.openjarvis.jarvis.core.Brain
import com.openjarvis.jarvis.core.BrainMode
import com.openjarvis.jarvis.core.ClaudeEngine
import com.openjarvis.jarvis.core.ClaudeSettings
import com.openjarvis.jarvis.core.CloudUnavailable
import com.openjarvis.jarvis.core.Gate
import com.openjarvis.jarvis.core.InMemoryMemoryStore
import com.openjarvis.jarvis.core.InMemorySkillStorage
import com.openjarvis.jarvis.core.JarvisTools
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.Learning
import com.openjarvis.jarvis.core.Param
import com.openjarvis.jarvis.core.Permission
import com.openjarvis.jarvis.core.Picture
import com.openjarvis.jarvis.core.SkillBook
import com.openjarvis.jarvis.core.ToolRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Claude as the brain, through the official SDK, against a local server that
 * answers like the Messages API. No real key, no network, no cost.
 */
class ClaudeTest {
    private val log = MemoryLog()
    private val gate = Gate(log) { 1000L }
    private val requests = CopyOnWriteArrayList<JSONObject>()
    private val headers = CopyOnWriteArrayList<Map<String, String>>()
    private val replies = ArrayDeque<TinyHttpServer.Response>()
    private val paths = CopyOnWriteArrayList<String>()
    private val server = TinyHttpServer { req ->
        paths.add(req.method + " " + req.path)
        if (req.body.isNotBlank()) requests.add(JSONObject(req.body))
        headers.add(req.headers)
        synchronized(replies) { replies.removeFirstOrNull() } ?: TinyHttpServer.Response(500, """{"type":"error","error":{"type":"api_error","message":"sem resposta"}}""")
    }
    private val memory = InMemoryMemoryStore { 1L }
    private val registry = ToolRegistry()
    private val skills = SkillBook(InMemorySkillStorage()) { 1L }
    private var settings: ClaudeSettings? = ClaudeSettings("chave-de-teste", webSearch = false)
    private var clock = 1_000_000L

    init {
        JarvisTools.register(registry, memory, skills, gate) { _, _ -> }
    }

    @After
    fun close() = server.close()

    private fun engine(port: Int = server.port) = ClaudeEngine(
        { settings }, registry, gate, memory,
        clientFor = { s ->
            AnthropicOkHttpClient.builder().apiKey(s.apiKey).baseUrl("http://127.0.0.1:$port").maxRetries(0).build()
        },
        clock = { clock },
    )

    private fun reply(stop: String, vararg content: JSONObject, status: Int = 200, extra: JSONObject? = null) {
        val body = JSONObject()
            .put("id", "msg_${replies.size}").put("type", "message").put("role", "assistant")
            .put("model", "claude-opus-5-5").put("content", JSONArray(content.toList()))
            .put("stop_reason", stop).put("stop_sequence", JSONObject.NULL)
            .put("usage", JSONObject().put("input_tokens", 10).put("output_tokens", 5))
        extra?.let { e -> e.keys().forEach { body.put(it, e.get(it)) } }
        synchronized(replies) { replies.addLast(TinyHttpServer.Response(status, body.toString(), mapOf("Content-Type" to "application/json"))) }
    }

    private fun error(status: Int, type: String, message: String) = synchronized(replies) {
        replies.addLast(
            TinyHttpServer.Response(
                status,
                JSONObject().put("type", "error").put("error", JSONObject().put("type", type).put("message", message)).toString(),
                mapOf("Content-Type" to "application/json"),
            ),
        )
    }

    private fun text(t: String) = JSONObject().put("type", "text").put("text", t)
    private fun toolUse(id: String, name: String, input: JSONObject = JSONObject()) =
        JSONObject().put("type", "tool_use").put("id", id).put("name", name).put("input", input)

    private fun messages(i: Int): JSONArray = requests[i].getJSONArray("messages")
    private fun lastContent(i: Int): JSONArray = messages(i).getJSONObject(messages(i).length() - 1).getJSONArray("content")

    // ------------------------------------------------------------- request shape

    @Test
    fun answersAndSendsAWellFormedRequest() {
        Learning.remember(memory, "O usuário mora em Recife.")
        reply("end_turn", text("Oi! Tudo bem?"))
        val answer = engine().think("oi", null, FakeConversation())
        assertEquals("Oi! Tudo bem?", answer)

        val r = requests.single()
        assertEquals("claude-opus-5-5", r.getString("model"))
        assertEquals("low", r.getJSONObject("output_config").getString("effort"))
        assertTrue("top-level cache for the conversation", r.has("cache_control"))
        val system = r.getJSONArray("system")
        assertTrue("instructions are cached", system.getJSONObject(0).has("cache_control"))
        assertTrue(system.getJSONObject(1).getString("text").contains("Recife"))
        val tools = r.getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        assertTrue(names.containsAll(listOf("lembrar", "esquecer", "criar_habilidade")))
        assertFalse("web search off", names.contains("web_search"))
        val user = lastContent(0).getJSONObject(0).getString("text")
        assertTrue(user, user.startsWith("[agora: ") && user.endsWith(" oi"))
        val auth = headers.single()["x-api-key"] ?: headers.single()["authorization"]
        assertTrue(auth.toString(), auth!!.endsWith("chave-de-teste"))
    }

    @Test
    fun skillToolHasTheFullRecipeSchema() {
        reply("end_turn", text("ok"))
        engine().think("oi", null, FakeConversation())
        val tools = requests.single().getJSONArray("tools")
        val skill = (0 until tools.length()).map { tools.getJSONObject(it) }.single { it.getString("name") == "criar_habilidade" }
        val trigger = skill.getJSONObject("input_schema").getJSONObject("properties").getJSONObject("gatilho")
        assertEquals(listOf("frase", "horario", "evento"), trigger.getJSONObject("properties").getJSONObject("tipo").getJSONArray("enum").toList())
    }

    @Test
    fun webSearchWhenEnabled() {
        settings = ClaudeSettings("chave-de-teste", webSearch = true)
        reply("end_turn", text("Vai chover."))
        engine().think("vai chover hoje?", null, FakeConversation())
        val tools = requests.single().getJSONArray("tools")
        val web = (0 until tools.length()).map { tools.getJSONObject(it) }.single { it.optString("type") == "web_search_20260318" }
        assertEquals("BR", web.getJSONObject("user_location").getString("country"))
    }

    @Test
    fun sendsSharedPictures() {
        reply("end_turn", text("É um print de conversa."))
        engine().think("o que é isso?", Picture("aGVsbG8=", "image/jpeg"), FakeConversation())
        val image = lastContent(0).getJSONObject(0)
        assertEquals("image", image.getString("type"))
        assertEquals("aGVsbG8=", image.getJSONObject("source").getString("data"))
        assertEquals("image/jpeg", image.getJSONObject("source").getString("media_type"))
    }

    // ------------------------------------------------------- tools and the gate

    @Test
    fun neverActsWithoutConfirmation() {
        val post = CountingTool("rede_postar", Kind.ACT, connector = connector(Permission.READ_AND_ACT))
        registry.add(post)
        reply("tool_use", text("Vou postar."), toolUse("toolu_1", "rede_postar"))
        reply("end_turn", text("Tudo bem, não postei nada."))
        val talk = FakeConversation(answer = false)
        val answer = engine().think("posta bom dia", null, talk)

        assertEquals(0, post.runs)
        assertEquals(1, talk.questions.size)
        assertEquals("Tudo bem, não postei nada.", answer)
        val result = lastContent(1).getJSONObject(0)
        assertEquals("tool_result", result.getString("type"))
        assertEquals("toolu_1", result.getString("tool_use_id"))
        assertTrue(result.getBoolean("is_error"))
        assertEquals("cancelado", log.entries.single().result)
    }

    @Test
    fun runsConfirmedActionsAndSendsTheResultBack() {
        val post = CountingTool("rede_postar", Kind.ACT, connector = connector(Permission.READ_AND_ACT))
        registry.add(post)
        reply("tool_use", toolUse("toolu_1", "rede_postar"))
        reply("end_turn", text("Postei."))
        val answer = engine().think("posta bom dia", null, FakeConversation(answer = true))

        assertEquals(1, post.runs)
        assertEquals("Postei.", answer)
        val result = lastContent(1).getJSONObject(0)
        assertEquals("rede_postar feito", result.getString("content"))
        assertFalse(result.optBoolean("is_error", false))
        // The assistant's tool call went back unchanged, right before the result.
        val assistant = messages(1).getJSONObject(messages(1).length() - 2)
        assertEquals("assistant", assistant.getString("role"))
        assertEquals("toolu_1", assistant.getJSONArray("content").getJSONObject(0).getString("id"))
    }

    @Test
    fun readOnlyConnectorBlocksActionsWithoutAsking() {
        val post = CountingTool("rede_postar", Kind.ACT, connector = connector(Permission.READ_ONLY))
        registry.add(post)
        reply("tool_use", toolUse("toolu_1", "rede_postar"))
        reply("end_turn", text("Esse conector só lê."))
        val talk = FakeConversation(answer = true)
        engine().think("posta bom dia", null, talk)
        assertEquals(0, post.runs)
        assertTrue(talk.questions.isEmpty())
        assertTrue(lastContent(1).getJSONObject(0).getString("content").contains("só ler"))
    }

    @Test
    fun switchedOffConnectorIsNotOffered() {
        registry.add(CountingTool("agenda_ler", Kind.READ, connector = connector(Permission.READ_ONLY, enabled = false)))
        reply("end_turn", text("ok"))
        engine().think("oi", null, FakeConversation())
        val tools = requests.single().getJSONArray("tools")
        assertFalse((0 until tools.length()).any { tools.getJSONObject(it).getString("name") == "agenda_ler" })
    }

    @Test
    fun toolArgumentsArriveTyped() {
        val alarm = object : com.openjarvis.jarvis.core.Tool {
            var got: JSONObject? = null
            override val name = "alarme"
            override val description = "alarme"
            override val params = listOf(Param("hora", "integer", required = true), Param("minuto", "integer"))
            override val kind = Kind.ACT
            override val confirm = false
            override fun describe(args: JSONObject) = "alarme"
            override fun run(args: JSONObject): String {
                got = args
                return "Alarme às 6:30."
            }
        }
        registry.add(alarm)
        reply("tool_use", toolUse("toolu_1", "alarme", JSONObject().put("hora", 6).put("minuto", 30)))
        reply("end_turn", text("Pronto, alarme às 6:30."))
        engine().think("me acorda 6 e meia", null, FakeConversation())
        assertEquals(6, alarm.got!!.getInt("hora"))
        assertEquals(30, alarm.got!!.getInt("minuto"))
    }

    @Test
    fun continuesAfterAPausedServerTool() {
        reply("pause_turn", JSONObject().put("type", "server_tool_use").put("id", "srvtoolu_1").put("name", "web_search").put("input", JSONObject().put("query", "clima recife")))
        reply("end_turn", text("Sol com nuvens."))
        assertEquals("Sol com nuvens.", engine().think("tempo em Recife", null, FakeConversation()))
        // The paused turn goes back as the last (assistant) message, with no extra user message.
        assertEquals("assistant", messages(1).getJSONObject(messages(1).length() - 1).getString("role"))
    }

    @Test
    fun roundTripsAWholeOpusTurnUnchanged() {
        val result = JSONObject().put("type", "web_search_result").put("url", "https://exemplo.com/clima")
            .put("title", "Clima em Recife").put("encrypted_content", "conteudo-cifrado").put("page_age", "hoje")
        val citation = JSONObject().put("type", "web_search_result_location").put("url", "https://exemplo.com/clima")
            .put("title", "Clima em Recife").put("encrypted_index", "indice-cifrado").put("cited_text", "29 graus")
        reply(
            "tool_use",
            JSONObject().put("type", "thinking").put("thinking", "Pesquiso e depois guardo.").put("signature", "assinatura-opaca"),
            JSONObject().put("type", "server_tool_use").put("id", "srvtoolu_1").put("name", "web_search").put("input", JSONObject().put("query", "clima recife")),
            JSONObject().put("type", "web_search_tool_result").put("tool_use_id", "srvtoolu_1").put("content", JSONArray().put(result)),
            JSONObject().put("type", "text").put("text", "Sol com nuvens, 29 graus.").put("citations", JSONArray().put(citation)),
            toolUse("toolu_1", "lembrar", JSONObject().put("fato", "O usuário mora em Recife.")),
            extra = JSONObject()
                .put("container", JSONObject().put("id", "container_1").put("expires_at", "2026-12-11T12:00:00Z"))
                .put(
                    "usage",
                    JSONObject().put("input_tokens", 10).put("output_tokens", 80).put("cache_creation_input_tokens", 3000)
                        .put("cache_read_input_tokens", 0).put("server_tool_use", JSONObject().put("web_search_requests", 1)),
                ),
        )
        reply("end_turn", text("Guardei."))
        assertEquals("Guardei.", engine().think("como está o tempo aqui em Recife?", null, FakeConversation()))

        // Everything Claude sent goes back exactly as it came: thinking (with its signature), search, citations, tool call.
        val second = requests[1]
        assertEquals("container_1", second.getString("container"))
        val echoed = messages(1).getJSONObject(1)
        assertEquals("assistant", echoed.getString("role"))
        val blocks = echoed.getJSONArray("content")
        assertEquals(listOf("thinking", "server_tool_use", "web_search_tool_result", "text", "tool_use"), (0 until blocks.length()).map { blocks.getJSONObject(it).getString("type") })
        assertEquals("assinatura-opaca", blocks.getJSONObject(0).getString("signature"))
        assertEquals("Pesquiso e depois guardo.", blocks.getJSONObject(0).getString("thinking"))
        assertEquals("conteudo-cifrado", blocks.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("encrypted_content"))
        assertEquals("indice-cifrado", blocks.getJSONObject(3).getJSONArray("citations").getJSONObject(0).getString("encrypted_index"))
        assertEquals("toolu_1", lastContent(1).getJSONObject(0).getString("tool_use_id"))
        assertTrue(memory.list().any { it.text.contains("Recife") })
    }

    @Test
    fun aReplyItCannotReadLeavesTheConversationValid() {
        val e = engine()
        reply("end_turn", JSONObject().put("type", "bloco_do_futuro").put("dado", 1), text("Oi."))
        reply("end_turn", text("Tudo certo."))
        try {
            e.think("oi", null, FakeConversation())
        } catch (x: CloudUnavailable) {
            assertTrue(x.canFallBack)
        }
        assertEquals("Tudo certo.", e.think("e agora?", null, FakeConversation()))
        val sent = messages(1)
        assertEquals("user", sent.getJSONObject(0).getString("role"))
        assertEquals(1, sent.length() % 2)
    }

    @Test
    fun stopsBetweenRequests() {
        val e = engine()
        val post = CountingTool("rede_postar", Kind.ACT, connector = connector(Permission.READ_AND_ACT))
        registry.add(post)
        reply("tool_use", toolUse("toolu_1", "rede_postar"))
        val talk = object : com.openjarvis.jarvis.core.Conversation by FakeConversation(answer = true) {
            override fun confirm(question: String): Boolean {
                e.stop()
                return true
            }
        }
        assertTrue(e.think("posta bom dia", null, talk).startsWith("Parei. Já tinha feito"))
        assertEquals(1, post.runs)
        assertEquals(1, requests.size)
        reply("end_turn", text("Oi."))
        e.think("oi", null, FakeConversation())
        assertEquals(1, messages(1).length())
    }

    // ----------------------------------------------------------- conversation

    @Test
    fun keepsTheConversationAndStartsOverWhenIdle() {
        val e = engine()
        reply("end_turn", text("Oi."))
        reply("end_turn", text("De novo."))
        reply("end_turn", text("Nova."))
        e.think("oi", null, FakeConversation())
        e.think("e aí", null, FakeConversation())
        assertEquals(3, messages(1).length()) // user, assistant, user
        clock += ClaudeEngine.IDLE_RESET_MS + 1
        e.think("voltei", null, FakeConversation())
        assertEquals(1, messages(2).length())
    }

    @Test
    fun refusalStartsOver() {
        val e = engine()
        reply("refusal", text(""))
        reply("end_turn", text("Oi."))
        assertTrue(e.think("algo proibido", null, FakeConversation()).contains("não posso ajudar"))
        e.think("oi", null, FakeConversation())
        assertEquals(1, messages(1).length())
    }

    // ---------------------------------------------------------------- errors

    @Test
    fun badKeyIsExplainedAndNotRetriedLocally() {
        error(401, "authentication_error", "invalid x-api-key")
        try {
            engine().think("oi", null, FakeConversation())
            fail("should fail")
        } catch (e: CloudUnavailable) {
            assertFalse(e.canFallBack)
            assertTrue(e.message!!.contains("chave"))
        }
    }

    @Test
    fun noCreditsIsExplained() {
        error(400, "invalid_request_error", "Your credit balance is too low to access the Anthropic API.")
        val e = runCatching { engine().think("oi", null, FakeConversation()) }.exceptionOrNull() as CloudUnavailable
        assertTrue(e.message!!.contains("créditos"))
    }

    @Test
    fun noConnectionIsOffline() {
        val closed = ServerSocket(0).use { it.localPort }
        val e = runCatching { engine(closed).think("oi", null, FakeConversation()) }.exceptionOrNull()
        assertTrue(e is CloudUnavailable)
        assertTrue((e as CloudUnavailable).offline)
        assertTrue(e.canFallBack)
    }

    @Test
    fun aFailedTurnLeavesNoHalfConversation() {
        val e = engine()
        reply("end_turn", text("Oi."))
        e.think("oi", null, FakeConversation())
        error(529, "overloaded_error", "Overloaded")
        runCatching { e.think("primeira", null, FakeConversation()) }
        reply("end_turn", text("Agora sim."))
        e.think("segunda", null, FakeConversation())
        val last = messages(2)
        assertEquals(3, last.length()) // oi, Oi., segunda: the failed turn is gone
        assertTrue(last.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("text").endsWith("segunda"))
    }

    @Test
    fun actionsAlreadyDoneAreNeverRedoneElsewhere() {
        val light = CountingTool("luz_ligar", Kind.ACT, connector = connector(Permission.READ_AND_ACT))
        registry.add(light)
        reply("tool_use", toolUse("toolu_1", "luz_ligar"))
        error(529, "overloaded_error", "Overloaded")
        val e = runCatching { engine().think("liga a luz", null, FakeConversation(answer = true)) }.exceptionOrNull() as CloudUnavailable
        assertEquals(1, light.runs)
        assertFalse(e.canFallBack)
        assertTrue(e.message!!.startsWith("Já fiz isto"))
    }

    // ------------------------------------------------------- choosing a brain

    private fun brain(mode: BrainMode, local: GateAndBrainTest.ScriptedModel?, cloud: ClaudeEngine? = engine()) =
        Brain(
            { local }, registry, gate, memory, skills,
            cloud = { cloud }, mode = { mode }, hasLocalModel = { local != null },
        ) { clock }

    @Test
    fun autoUsesClaudeWhenItCan() {
        reply("end_turn", text("Paris."))
        val local = GateAndBrainTest.ScriptedModel("""{"resposta": "local"}""")
        assertEquals("Paris.", brain(BrainMode.AUTO, local).handle("capital da França?", FakeConversation()))
        assertEquals(0, local.sent.size)
    }

    @Test
    fun autoFallsBackToThePhoneWhenOffline() {
        val closed = ServerSocket(0).use { it.localPort }
        val local = GateAndBrainTest.ScriptedModel("""{"resposta": "É Paris."}""")
        val talk = FakeConversation()
        assertEquals("É Paris.", brain(BrainMode.AUTO, local, engine(closed)).handle("capital da França?", talk))
        assertTrue("offline needs no explanation", talk.notes.isEmpty())
    }

    @Test
    fun claudeModeNeverUsesThePhoneModel() {
        val closed = ServerSocket(0).use { it.localPort }
        val local = GateAndBrainTest.ScriptedModel("""{"resposta": "local"}""")
        val answer = brain(BrainMode.CLAUDE, local, engine(closed)).handle("capital da França?", FakeConversation())
        assertTrue(answer.contains("conexão"))
        assertEquals(0, local.sent.size)
    }

    @Test
    fun withoutAKeyClaudeModeSaysHowToAddOne() {
        settings = null
        assertEquals(Brain.NO_KEY, brain(BrainMode.CLAUDE, null).handle("capital da França?", FakeConversation()))
    }

    @Test
    fun localModeNeverCallsClaude() {
        val local = GateAndBrainTest.ScriptedModel("""{"resposta": "É Paris."}""")
        assertEquals("É Paris.", brain(BrainMode.LOCAL, local).handle("capital da França?", FakeConversation()))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun picturesNeedClaude() {
        val local = GateAndBrainTest.ScriptedModel("""{"resposta": "local"}""")
        assertEquals(Brain.NO_VISION, brain(BrainMode.LOCAL, local).handle("o que é?", FakeConversation(), Picture("aGVsbG8=", "image/png")))
    }

    @Test
    fun fastAnswersStayOnThePhone() {
        val answer = brain(BrainMode.CLAUDE, null).handle("que horas são?", FakeConversation())
        assertTrue(answer, answer.startsWith("São ") || answer.startsWith("É "))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun newConversationResetsClaude() {
        val b = brain(BrainMode.CLAUDE, null)
        reply("end_turn", text("Oi."))
        reply("end_turn", text("Oi de novo."))
        b.handle("oi, tudo bem?", FakeConversation())
        assertEquals("Pronto, começamos uma conversa nova.", b.handle("nova conversa", FakeConversation()))
        b.handle("oi, tudo bem?", FakeConversation())
        assertEquals(1, messages(1).length())
        assertNotNull(b.activeBrain())
    }

    // ------------------------------------------------------------ key check

    @Test
    fun checkingAKeyCostsNothing() {
        synchronized(replies) {
            replies.addLast(
                TinyHttpServer.Response(
                    200,
                    """{"id":"claude-haiku-5-5","type":"model","display_name":"Claude Haiku 5.5","created_at":"2026-01-01T00:00:00Z"}""",
                    mapOf("Content-Type" to "application/json"),
                ),
            )
        }
        assertEquals(null, engine().check(" chave-colada \n", "claude-haiku-5-5"))
        assertEquals(listOf("GET /v1/models/claude-haiku-5-5"), paths.toList())
        assertTrue(requests.isEmpty())
        assertTrue((headers.last()["x-api-key"] ?: headers.last()["authorization"]).orEmpty().endsWith("chave-colada"))
    }

    @Test
    fun checkingABadKeySaysWhy() {
        error(401, "authentication_error", "invalid x-api-key")
        assertEquals("A chave do Claude não foi aceita. Confira em Menu › Claude.", engine().check("errada", "claude-opus-5-5"))
        val closed = ServerSocket(0).use { it.localPort }
        assertTrue(engine(closed).check("qualquer", "claude-opus-5-5")!!.startsWith("Sem conexão"))
    }
}

private fun JSONArray.toList(): List<Any> = (0 until length()).map { get(it) }
