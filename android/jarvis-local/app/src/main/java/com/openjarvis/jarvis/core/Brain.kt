package com.openjarvis.jarvis.core

import org.json.JSONObject

/** The local language model, as the brain sees it (llm/LocalModel.kt on the phone). */
interface ChatModel {
    /** Starts over with these instructions (slow once; cached afterwards). */
    fun prime(system: String)

    /** Back to just the instructions. */
    fun reset()

    /** Adds a turn without asking for a reply. */
    fun append(role: Role, text: String)

    /** Adds a turn and returns the model's reply, which must match [grammar]. */
    fun send(role: Role, text: String, grammar: String): String

    /** Stops a reply that is being written. */
    fun stop()
}

enum class Role { USER, TOOL }

class ContextFullException : Exception("contexto cheio")

/**
 * Decides what to do with what the user said: a skill phrase, the fast
 * path, then Claude or the local model with tools, as the user chose.
 * Runs on a worker thread, one request at a time.
 */
class Brain(
    private val model: () -> ChatModel?,
    val tools: ToolRegistry,
    val gate: Gate,
    val memory: MemoryStore,
    val skills: SkillBook,
    private val cloud: () -> CloudBrain? = { null },
    private val mode: () -> BrainMode = { BrainMode.LOCAL },
    /** Whether the local model is downloaded (without loading it). */
    private val hasLocalModel: () -> Boolean = { true },
    /** The user's own rules (Menu › Regras), or null for the default ones. */
    private val rules: () -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var primedFor: String? = null
    private var lastUse = 0L
    private var turns = 0
    private var cachedGrammar: Pair<List<String>, String>? = null

    @Volatile
    private var current: ChatModel? = null

    fun stop() {
        current?.stop()
        cloud()?.stop()
    }

    /** Which brain will answer a free question now ("claude", "local" or null for none). */
    fun activeBrain(): String? {
        val c = cloud()?.takeIf { it.ready() }
        return when (mode()) {
            BrainMode.CLAUDE -> if (c != null) "claude" else null
            BrainMode.AUTO -> if (c != null) "claude" else if (hasLocalModel()) "local" else null
            BrainMode.LOCAL -> if (hasLocalModel()) "local" else null
        }
    }

    @Synchronized
    fun handle(input: String, conversation: Conversation, picture: Picture? = null): String {
        val text = input.trim().ifEmpty { if (picture != null) "O que tem nesta imagem?" else return "" }

        if (picture == null) {
            phraseSkill(text)?.let { return runSkill(it, conversation) }

            when (val route = Router.route(text, clock())) {
                is Router.Route.Answer -> return route.text
                is Router.Route.Call -> tools[route.tool]?.let { return gate.execute(it, route.args, conversation).text }
                is Router.Route.Search -> return search(route.query, text, conversation)
                Router.Route.NewConversation -> {
                    cloud()?.reset()
                    primedFor?.let { _ -> model()?.let { startConversation(it) } }
                    return "Pronto, começamos uma conversa nova."
                }
                null -> Unit
            }
        }

        val c = cloud()?.takeIf { it.ready() }
        when (mode()) {
            BrainMode.CLAUDE -> return askCloud(c ?: return NO_KEY, text, picture, conversation).getOrElse { it.message ?: NO_KEY }
            BrainMode.AUTO -> if (c != null) {
                val answer = askCloud(c, text, picture, conversation)
                answer.getOrNull()?.let { return it }
                val e = answer.exceptionOrNull() as? CloudUnavailable
                if (e == null || !e.canFallBack || picture != null || !hasLocalModel()) {
                    return answer.exceptionOrNull()?.message ?: "Não consegui falar com o Claude."
                }
                // Claude can't answer right now: the phone's own model takes over.
                if (!e.offline) conversation.note("${e.message} Vou responder com a IA do celular.")
            }
            BrainMode.LOCAL -> Unit
        }
        if (picture != null) return NO_VISION
        return askLocal(text, conversation)
    }

    private fun askCloud(c: CloudBrain, text: String, picture: Picture?, conversation: Conversation): Result<String> =
        try {
            Result.success(c.think(text, picture, conversation))
        } catch (e: CloudUnavailable) {
            Result.failure(e)
        }

    private fun askLocal(text: String, conversation: Conversation, found: String? = null): String {
        val m = model() ?: return NO_MODEL
        current = m
        try {
            return think(m, text, conversation, found)
        } finally {
            current = null
        }
    }

    /** "pesquisa ...": the search runs first; the brain in use answers with the results. */
    private fun search(query: String, text: String, conversation: Conversation): String {
        val tool = tools["pesquisar"] ?: return "Não tenho a ferramenta de pesquisa."
        val result = gate.execute(tool, JSONObject().put("consulta", query), conversation)
        if (result.outcome != Gate.Outcome.DONE) return result.text
        cloud()?.takeIf { it.ready() && mode() != BrainMode.LOCAL }?.let { c ->
            askCloud(c, "$text\n\nResultados da internet:\n${result.text}", null, conversation).getOrNull()?.let { return it }
        }
        if (!hasLocalModel()) return "Achei isto na internet:\n" + result.text
        return askLocal(text, conversation, result.text)
    }

    private fun think(m: ChatModel, text: String, conversation: Conversation, found: String? = null): String {
        if (primedFor == null || clock() - lastUse > IDLE_RESET_MS || turns >= MAX_TURNS) startConversation(m)
        lastUse = clock()
        val grammar = grammar()
        var role = Role.USER
        var message = Prompt.now(clock()) + " " + text +
            (found?.let { "\n\nResultados da internet (resuma em poucas frases e diga de onde veio):\n$it" } ?: "")
        repeat(MAX_ROUNDS) {
            val raw = try {
                m.send(role, message, grammar)
            } catch (e: ContextFullException) {
                // Too long: start over with just this request.
                startConversation(m)
                if (role != Role.USER) return "A conversa ficou longa demais. Pode pedir de novo?"
                m.send(role, message, grammar)
            }
            turns++
            when (val reply = Reply.parse(raw)) {
                is Reply.Answer -> return reply.text.ifBlank { "Pronto." }
                is Reply.Invalid -> return "Desculpe, me confundi. Pode falar de outro jeito?"
                is Reply.Call -> {
                    val tool = tools[reply.tool]
                    if (tool == null) {
                        role = Role.TOOL
                        message = "Erro: a ferramenta ${reply.tool} não existe."
                        return@repeat
                    }
                    val result = gate.execute(tool, reply.args, conversation)
                    when (result.outcome) {
                        Gate.Outcome.CANCELLED, Gate.Outcome.BLOCKED -> {
                            m.append(Role.TOOL, result.text)
                            return if (result.outcome == Gate.Outcome.CANCELLED) "Tudo bem, não fiz nada." else result.text
                        }
                        Gate.Outcome.DONE -> if (tool.connector == null && tool.kind == Kind.ACT && tool.name != Grammar.SKILL_TOOL) {
                            // A phone action already says what it did: no need for another model round.
                            m.append(Role.TOOL, result.text)
                            return result.text
                        }
                        Gate.Outcome.FAILED -> Unit
                    }
                    role = Role.TOOL
                    message = result.text
                }
            }
        }
        return "Não consegui terminar isso. Pode pedir de um jeito mais simples?"
    }

    private fun startConversation(m: ChatModel) {
        val system = Prompt.system(tools.available(), Learning.forPrompt(memory.list()), rules())
        if (system != primedFor) {
            m.prime(system)
            primedFor = system
        } else {
            m.reset()
        }
        turns = 0
    }

    private fun grammar(): String {
        val available = tools.available()
        val names = available.map { it.name + "/" + it.params.joinToString(",") { p -> p.name + ":" + p.type } }
        cachedGrammar?.let { (key, g) -> if (key == names) return g }
        return Grammar.build(available).also { cachedGrammar = names to it }
    }

    /** Prepares the model in advance (right after it loads), so the first answer is fast. */
    @Synchronized
    fun warmUp() {
        val m = model() ?: return
        if (primedFor == null) startConversation(m)
    }

    /** Forget the cached instructions (model changed). */
    @Synchronized
    fun forgetModel() {
        primedFor = null
        turns = 0
    }

    // ------------------------------------------------------------- skills

    fun parse(v: SkillVersion): Skill? = Skills.check(v.json, tools, gate).skill

    private fun phraseSkill(text: String): Skill? =
        skills.running().asSequence().mapNotNull { parse(it) }.firstOrNull { Skills.matchesPhrase(it.trigger, text) }

    /** Runs the steps in order; actions still ask for confirmation. */
    fun runSkill(skill: Skill, conversation: Conversation): String {
        val out = mutableListOf<String>()
        for (step in skill.steps) {
            when (step) {
                is Step.Say -> out.add(step.text)
                is Step.Use -> {
                    val tool = tools[step.tool]
                    if (tool == null) {
                        out.add("A ferramenta ${step.tool} não existe mais; parei a habilidade ${skill.name}.")
                        break
                    }
                    if (out.isNotEmpty() && step.confirm) {
                        // Say what came before the question, so the order makes sense.
                        conversation.note(out.joinToString(" "))
                        out.clear()
                    }
                    val result = gate.execute(tool, step.args, conversation, extraConfirm = step.confirm)
                    when (result.outcome) {
                        Gate.Outcome.DONE -> if (step.speakResult) out.add(result.text)
                        Gate.Outcome.CANCELLED -> out.add("Pulei: ${tool.describe(step.args)}.")
                        Gate.Outcome.BLOCKED, Gate.Outcome.FAILED -> {
                            out.add(result.text)
                            out.add("Parei a habilidade ${skill.name}.")
                            break
                        }
                    }
                }
            }
        }
        return out.joinToString(" ").ifBlank { "Habilidade ${skill.name} feita." }
    }

    companion object {
        const val MAX_ROUNDS = 4
        const val MAX_TURNS = 12
        const val IDLE_RESET_MS = 10 * 60 * 1000L
        const val NO_MODEL = "Ainda não tenho um cérebro para isso. Baixe a IA do celular em Menu, Modelo de IA. " +
            "Até lá eu entendo hora, data, lanterna, alarme, timer, volume, bateria, clima, VPN, logins e pesquisas na internet."
        const val NO_KEY = "Para usar o Claude, coloque sua chave em Menu, Claude."
        const val NO_VISION = "A IA do celular não lê imagens. Para eu ler prints e fotos, ligue o Claude em Menu, Claude."
    }
}

/** Jarvis's own tools: learning facts and proposing skills. */
object JarvisTools {
    /** The recipe format of a skill (core/Skills.kt), for Claude. */
    fun skillSchema(): JSONObject = JSONObject(
        """
{"type": "object",
 "properties": {
  "nome": {"type": "string", "description": "Nome curto da habilidade."},
  "descricao": {"type": "string", "description": "Uma frase sobre o que ela faz."},
  "gatilho": {"type": "object",
   "description": "Quando ela roda.",
   "properties": {
    "tipo": {"type": "string", "enum": ["frase", "horario", "evento"]},
    "valor": {"type": "string", "description": "frase: o que o usuário diz (3 a 80 letras); horario: HH:MM; evento: um de ${Grammar.EVENTS.joinToString(", ")}."},
    "dias": {"type": "string", "enum": ["todos", "uteis", "fim_de_semana"], "description": "Só para horario."}
   },
   "required": ["tipo", "valor"]},
  "passos": {"type": "array", "minItems": 1, "maxItems": ${Skills.MAX_STEPS},
   "description": "Em ordem. Cada passo tem \"dizer\" (uma frase) OU \"ferramenta\" com \"args\".",
   "items": {"type": "object",
    "properties": {
     "dizer": {"type": "string"},
     "ferramenta": {"type": "string", "description": "Nome de uma das ferramentas do Jarvis (nunca criar_habilidade)."},
     "args": {"type": "object"},
     "confirmar": {"type": "boolean", "description": "Perguntar antes deste passo. Passos que mudam algo sempre perguntam."},
     "falar_resultado": {"type": "boolean"}
    }}}
 },
 "required": ["nome", "gatilho", "passos"]}
""".trimIndent(),
    )

    fun register(
        registry: ToolRegistry,
        memory: MemoryStore,
        skills: SkillBook,
        gate: Gate,
        onSkillProposed: (SkillVersion, Skill) -> Unit,
    ) {
        registry.add(
            SimpleTool(
                "lembrar", "Guarda um fato duradouro sobre o usuário.",
                listOf(Param("fato", "string", required = true)),
                describeWith = { "guardar \"${it.optString("fato")}\"" },
            ) { a ->
                val m = Learning.remember(memory, a.optString("fato")) ?: throw ToolError("Fato vazio.")
                "Guardei: ${m.text}"
            },
        )
        registry.add(
            SimpleTool(
                "esquecer", "Apaga da memória os fatos sobre um assunto.",
                listOf(Param("assunto", "string", required = true)),
                describeWith = { "esquecer \"${it.optString("assunto")}\"" },
            ) { a ->
                val gone = Learning.forget(memory, a.optString("assunto"))
                if (gone.isEmpty()) "Não achei nada sobre isso na memória." else "Esqueci: " + gone.joinToString("; ") { it.text }
            },
        )
        registry.add(
            SimpleTool(
                Grammar.SKILL_TOOL,
                "Cria uma habilidade (rotina) com gatilho e passos; o usuário precisa aprovar.",
                listOf(Param("nome", "string", required = true), Param("gatilho", "object", required = true), Param("passos", "array", required = true)),
                describeWith = { "criar a habilidade \"${it.optString("nome")}\"" },
                fullSchema = skillSchema(),
            ) { a ->
                val checked = Skills.check(a, registry, gate)
                val skill = checked.skill
                if (!checked.ok || skill == null) {
                    throw ToolError("A habilidade tem problemas: " + checked.errors.joinToString("; ") + ".")
                }
                val v = skills.propose(JSONObject(a.toString()).toString())
                onSkillProposed(v, skill)
                "Preparei a habilidade \"${skill.name}\" (${Skills.describeTrigger(skill.trigger)}). " +
                    "Ela só vai funcionar depois que você tocar em Aprovar, em Menu, Habilidades."
            },
        )
    }
}
