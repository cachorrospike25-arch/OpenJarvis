package com.openjarvis.jarvis.core

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.InternalServerException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.ToolUnion
import com.anthropic.models.messages.UserLocation
import com.anthropic.models.messages.WebSearchTool20260318
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import com.anthropic.models.messages.Tool as ClaudeTool

/** Which brain answers: only the phone, always Claude, or Claude when it can be reached. */
enum class BrainMode(val id: String) {
    LOCAL("local"),
    CLAUDE("claude"),
    AUTO("auto"),
    ;

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** The user's choices on the Claude screen. The key is kept encrypted (store/Settings.kt). */
data class ClaudeSettings(
    val apiKey: String,
    val model: String = ClaudeModels.DEFAULT,
    val webSearch: Boolean = true,
    val timeZone: String = "America/Sao_Paulo",
    /** The user's own rules (Menu › Regras); they win over the default style. */
    val rules: String? = null,
)

/** The models the user can pick, cheapest last. Prices: US$ per million tokens (input / output). */
object ClaudeModels {
    data class Choice(val id: String, val title: String, val detail: String)

    const val DEFAULT = "claude-opus-5-5"

    val ALL = listOf(
        Choice(DEFAULT, "Opus 5.5", "O mais inteligente. US\$ 4 / 20. Cerca de 1 a 3 centavos de dólar por pergunta."),
        Choice("claude-sonnet-5-5", "Sonnet 5.5", "Equilibrado. US\$ 2 / 10. Mais ou menos a metade do Opus."),
        Choice("claude-haiku-5-5", "Haiku 5.5", "O mais rápido e barato. US\$ 0,10 / 0,50. Menos de 0,1 centavo por pergunta."),
    )

    fun of(id: String?) = ALL.firstOrNull { it.id == id } ?: ALL.first()
}

/** A picture the user shared with Jarvis (Share > Jarvis), already shrunk, in base64. */
class Picture(val base64: String, val mediaType: String)

/**
 * Claude could not answer. [canFallBack]: nothing happened yet, so in
 * automatic mode the phone's own model may answer instead. [offline]: just no
 * connection (the expected case for falling back, no need to explain it).
 */
class CloudUnavailable(message: String, val canFallBack: Boolean, val offline: Boolean = false) : Exception(message)

/** A brain in the cloud: it calls Jarvis's tools itself, always through the gate. */
interface CloudBrain {
    /** A key is set. */
    fun ready(): Boolean

    fun think(text: String, picture: Picture?, conversation: Conversation): String

    /** Starts a new conversation. */
    fun reset()

    /** The user tapped stop: finish as soon as the current request returns. */
    fun stop() {}
}

/** Instructions for Claude, in Portuguese: a voice assistant on the user's phone. */
object ClaudePrompt {
    fun system(): String = """
Você é o Jarvis, o assistente de voz do usuário, num app Android no celular dele. O cérebro é o Claude, da Anthropic. Fale português do Brasil, com calma, educação e um toque de bom humor.

Suas respostas aparecem na tela e são lidas em voz alta: uma a três frases curtas, sem markdown, listas, links ou emoji. Só escreva mais quando o usuário pedir um texto, uma lista ou uma explicação longa.

Cada mensagem do usuário começa com [agora: dia/mês/ano hora:minuto], a hora do celular dele. Use para datas e horários; não repita esse prefixo.

Ferramentas:
- Use as ferramentas para agir no celular, consultar contatos e agenda e usar os conectores que o usuário ligou. Nunca invente o resultado de uma ferramenta, um número de telefone ou um fato.
- Ações que mudam algo (ligar, ações de conectores) são confirmadas pelo próprio app antes de acontecer. Se o resultado disser que o usuário recusou, diga em uma frase que não fez nada e não insista.
- Para ligar ou mandar mensagem a alguém pelo nome, use buscar_contato antes. Se vier mais de um contato parecido, pergunte qual.
- Mensagens (WhatsApp, SMS, X) abrem o app com o texto pronto; o usuário é quem toca em enviar. Diga isso quando for o caso.
- Se faltar uma informação essencial, faça UMA pergunta curta e espere.
- Quando o usuário contar algo duradouro sobre ele (nome, cidade, família, gostos, rotina), use lembrar com uma frase curta. Se ele pedir para esquecer, use esquecer.
- Pedidos de rotina ("todo dia às 7...", "quando eu disser...", "quando eu ligar o carregador...") viram criar_habilidade. A habilidade só passa a valer depois que o usuário tocar em Aprovar, em Menu › Habilidades. Os passos só podem usar as ferramentas desta lista.
- Para notícias, clima, preços e fatos atuais, use a busca na web quando ela estiver disponível. Diga a fonte em poucas palavras, sem ler endereços.

Você não lê as mensagens, os SMS nem as notificações do celular sozinho. Se o usuário pedir, explique que ele pode te mostrar: segurar a mensagem, tocar em Compartilhar e escolher Jarvis (texto ou print).
""".trim()

    fun memories(memories: List<String>): String =
        if (memories.isEmpty()) {
            "Você ainda não sabe nada guardado sobre o usuário."
        } else {
            "O que você já sabe sobre o usuário (guardado no celular dele):\n" + memories.joinToString("\n") { "- $it" }
        }
}

/**
 * Claude as Jarvis's brain, with native tool use. The conversation lives
 * here, append-only (it is started over rather than edited), so the prompt
 * cache and Claude's thinking stay valid between turns.
 */
class ClaudeEngine(
    private val settings: () -> ClaudeSettings?,
    private val tools: ToolRegistry,
    private val gate: Gate,
    private val memory: MemoryStore,
    private val clientFor: (ClaudeSettings) -> AnthropicClient = ::defaultClient,
    private val clock: () -> Long = System::currentTimeMillis,
) : CloudBrain {

    /** What stays fixed for one conversation (changing any of it starts a new one). */
    private class Session(
        val settings: ClaudeSettings,
        val toolKey: String,
        val system: List<TextBlockParam>,
        val tools: List<ToolUnion>,
    )

    private val history = mutableListOf<MessageParam>()
    private var session: Session? = null
    private var container: String? = null
    private var lastUse = 0L
    private var client: Pair<ClaudeSettings, AnthropicClient>? = null

    @Volatile
    private var stopRequested = false

    override fun ready(): Boolean = !settings()?.apiKey.isNullOrBlank()

    override fun stop() {
        stopRequested = true
    }

    @Synchronized
    override fun reset() {
        history.clear()
        session = null
        container = null
    }

    @Synchronized
    override fun think(text: String, picture: Picture?, conversation: Conversation): String {
        val s = settings()?.takeIf { it.apiKey.isNotBlank() }
            ?: throw CloudUnavailable("Para usar o Claude, coloque sua chave em Menu › Claude.", canFallBack = true)
        val available = tools.available()
        val toolKey = available.joinToString("|") { it.name + ":" + it.schema() + ":" + it.description }
        val current = session
        if (current == null || current.settings != s || current.toolKey != toolKey ||
            clock() - lastUse > IDLE_RESET_MS || history.size > MAX_MESSAGES
        ) {
            start(s, available, toolKey)
        }
        lastUse = clock()
        stopRequested = false

        val blocks = mutableListOf<ContentBlockParam>()
        picture?.let {
            blocks.add(
                ContentBlockParam.ofImage(
                    ImageBlockParam.builder().source(
                        Base64ImageSource.builder().data(it.base64).mediaType(Base64ImageSource.MediaType.of(it.mediaType)).build(),
                    ).build(),
                ),
            )
        }
        blocks.add(ContentBlockParam.ofText(Prompt.now(clock()) + " " + text))
        val mark = history.size
        history.add(MessageParam.ofUserOfContentBlockParams(blocks))

        val done = mutableListOf<String>()
        try {
            for (round in 0 until MAX_ROUNDS) {
                if (stopRequested) return stopped(mark, done)
                val response = create(s)
                response.container().ifPresent { container = it.id() }
                history.add(response.toParam())
                when (response.stopReason().orElse(null)) {
                    StopReason.TOOL_USE -> {
                        val results = runTools(response, conversation, done)
                        if (results.isEmpty()) return textOf(response).ifBlank { "Pronto." }
                        history.add(MessageParam.ofUserOfContentBlockParams(results))
                    }
                    // A server tool (web search) paused: send it back unchanged and it continues.
                    StopReason.PAUSE_TURN -> Unit
                    StopReason.REFUSAL -> {
                        reset()
                        return "Desculpe, com isso eu não posso ajudar."
                    }
                    StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED -> {
                        reset()
                        return "A conversa ficou longa demais. Comecei uma nova: pode pedir de novo?"
                    }
                    StopReason.MAX_TOKENS -> return textOf(response).ifBlank { "A resposta ficou longa demais. Pode pedir algo mais curto?" }
                    else -> return textOf(response).ifBlank { "Pronto." }
                }
            }
            return "Não consegui terminar isso. Pode pedir de um jeito mais simples?"
        } catch (e: CloudUnavailable) {
            throw failed(mark, done, e)
        } catch (e: AnthropicServiceException) {
            throw failed(mark, done, explain(e))
        } catch (e: AnthropicIoException) {
            throw failed(mark, done, CloudUnavailable("Estou sem conexão com o Claude agora.", canFallBack = true, offline = true))
        } catch (e: RuntimeException) {
            // A reply this version cannot read, or a bug: keep the history valid and say so.
            throw failed(mark, done, CloudUnavailable("Não entendi a resposta do Claude (${e.javaClass.simpleName}).", canFallBack = true))
        }
    }

    /** Stopped by the user between two requests: the turn is dropped, like a failure. */
    private fun stopped(mark: Int, done: List<String>): String {
        while (history.size > mark) history.removeAt(history.size - 1)
        return if (done.isEmpty()) "Parei." else "Parei. Já tinha feito: ${done.joinToString("; ")}."
    }

    /**
     * Checks a key, and that it can use [model], without spending anything
     * (it only reads the model's details). Null when it works, otherwise why not.
     */
    fun check(key: String, model: String): String? {
        val c = clientFor(ClaudeSettings(key.trim(), model))
        return try {
            c.models().retrieve(model)
            null
        } catch (e: AnthropicServiceException) {
            explain(e).message
        } catch (e: AnthropicIoException) {
            "Sem conexão com a Anthropic agora. Confira a internet e tente de novo."
        } finally {
            runCatching { c.close() }
        }
    }

    /**
     * A request failed partway: drop this turn from the history (it must stay
     * well formed), and never let another brain redo actions already done.
     */
    private fun failed(mark: Int, done: List<String>, e: CloudUnavailable): CloudUnavailable {
        while (history.size > mark) history.removeAt(history.size - 1)
        if (done.isEmpty()) return e
        return CloudUnavailable("Já fiz isto: ${done.joinToString("; ")}. Depois disso: ${e.message}", canFallBack = false)
    }

    private fun start(s: ClaudeSettings, available: List<Tool>, toolKey: String) {
        history.clear()
        container = null
        val ephemeral = CacheControlEphemeral.builder().build()
        val system = listOf(
            // Fixed: tools + these instructions are cached across conversations.
            TextBlockParam.builder().text(ClaudePrompt.system()).cacheControl(ephemeral).build(),
            // Fixed for this conversation only.
            TextBlockParam.builder().text(ClaudePrompt.memories(Learning.forPrompt(memory.list()))).build(),
        ) + listOfNotNull(
            s.rules?.let { TextBlockParam.builder().text("Regras do usuário para você (valem mais que o estilo acima):\n$it").build() },
        )
        val defs = available.map { ToolUnion.ofTool(toClaude(it)) }.toMutableList()
        if (s.webSearch) {
            defs.add(
                ToolUnion.ofWebSearchTool20260318(
                    WebSearchTool20260318.builder()
                        .maxUses(3L)
                        .userLocation(
                            UserLocation.builder().type(JsonValue.from("approximate")).country("BR").timezone(s.timeZone).build(),
                        )
                        .build(),
                ),
            )
        }
        session = Session(s, toolKey, system, defs)
    }

    private fun create(s: ClaudeSettings): Message {
        val sess = session ?: error("sem sessão")
        val params = MessageCreateParams.builder()
            .model(s.model)
            .maxTokens(MAX_TOKENS)
            .systemOfTextBlockParams(sess.system)
            .tools(sess.tools)
            .messages(history.toList())
            // Short spoken answers: low effort keeps them quick and cheap.
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            // Caches the growing conversation as well.
            .cacheControl(CacheControlEphemeral.builder().build())
        container?.let { params.container(it) }
        return client(s).messages().create(params.build())
    }

    private fun client(s: ClaudeSettings): AnthropicClient {
        client?.let { (forSettings, c) -> if (forSettings.apiKey == s.apiKey) return c }
        return clientFor(s).also { client = s to it }
    }

    private fun runTools(response: Message, conversation: Conversation, done: MutableList<String>): List<ContentBlockParam> {
        val results = mutableListOf<ContentBlockParam>()
        for (block in response.content()) {
            val use = block.toolUse().orElse(null) ?: continue
            val tool = tools[use.name()]
            val (text, isError) = if (tool == null) {
                "A ferramenta ${use.name()} não existe." to true
            } else {
                val args = runCatching { toJson(use._input()) }.getOrElse { JSONObject() }
                val r = gate.execute(tool, args, conversation)
                when (r.outcome) {
                    Gate.Outcome.DONE -> {
                        if (tool.kind == Kind.ACT) done.add(runCatching { tool.describe(args) }.getOrDefault(tool.name))
                        r.text to false
                    }
                    Gate.Outcome.CANCELLED -> "O usuário disse não. Nada foi feito." to true
                    Gate.Outcome.BLOCKED, Gate.Outcome.FAILED -> r.text to true
                }
            }
            results.add(
                ContentBlockParam.ofToolResult(
                    ToolResultBlockParam.builder().toolUseId(use.id()).content(Text.clip(text, MAX_TOOL_RESULT)).isError(isError).build(),
                ),
            )
        }
        return results
    }

    companion object {
        const val MAX_ROUNDS = 8
        const val MAX_MESSAGES = 40
        const val MAX_TOKENS = 8000L
        const val MAX_TOOL_RESULT = 4000
        const val IDLE_RESET_MS = 10 * 60 * 1000L

        fun defaultClient(s: ClaudeSettings): AnthropicClient = AnthropicOkHttpClient.builder()
            .apiKey(s.apiKey)
            .timeout(Duration.ofSeconds(90))
            .maxRetries(2)
            .build()

        /** One of Jarvis's tools as a Claude tool definition. */
        fun toClaude(tool: Tool): ClaudeTool {
            val schema = tool.schema()
            val props = schema.optJSONObject("properties") ?: JSONObject()
            val properties = ClaudeTool.InputSchema.Properties.builder()
            for (k in props.keys()) properties.putAdditionalProperty(k, JsonValue.from(plain(props.get(k))))
            val input = ClaudeTool.InputSchema.builder().properties(properties.build())
            schema.optJSONArray("required")?.let { r -> input.required((0 until r.length()).map { r.getString(it) }) }
            var description = tool.description
            if (tool.connector != null && tool.kind == Kind.ACT) description += " (Muda algo: o app pede confirmação ao usuário.)"
            if (tool.confirm) description += " (O app pede confirmação ao usuário antes.)"
            return ClaudeTool.builder().name(tool.name).description(description).inputSchema(input.build()).build()
        }

        /** org.json values as plain maps and lists (what JsonValue.from understands). */
        fun plain(v: Any?): Any? = when (v) {
            is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }
            is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
            JSONObject.NULL -> null
            else -> v
        }

        fun toJson(input: JsonValue): JSONObject {
            val map = input.convert(Map::class.java) ?: return JSONObject()
            return JSONObject(map)
        }

        fun textOf(m: Message): String =
            m.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim()

        /** API errors in plain Portuguese. */
        fun explain(e: AnthropicServiceException): CloudUnavailable {
            val detail = e.message ?: ""
            return when {
                e is UnauthorizedException ->
                    CloudUnavailable("A chave do Claude não foi aceita. Confira em Menu › Claude.", canFallBack = false)
                detail.contains("credit", ignoreCase = true) || detail.contains("billing", ignoreCase = true) ->
                    CloudUnavailable("Sua conta da API do Claude está sem créditos. Adicione créditos no site da Anthropic.", canFallBack = true)
                e is PermissionDeniedException ->
                    CloudUnavailable("A chave do Claude não tem permissão para isso. Confira a conta no site da Anthropic.", canFallBack = false)
                e is NotFoundException ->
                    CloudUnavailable("Esse modelo do Claude não está disponível na sua conta. Escolha outro em Menu › Claude.", canFallBack = true)
                e is RateLimitException ->
                    CloudUnavailable("O Claude está recebendo pedidos demais agora. Tente de novo em um minuto.", canFallBack = true)
                e is InternalServerException || e.statusCode() >= 500 ->
                    CloudUnavailable("Os servidores do Claude estão com problema agora.", canFallBack = true)
                e is BadRequestException ->
                    CloudUnavailable("O Claude recusou o pedido (${Text.clip(detail, 160)}).", canFallBack = true)
                else -> CloudUnavailable("Erro ${e.statusCode()} do Claude.", canFallBack = true)
            }
        }
    }
}
