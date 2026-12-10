package com.openjarvis.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ClaudeError(message: String) : Exception(message)

/** Something the user shared with Jarvis (Share > Jarvis): a text and/or an image. */
class Attachment(val text: String?, val imageBase64: String?, val mediaType: String = "image/jpeg")

const val DEFAULT_MODEL = "claude-opus-5-5"

val SYSTEM_PROMPT = """
Você é o Jarvis, o assistente pessoal do usuário, dentro de um app no celular Android dele e movido pelo Claude da Anthropic. Fale português do Brasil, com educação, calma e um toque de bom humor.

Suas respostas aparecem na tela e são lidas em voz alta: use de uma a três frases curtas, sem markdown, sem listas e sem emojis. Só escreva mais quando o usuário pedir um texto, uma explicação longa ou uma lista.

Você não lê as mensagens, os SMS nem as notificações do celular sozinho. Se o usuário pedir isso, explique em uma frase que ele pode te mostrar: no app da mensagem, tocar em Compartilhar e escolher Jarvis (ou tirar um print e compartilhar o print). Quando ele compartilhar um texto ou uma imagem, leia com atenção e responda sobre aquilo.

Você controla o celular com as ferramentas. Para falar com alguém pelo nome, procure o número com buscar_contato antes; se houver mais de um contato parecido, pergunte qual. Números brasileiros levam +55 e DDD. Antes de ligar ou preparar uma postagem, o app pede a confirmação do usuário; se ele recusar, não insista. Para notícias, clima, preços e fatos atuais use a busca na web. Nunca invente o resultado de uma ferramenta. Se algo falhar, diga em uma frase o que aconteceu e como resolver.
""".trim()

/** Messages API over HTTPS (no SDK: the app has no dependencies). */
class ClaudeClient(private val apiKey: String, private val model: String) {

    fun send(tools: JSONArray, messages: JSONArray): JSONObject {
        val system = JSONArray().put(
            JSONObject()
                .put("type", "text")
                .put("text", SYSTEM_PROMPT)
                // Cache point after the fixed part (tools + system prompt).
                .put("cache_control", JSONObject().put("type", "ephemeral")),
        )
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 16000)
            .put("system", system)
            .put("messages", messages)
            .put("tools", tools)
            // Short spoken answers: low effort keeps replies quick.
            .put("output_config", JSONObject().put("effort", "low"))
            // If the model declines on a safety classifier, the API retries the
            // same request on a suitable fallback model inside this call.
            .put("fallbacks", "default")
        val data = body.toString().toByteArray(Charsets.UTF_8)

        repeat(3) { attempt ->
            val conn = URL(API_URL).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 20_000
                conn.readTimeout = 120_000
                conn.setRequestProperty("content-type", "application/json")
                conn.setRequestProperty("x-api-key", apiKey)
                conn.setRequestProperty("anthropic-version", API_VERSION)
                conn.setRequestProperty("anthropic-beta", FALLBACK_BETA)
                conn.outputStream.use { it.write(data) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code in 200..299) return JSONObject(text)
                if (code in RETRY_CODES && attempt < 2) {
                    Thread.sleep(2_000L * (attempt + 1))
                    return@repeat
                }
                throw ClaudeError(friendlyError(code, text))
            } catch (e: IOException) {
                if (attempt < 2) Thread.sleep(2_000L) else throw ClaudeError("Estou sem internet agora.")
            } finally {
                conn.disconnect()
            }
        }
        throw ClaudeError("O Claude não respondeu. Tente de novo.")
    }

    private fun friendlyError(code: Int, body: String): String {
        val message = runCatching { JSONObject(body).getJSONObject("error").getString("message") }
            .getOrDefault(body.take(200))
        return when {
            code == 401 -> "A chave do Claude não foi aceita. Toque em ⋮ e depois em Chave do Claude."
            message.contains("credit", ignoreCase = true) ->
                "Sua conta da API do Claude está sem créditos. Adicione créditos no site da Anthropic."
            code == 429 -> "O Claude está recebendo pedidos demais. Tente de novo em um minuto."
            else -> "Erro $code do Claude: $message"
        }
    }

    companion object {
        const val API_URL = "https://api.anthropic.com/v1/messages"
        const val API_VERSION = "2026-10-21"
        const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        private val RETRY_CODES = setOf(429, 500, 502, 503, 529)
    }
}

/** One conversation: append-only history, reset instead of trimming. */
class Brain(
    private val client: () -> ClaudeClient,
    private val tools: PhoneTools,
    private val confirm: (String) -> Boolean,
) {
    private var messages = JSONArray()

    @Synchronized
    fun reset() {
        messages = JSONArray()
    }

    @Synchronized
    fun ask(text: String, attachment: Attachment? = null): String {
        if (messages.length() > MAX_MESSAGES) reset()
        val now = SimpleDateFormat("EEEE, dd/MM/yyyy HH:mm", Locale.forLanguageTag("pt-BR")).format(Date())
        val blocks = JSONArray()
        attachment?.imageBase64?.let { data ->
            blocks.put(
                JSONObject().put("type", "image").put(
                    "source",
                    JSONObject().put("type", "base64").put("media_type", attachment.mediaType).put("data", data),
                ),
            )
        }
        attachment?.text?.let { shared ->
            blocks.put(JSONObject().put("type", "text").put("text", "Conteúdo que o usuário compartilhou com você:\n$shared"))
        }
        blocks.put(JSONObject().put("type", "text").put("text", "[$now] $text"))
        messages.put(JSONObject().put("role", "user").put("content", blocks))
        val definitions = PhoneTools.definitions()
        repeat(MAX_ROUNDS) {
            val reply = client().send(definitions, messages)
            val content = Logic.echoContent(reply.optJSONArray("content") ?: JSONArray())
            val stop = reply.optString("stop_reason")
            if (content.length() == 0) {
                reset()
                return "Pronto."
            }
            messages.put(JSONObject().put("role", "assistant").put("content", content))
            when (stop) {
                "refusal" -> {
                    reset()
                    return "Desculpe, nisso eu não posso ajudar."
                }
                "pause_turn" -> return@repeat
                "tool_use" -> {
                    val results = JSONArray()
                    for (i in 0 until content.length()) {
                        val block = content.getJSONObject(i)
                        if (block.optString("type") != "tool_use") continue
                        val (output, failed) = runTool(block.getString("name"), block.optJSONObject("input") ?: JSONObject())
                        val result = JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", block.getString("id"))
                            .put("content", output)
                        if (failed) result.put("is_error", true)
                        results.put(result)
                    }
                    messages.put(JSONObject().put("role", "user").put("content", results))
                    return@repeat
                }
                else -> {
                    val out = StringBuilder()
                    for (i in 0 until content.length()) {
                        val block = content.getJSONObject(i)
                        if (block.optString("type") == "text") out.append(block.optString("text")).append(' ')
                    }
                    return out.toString().trim().ifEmpty { "Pronto." }
                }
            }
        }
        reset()
        return "Isso ficou complicado demais. Pode pedir de outro jeito?"
    }

    private fun runTool(name: String, args: JSONObject): Pair<String, Boolean> {
        if (name in PhoneTools.NEEDS_CONFIRMATION && !confirm("Posso ${Logic.describeAction(name, args)}?")) {
            return "O usuário não autorizou." to true
        }
        return try {
            tools.run(name, args) to false
        } catch (e: ToolError) {
            (e.message ?: "Falhou.") to true
        } catch (e: SecurityException) {
            "O Android negou a permissão: ${e.message}" to true
        } catch (e: Exception) {
            "Falhou: ${e.message}" to true
        }
    }

    companion object {
        private const val MAX_ROUNDS = 8
        private const val MAX_MESSAGES = 40
    }
}
