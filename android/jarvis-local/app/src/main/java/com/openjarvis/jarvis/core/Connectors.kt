package com.openjarvis.jarvis.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** A service the user connected on purpose: an MCP server or a simple REST API. */
data class ConnectorConfig(
    val id: String,
    val name: String,
    val type: String,
    val url: String,
    val token: String,
    val permission: Permission,
    val enabled: Boolean,
    /** MCP: the tools the server listed last time. REST: the actions the user wrote. */
    val tools: List<RemoteTool> = emptyList(),
) {
    val ref get() = ConnectorRef(id, name, permission, enabled)

    companion object {
        const val MCP = "mcp"
        const val REST = "rest"
    }
}

/** A tool offered by a connector. For REST, method/path/body describe the request. */
data class RemoteTool(
    val name: String,
    val description: String,
    val params: List<Param>,
    val readOnly: Boolean,
    val method: String = "",
    val path: String = "",
    val body: String = "",
    /** The user can hide tools from Jarvis (fewer tools = faster, smarter answers). */
    val on: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("description", description).put("readOnly", readOnly).put("on", on)
        .put("method", method).put("path", path).put("body", body)
        .put("params", JSONArray(params.map { JSONObject().put("name", it.name).put("type", it.type).put("description", it.description).put("required", it.required) }))

    companion object {
        fun fromJson(o: JSONObject) = RemoteTool(
            o.optString("name"), o.optString("description"),
            (0 until (o.optJSONArray("params")?.length() ?: 0)).map {
                val p = o.getJSONArray("params").getJSONObject(it)
                Param(p.optString("name"), p.optString("type", "string"), p.optString("description"), p.optBoolean("required"))
            },
            o.optBoolean("readOnly"), o.optString("method"), o.optString("path"), o.optString("body"),
            o.optBoolean("on", true),
        )

        fun listToJson(list: List<RemoteTool>) = JSONArray(list.map { it.toJson() }).toString()

        fun listFromJson(text: String?): List<RemoteTool> {
            if (text.isNullOrBlank()) return emptyList()
            val a = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
        }
    }
}

// --------------------------------------------------------------------- HTTP

class HttpResponse(val status: Int, val headers: Map<String, String>, val body: String) {
    fun header(name: String) = headers[name.lowercase()]
}

interface Http {
    fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse
}

/** Plain HttpURLConnection: works on the phone and in the tests. */
class UrlHttp(private val timeoutMs: Int = 20_000) : Http {
    override fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs * 3
            c.instanceFollowRedirects = true
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val text = stream?.use { s -> s.readBytes().toString(Charsets.UTF_8) } ?: ""
            val h = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString(",") }
            return HttpResponse(status, h, text)
        } finally {
            c.disconnect()
        }
    }
}

/** "Bearer abc" by default; "X-Api-Key: abc" when the user wrote a header name. */
fun authHeaders(token: String): Map<String, String> {
    val t = token.trim()
    if (t.isEmpty()) return emptyMap()
    val custom = Regex("^([A-Za-z0-9-]{2,40}):\\s*(.+)$").find(t)
    if (custom != null && !t.startsWith("http")) return mapOf(custom.groupValues[1] to custom.groupValues[2])
    return mapOf("Authorization" to if (t.startsWith("Bearer ", ignoreCase = true)) t else "Bearer $t")
}

// ---------------------------------------------------------------------- MCP

/** Minimal MCP client over Streamable HTTP (JSON-RPC by POST; replies in JSON or SSE). */
class McpClient(
    private val url: String,
    private val token: String,
    private val http: Http = UrlHttp(),
) {
    private var session: String? = null
    private var protocol: String = PROTOCOL
    private var nextId = 1
    private var ready = false

    @Synchronized
    fun connect(): String {
        val result = rpc(
            "initialize",
            JSONObject()
                .put("protocolVersion", PROTOCOL)
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "jarvis-local").put("version", "2.0")),
            retry = false,
        )
        protocol = result.optString("protocolVersion", PROTOCOL)
        notify("notifications/initialized")
        ready = true
        val info = result.optJSONObject("serverInfo")
        return info?.optString("name")?.takeIf { it.isNotBlank() } ?: "servidor MCP"
    }

    @Synchronized
    fun listTools(): List<RemoteTool> {
        ensure()
        val out = mutableListOf<RemoteTool>()
        var cursor: String? = null
        var pages = 0
        do {
            val params = JSONObject()
            if (cursor != null) params.put("cursor", cursor)
            val result = rpc("tools/list", params)
            val tools = result.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until tools.length()) {
                val t = tools.optJSONObject(i) ?: continue
                out.add(toRemote(t))
            }
            cursor = result.optString("nextCursor").takeIf { it.isNotBlank() }
        } while (cursor != null && ++pages < 10)
        return out
    }

    @Synchronized
    fun call(name: String, args: JSONObject): String {
        ensure()
        val result = rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        val text = contentText(result)
        if (result.optBoolean("isError")) throw ToolError("O serviço respondeu com erro: " + Text.clip(text, 300))
        return text
    }

    private fun ensure() {
        if (!ready) connect()
    }

    private fun headers(): Map<String, String> {
        val h = linkedMapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json, text/event-stream",
        )
        session?.let { h["Mcp-Session-Id"] = it }
        if (ready) h["MCP-Protocol-Version"] = protocol
        h.putAll(authHeaders(token))
        return h
    }

    private fun notify(method: String) {
        val body = JSONObject().put("jsonrpc", "2.0").put("method", method).toString()
        runCatching { http.request("POST", url, headers(), body) }
    }

    private fun rpc(method: String, params: JSONObject, retry: Boolean = true): JSONObject {
        val id = nextId++
        val body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params).toString()
        val response = try {
            http.request("POST", url, headers(), body)
        } catch (e: IOException) {
            throw ToolError("Não consegui falar com o conector (${e.message ?: "sem conexão"}).")
        }
        if (response.status == 404 && session != null && retry) {
            // Session expired on the server: start a new one once.
            session = null
            ready = false
            connect()
            return rpc(method, params, retry = false)
        }
        when (response.status) {
            401, 403 -> throw ToolError("O conector recusou o acesso (${response.status}). Confira o token em Conectores.")
            in 200..299 -> Unit
            else -> throw ToolError("O conector respondeu ${response.status}.")
        }
        response.header("mcp-session-id")?.let { session = it }
        val message = if ((response.header("content-type") ?: "").contains("text/event-stream")) {
            sseMessages(response.body).firstOrNull { it.optInt("id", -1) == id && (it.has("result") || it.has("error")) }
        } else {
            parseObject(response.body)
        } ?: throw ToolError("Resposta do conector sem resultado.")
        message.optJSONObject("error")?.let { err ->
            throw ToolError("Erro do conector: " + Text.clip(err.optString("message", "desconhecido"), 200))
        }
        return message.optJSONObject("result") ?: JSONObject()
    }

    companion object {
        const val PROTOCOL = "2025-06-18"

        private fun parseObject(text: String): JSONObject? = try {
            JSONObject(text)
        } catch (e: JSONException) {
            null
        }

        /** JSON messages from a server-sent events stream ("data:" lines). */
        fun sseMessages(body: String): List<JSONObject> {
            val out = mutableListOf<JSONObject>()
            val data = StringBuilder()
            fun flush() {
                if (data.isNotEmpty()) parseObject(data.toString())?.let(out::add)
                data.setLength(0)
            }
            for (raw in body.split('\n')) {
                val line = raw.trimEnd('\r')
                when {
                    line.isEmpty() -> flush()
                    line.startsWith("data:") -> {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.removePrefix("data:").removePrefix(" "))
                    }
                }
            }
            flush()
            return out
        }

        fun contentText(result: JSONObject): String {
            val parts = mutableListOf<String>()
            val content = result.optJSONArray("content") ?: JSONArray()
            for (i in 0 until content.length()) {
                val c = content.optJSONObject(i) ?: continue
                when (c.optString("type")) {
                    "text" -> parts.add(c.optString("text"))
                    "image" -> parts.add("[imagem]")
                    "audio" -> parts.add("[áudio]")
                    "resource" -> parts.add(c.optJSONObject("resource")?.optString("text") ?: "[arquivo]")
                    "resource_link" -> parts.add("[link: ${c.optString("name", c.optString("uri"))}]")
                }
            }
            if (parts.isEmpty()) result.optJSONObject("structuredContent")?.let { parts.add(it.toString()) }
            return parts.joinToString("\n").ifBlank { "(sem conteúdo)" }
        }

        fun toRemote(t: JSONObject): RemoteTool {
            val schema = t.optJSONObject("inputSchema") ?: JSONObject()
            val props = schema.optJSONObject("properties") ?: JSONObject()
            val required = schema.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
            val params = props.keys().asSequence().toList().map { k ->
                val p = props.optJSONObject(k) ?: JSONObject()
                val type = when (val ty = p.opt("type")) {
                    is String -> ty
                    is JSONArray -> (0 until ty.length()).map { ty.optString(it) }.firstOrNull { it != "null" } ?: "any"
                    else -> "any"
                }
                Param(k, if (type in setOf("string", "integer", "number", "boolean", "array", "object")) type else "any", Text.clip(p.optString("description"), 120), k in required)
            }
            val ann = t.optJSONObject("annotations")
            // Only a tool that says it is read-only counts as "read": anything else is an action.
            val readOnly = ann?.optBoolean("readOnlyHint", false) ?: false
            val desc = t.optString("description").ifBlank { ann?.optString("title") ?: t.optString("title") }
            return RemoteTool(t.optString("name"), Text.clip(desc.replace(Regex("\\s+"), " "), 200), params, readOnly)
        }
    }
}

// --------------------------------------------------------------------- REST

/**
 * A REST connector is a base URL plus actions the user writes, one per line:
 *   GET /tempo?cidade={cidade} | previsão do tempo
 *   POST /api/services/light/turn_on {"entity_id": "light.sala"} | acender a luz da sala
 * {name} becomes a parameter. GET only reads; every other method acts.
 */
object Rest {
    private val LINE = Regex("^(GET|POST|PUT|PATCH|DELETE)\\s+(\\S+)(?:\\s+(\\{.*}))?\\s*\\|\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val PLACEHOLDER = Regex("\\{([a-zA-Z_][a-zA-Z0-9_]{0,30})}")

    fun parseActions(text: String): Pair<List<RemoteTool>, List<String>> {
        val tools = mutableListOf<RemoteTool>()
        val errors = mutableListOf<String>()
        text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEachIndexed { i, line ->
            val m = LINE.find(line)
            if (m == null) {
                errors.add("linha ${i + 1}: use MÉTODO /caminho [corpo JSON] | descrição")
                return@forEachIndexed
            }
            val method = m.groupValues[1].uppercase()
            val path = m.groupValues[2]
            val body = m.groupValues[3]
            if (body.isNotEmpty() && runCatching { JSONObject(PLACEHOLDER.replace(body, "0")) }.isFailure) {
                errors.add("linha ${i + 1}: o corpo não é um JSON válido")
                return@forEachIndexed
            }
            val desc = m.groupValues[4].trim()
            val names = (PLACEHOLDER.findAll(path) + PLACEHOLDER.findAll(body)).map { it.groupValues[1] }.distinct()
            var name = slug(desc).take(30).ifEmpty { "acao${i + 1}" }
            while (tools.any { it.name == name }) name += "_"
            tools.add(RemoteTool(name, desc, names.map { Param(it, "string", required = true) }.toList(), method == "GET", method, path, body))
        }
        return tools to errors
    }

    fun toText(tools: List<RemoteTool>): String = tools.joinToString("\n") {
        listOf(it.method, it.path, it.body).filter { s -> s.isNotEmpty() }.joinToString(" ") + " | " + it.description
    }

    fun call(base: String, token: String, tool: RemoteTool, args: JSONObject, http: Http): String {
        fun fill(s: String, encode: Boolean, json: Boolean) = PLACEHOLDER.replace(s) { m ->
            val v = args.opt(m.groupValues[1])?.toString() ?: ""
            when {
                encode -> java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")
                json -> JSONObject.quote(v).removeSurrounding("\"")
                else -> v
            }
        }
        val url = join(base, fill(tool.path, encode = true, json = false))
        val body = tool.body.takeIf { it.isNotEmpty() }?.let { fill(it, encode = false, json = true) }
        val headers = linkedMapOf("Accept" to "application/json, text/plain, */*")
        if (body != null) headers["Content-Type"] = "application/json"
        headers.putAll(authHeaders(token))
        val r = try {
            http.request(tool.method, url, headers, body)
        } catch (e: IOException) {
            throw ToolError("Não consegui falar com o serviço (${e.message ?: "sem conexão"}).")
        }
        if (r.status == 401 || r.status == 403) throw ToolError("O serviço recusou o acesso (${r.status}). Confira o token.")
        if (r.status !in 200..299) throw ToolError("O serviço respondeu ${r.status}: " + Text.clip(r.body, 200))
        return r.body.ifBlank { "Feito (${r.status})." }
    }

    fun join(base: String, path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) {
            // Absolute URLs must stay on the connector's own host.
            if (URI(path).host != URI(base).host) throw ToolError("Endereço fora do conector.")
            return path
        }
        return base.trimEnd('/') + "/" + path.trimStart('/')
    }

    fun slug(text: String): String = Text.fold(text).replace(Regex("[^a-z0-9]+"), "_").trim('_')
}

/** A connector tool as Jarvis sees it: always goes through the gate. */
class ConnectorTool(
    private val config: ConnectorConfig,
    private val remote: RemoteTool,
    private val http: Http,
    private val mcp: () -> McpClient,
) : Tool {
    override val name: String = (Rest.slug(config.name).take(16) + "_" + Rest.slug(remote.name).take(30)).trim('_')
    override val description: String = "[${config.name}] ${remote.description}"
    override val params: List<Param> = remote.params
    override val kind: Kind = if (remote.readOnly) Kind.READ else Kind.ACT
    override val confirm: Boolean = false
    override val connector: ConnectorRef = config.ref

    override fun describe(args: JSONObject): String {
        val shown = args.keys().asSequence().joinToString(", ") { k -> "$k=${Text.clip(args.opt(k).toString(), 60)}" }
        val base = if (config.type == ConnectorConfig.REST) remote.description else "executar \"${remote.name}\""
        return if (shown.isEmpty()) base else "$base com $shown"
    }

    override fun run(args: JSONObject): String {
        val text = if (config.type == ConnectorConfig.REST) {
            Rest.call(config.url, config.token, remote, args, http)
        } else {
            mcp().call(remote.name, args)
        }
        return Text.clip(text, 1500)
    }
}
