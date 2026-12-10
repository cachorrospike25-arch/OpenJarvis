package com.openjarvis.jarvis

import com.openjarvis.jarvis.core.ConnectorConfig
import com.openjarvis.jarvis.core.ConnectorTool
import com.openjarvis.jarvis.core.Gate
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.McpClient
import com.openjarvis.jarvis.core.Permission
import com.openjarvis.jarvis.core.Rest
import com.openjarvis.jarvis.core.ToolError
import com.openjarvis.jarvis.core.UrlHttp
import com.openjarvis.jarvis.core.authHeaders
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** A tiny MCP server (Streamable HTTP) and REST API running inside the test. */
class ConnectorsTest {
    private lateinit var server: TinyHttpServer
    private val calls = mutableListOf<String>()
    private val auth = mutableListOf<String?>()
    private var base = ""
    private var useSse = false

    @Before
    fun start() {
        server = TinyHttpServer { req ->
            if (req.path.startsWith("/api")) {
                calls.add(req.method + " " + req.path + " " + req.body)
                auth.add(req.header("X-Api-Key"))
                return@TinyHttpServer TinyHttpServer.Response(200, """{"ok": true}""")
            }
            val json = JSONObject(req.body)
            auth.add(req.header("Authorization"))
            val method = json.getString("method")
            calls.add(method + "|" + (req.header("Mcp-Session-Id") ?: "-"))
            val result: JSONObject = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", "2025-06-18").put("serverInfo", JSONObject().put("name", "Casa"))
                "tools/list" -> JSONObject().put(
                    "tools",
                    JSONArray()
                        .put(JSONObject().put("name", "ler_temperatura").put("description", "Temperatura da sala").put("annotations", JSONObject().put("readOnlyHint", true)).put("inputSchema", JSONObject().put("type", "object")))
                        .put(JSONObject().put("name", "acender_luz").put("description", "Acende uma luz").put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject().put("comodo", JSONObject().put("type", "string"))).put("required", JSONArray().put("comodo")))),
                )
                "tools/call" -> {
                    val name = json.getJSONObject("params").getString("name")
                    if (name == "quebrada") JSONObject().put("isError", true).put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "falhou")))
                    else JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "ok: $name " + json.getJSONObject("params").getJSONObject("arguments"))))
                }
                else -> return@TinyHttpServer TinyHttpServer.Response(202)
            }
            val msg = JSONObject().put("jsonrpc", "2.0").put("id", json.getInt("id")).put("result", result).toString()
            val headers = mutableMapOf<String, String>()
            if (method == "initialize") headers["Mcp-Session-Id"] = "sessao-1"
            if (useSse) {
                headers["Content-Type"] = "text/event-stream"
                TinyHttpServer.Response(200, "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\nevent: message\ndata: $msg\n\n", headers)
            } else {
                headers["Content-Type"] = "application/json"
                TinyHttpServer.Response(200, msg, headers)
            }
        }
        base = "http://127.0.0.1:${server.port}"
    }

    @After
    fun stop() = server.close()

    private fun mcpFlow() {
        val client = McpClient("$base/mcp", "segredo")
        assertEquals("Casa", client.connect())
        val tools = client.listTools()
        assertEquals(listOf("ler_temperatura", "acender_luz"), tools.map { it.name })
        assertTrue("readOnlyHint=true is a read tool", tools[0].readOnly)
        assertFalse("no hint means it acts", tools[1].readOnly)
        assertEquals("comodo", tools[1].params.single().name)
        assertTrue(tools[1].params.single().required)
        assertEquals("ok: acender_luz {\"comodo\":\"sala\"}", client.call("acender_luz", JSONObject().put("comodo", "sala")))
        try {
            client.call("quebrada", JSONObject())
            fail()
        } catch (e: ToolError) {
            assertTrue(e.message!!.contains("falhou"))
        }
        assertEquals(listOf("initialize|-", "notifications/initialized|sessao-1", "tools/list|sessao-1", "tools/call|sessao-1", "tools/call|sessao-1"), calls)
        assertTrue(auth.all { it == "Bearer segredo" })
    }

    @Test
    fun mcpWithJsonReplies() = mcpFlow()

    @Test
    fun mcpWithServerSentEvents() {
        useSse = true
        mcpFlow()
    }

    @Test
    fun mcpToolsGoThroughTheGate() {
        val client = McpClient("$base/mcp", "segredo")
        val remote = client.listTools()
        val config = ConnectorConfig("c1", "Casa", ConnectorConfig.MCP, "$base/mcp", "segredo", Permission.READ_ONLY, true, remote)
        val tools = remote.map { ConnectorTool(config, it, UrlHttp()) { client } }
        assertEquals(Kind.READ, tools[0].kind)
        assertEquals(Kind.ACT, tools[1].kind)
        val gate = Gate(MemoryLog())
        val talk = FakeConversation(answer = true)
        assertEquals(Gate.Outcome.BLOCKED, gate.execute(tools[1], JSONObject().put("comodo", "sala"), talk).outcome)
        assertEquals(Gate.Outcome.DONE, gate.execute(tools[0], JSONObject(), talk).outcome)
        assertTrue(talk.questions.isEmpty())
        assertFalse(calls.contains("tools/call|sessao-1") && calls.count { it.startsWith("tools/call") } > 1)
    }

    @Test
    fun restActions() {
        val (tools, errors) = Rest.parseActions(
            """
            # comentário
            GET /api/tempo?cidade={cidade} | previsão do tempo
            POST /api/luz {"comodo": "{comodo}", "ligar": true} | acender a luz
            ISSO NÃO É AÇÃO
            """.trimIndent(),
        )
        assertEquals(1, errors.size)
        assertEquals(listOf("previsao_do_tempo", "acender_a_luz"), tools.map { it.name })
        assertTrue(tools[0].readOnly)
        assertFalse(tools[1].readOnly)

        val token = "X-Api-Key: abc123"
        assertEquals(mapOf("X-Api-Key" to "abc123"), authHeaders(token))
        assertEquals("{\"ok\": true}", Rest.call(base, token, tools[0], JSONObject().put("cidade", "São Paulo"), UrlHttp()))
        Rest.call(base, token, tools[1], JSONObject().put("comodo", "sala \"grande\""), UrlHttp())
        assertEquals("GET /api/tempo?cidade=S%C3%A3o%20Paulo ", calls[0])
        assertEquals("POST /api/luz {\"comodo\": \"sala \\\"grande\\\"\", \"ligar\": true}", calls[1])
        assertEquals(listOf("abc123", "abc123"), auth)
        try {
            Rest.join("https://minha.casa", "https://outro.site/roubar")
            fail()
        } catch (e: ToolError) {
            // Absolute links must stay on the connector's host.
        }
    }
}
