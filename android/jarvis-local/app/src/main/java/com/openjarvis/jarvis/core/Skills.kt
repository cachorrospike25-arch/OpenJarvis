package com.openjarvis.jarvis.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/**
 * Skills are declarative recipes: a trigger plus steps that use tools Jarvis
 * already has. They hold data only, never code: there is no field that can
 * download or run anything new. A skill works only after the user taps Aprovar.
 *
 * {"nome": "Bom dia",
 *  "gatilho": {"tipo": "horario", "valor": "07:00", "dias": "uteis"},
 *  "passos": [{"dizer": "Bom dia!"}, {"ferramenta": "agenda", "args": {"dias": 1}}]}
 */
data class Trigger(val type: String, val value: String, val days: String = "todos")

sealed class Step {
    data class Say(val text: String) : Step()
    data class Use(val tool: String, val args: JSONObject, val confirm: Boolean, val speakResult: Boolean) : Step()
}

data class Skill(val name: String, val trigger: Trigger, val steps: List<Step>)

object Skills {
    const val MAX_STEPS = 10
    private val TOP_KEYS = setOf("nome", "descricao", "gatilho", "passos")
    private val TRIGGER_KEYS = setOf("tipo", "valor", "dias")
    private val STEP_KEYS = setOf("dizer", "ferramenta", "args", "confirmar", "falar_resultado")
    private val DAYS = setOf("todos", "uteis", "fim_de_semana")
    private val UNSAFE_LINK = Regex("^\\s*(javascript|intent|file|content|data):", RegexOption.IGNORE_CASE)

    class Checked(val skill: Skill?, val errors: List<String>) {
        val ok get() = skill != null && errors.isEmpty()
    }

    fun check(json: String, tools: ToolRegistry, gate: Gate): Checked {
        val obj = try {
            JSONObject(json)
        } catch (e: JSONException) {
            return Checked(null, listOf("o texto não é um JSON válido"))
        }
        return check(obj, tools, gate)
    }

    fun check(obj: JSONObject, tools: ToolRegistry, gate: Gate): Checked {
        val errors = mutableListOf<String>()
        for (k in obj.keys()) if (k !in TOP_KEYS) errors.add("campo desconhecido \"$k\" (receitas só têm nome, gatilho e passos)")

        val name = obj.opt("nome") as? String
        if (name.isNullOrBlank() || name.length > 60) errors.add("o nome deve ter de 1 a 60 letras")

        val trigger = (obj.opt("gatilho") as? JSONObject)?.let { checkTrigger(it, errors) }
            ?: run { errors.add("falta o gatilho (frase, horário ou evento)"); null }

        val steps = mutableListOf<Step>()
        val list = obj.opt("passos") as? JSONArray
        if (list == null || list.length() == 0) {
            errors.add("falta pelo menos um passo")
        } else if (list.length() > MAX_STEPS) {
            errors.add("no máximo $MAX_STEPS passos")
        } else {
            for (i in 0 until list.length()) {
                val step = list.opt(i) as? JSONObject
                if (step == null) {
                    errors.add("o passo ${i + 1} não é um objeto")
                    continue
                }
                checkStep(i + 1, step, tools, gate, errors)?.let(steps::add)
            }
        }
        val skill = if (errors.isEmpty() && name != null && trigger != null) Skill(name.trim(), trigger, steps) else null
        return Checked(skill, errors)
    }

    private fun checkTrigger(t: JSONObject, errors: MutableList<String>): Trigger? {
        for (k in t.keys()) if (k !in TRIGGER_KEYS) errors.add("campo desconhecido \"$k\" no gatilho")
        val type = t.opt("tipo") as? String
        val value = (t.opt("valor") as? String)?.trim() ?: ""
        val days = (t.opt("dias") as? String) ?: "todos"
        when (type) {
            "frase" -> if (Text.bare(value).length < 3 || value.length > 80) {
                errors.add("a frase do gatilho deve ter de 3 a 80 letras")
                return null
            }
            "horario" -> {
                if (parseTime(value) == null) {
                    errors.add("horário inválido \"$value\" (use HH:MM, de 00:00 a 23:59)")
                    return null
                }
                if (days !in DAYS) {
                    errors.add("dias deve ser todos, uteis ou fim_de_semana")
                    return null
                }
            }
            "evento" -> if (value !in Grammar.EVENTS) {
                errors.add("evento desconhecido \"$value\" (use: ${Grammar.EVENTS.joinToString(", ")})")
                return null
            }
            else -> {
                errors.add("o tipo do gatilho deve ser frase, horario ou evento")
                return null
            }
        }
        if (type != "horario" && t.has("dias")) errors.add("\"dias\" só vale para gatilho de horário")
        return Trigger(type, value, days)
    }

    private fun checkStep(n: Int, s: JSONObject, tools: ToolRegistry, gate: Gate, errors: MutableList<String>): Step? {
        for (k in s.keys()) if (k !in STEP_KEYS) errors.add("campo desconhecido \"$k\" no passo $n")
        val say = s.opt("dizer")
        val toolName = s.opt("ferramenta")
        if ((say == null) == (toolName == null)) {
            errors.add("o passo $n deve ter \"dizer\" ou \"ferramenta\" (um dos dois)")
            return null
        }
        if (say != null) {
            if (say !is String || say.isBlank() || say.length > 300) {
                errors.add("o texto do passo $n deve ter de 1 a 300 letras")
                return null
            }
            if (s.has("args") || s.has("confirmar") || s.has("falar_resultado")) {
                errors.add("o passo $n só fala: não leva args")
            }
            return Step.Say(say.trim())
        }
        if (toolName !is String) {
            errors.add("o nome da ferramenta do passo $n deve ser texto")
            return null
        }
        if (toolName == Grammar.SKILL_TOOL) {
            errors.add("uma habilidade não pode criar outra habilidade (passo $n)")
            return null
        }
        val tool = tools[toolName]
        if (tool == null) {
            errors.add("a ferramenta \"$toolName\" do passo $n não existe")
            return null
        }
        val args = s.opt("args") ?: JSONObject()
        if (args !is JSONObject) {
            errors.add("os args do passo $n devem ser um objeto")
            return null
        }
        Args.problems(tool, args).forEach { errors.add("passo $n: $it") }
        for (k in args.keys()) {
            val v = args.opt(k)
            if (v is String && UNSAFE_LINK.containsMatchIn(v)) errors.add("passo $n: o valor de \"$k\" não é permitido")
        }
        val confirmField = s.opt("confirmar")
        if (confirmField != null && confirmField !is Boolean) errors.add("\"confirmar\" do passo $n deve ser true ou false")
        val speak = s.opt("falar_resultado")
        if (speak != null && speak !is Boolean) errors.add("\"falar_resultado\" do passo $n deve ser true ou false")
        val mustConfirm = gate.needsConfirmation(tool)
        if (mustConfirm && confirmField == false) {
            errors.add("o passo $n (${tool.name}) muda algo e sempre pede confirmação; não dá para tirar")
        }
        return Step.Use(toolName, args, mustConfirm || confirmField == true, speak as? Boolean ?: (tool.kind == Kind.READ))
    }

    fun parseTime(value: String): Pair<Int, Int>? {
        val m = Regex("^([01]?[0-9]|2[0-3]):([0-5][0-9])$").find(value.trim()) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    /** Plain Portuguese explanation shown before the user approves. */
    fun explain(skill: Skill, tools: ToolRegistry): String {
        val sb = StringBuilder()
        sb.append("Quando: ").append(describeTrigger(skill.trigger)).append(".\n")
        sb.append("O que faz:\n")
        skill.steps.forEachIndexed { i, step ->
            sb.append(i + 1).append(". ")
            when (step) {
                is Step.Say -> sb.append("diz \"").append(step.text).append("\"")
                is Step.Use -> {
                    val tool = tools[step.tool]
                    val what = tool?.let { runCatching { it.describe(step.args) }.getOrNull() } ?: "usar ${step.tool}"
                    val where = tool?.connector?.let { " no ${it.name}" } ?: ""
                    if (step.confirm) sb.append("pergunta se pode e, se você disser sim, ")
                    sb.append(what).append(where)
                    if (step.speakResult) sb.append(" e fala o resultado")
                }
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    fun describeTrigger(t: Trigger): String = when (t.type) {
        "frase" -> "quando você disser \"${t.value}\""
        "horario" -> when (t.days) {
            "uteis" -> "de segunda a sexta às ${t.value}"
            "fim_de_semana" -> "sábado e domingo às ${t.value}"
            else -> "todo dia às ${t.value}"
        }
        else -> when (t.value) {
            "carregador_conectado" -> "quando o carregador for conectado"
            "carregador_desconectado" -> "quando o carregador for desconectado"
            "fone_conectado" -> "quando um fone com fio for conectado"
            "fone_desconectado" -> "quando o fone com fio for desconectado"
            "ao_ligar_celular" -> "quando o celular ligar"
            else -> "no evento ${t.value}"
        }
    }

    /** Next time a time trigger fires after [now] (milliseconds), or null. */
    fun nextTime(t: Trigger, now: Long): Long? {
        if (t.type != "horario") return null
        val (h, m) = parseTime(t.value) ?: return null
        val c = Calendar.getInstance().apply { timeInMillis = now }
        c.set(Calendar.HOUR_OF_DAY, h)
        c.set(Calendar.MINUTE, m)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        repeat(8) {
            if (c.timeInMillis > now && dayOk(t.days, c.get(Calendar.DAY_OF_WEEK))) return c.timeInMillis
            c.add(Calendar.DAY_OF_MONTH, 1)
        }
        return null
    }

    private fun dayOk(days: String, dow: Int): Boolean {
        val weekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
        return when (days) {
            "uteis" -> !weekend
            "fim_de_semana" -> weekend
            else -> true
        }
    }

    /** Does what the user said start a phrase skill? */
    fun matchesPhrase(t: Trigger, said: String): Boolean {
        if (t.type != "frase") return false
        val phrase = Text.bare(t.value)
        val heard = Text.bare(Text.stripWakeWord(said))
        if (phrase.isEmpty() || heard.isEmpty()) return false
        return heard == phrase || (phrase.contains(' ') && Regex("\\b" + Regex.escape(phrase) + "\\b").containsMatchIn(heard))
    }
}

/** One saved version of a skill. Every change is a new version: nothing is lost. */
data class SkillVersion(
    val skillId: String,
    val version: Int,
    val json: String,
    val status: SkillStatus,
    val created: Long,
)

enum class SkillStatus(val label: String) {
    PENDING("esperando aprovação"),
    APPROVED("aprovada"),
    REJECTED("recusada"),
    UNDONE("desfeita"),
}

interface SkillStorage {
    fun versions(): List<SkillVersion>
    fun save(v: SkillVersion)
    fun deleteSkill(skillId: String)
    fun paused(): Set<String>
    fun setPaused(skillId: String, paused: Boolean)
}

class InMemorySkillStorage : SkillStorage {
    private val list = mutableListOf<SkillVersion>()
    private val pausedIds = mutableSetOf<String>()

    @Synchronized override fun versions() = list.toList()

    @Synchronized override fun save(v: SkillVersion) {
        list.removeAll { it.skillId == v.skillId && it.version == v.version }
        list.add(v)
    }

    @Synchronized override fun deleteSkill(skillId: String) {
        list.removeAll { it.skillId == skillId }
        pausedIds.remove(skillId)
    }

    @Synchronized override fun paused() = pausedIds.toSet()

    @Synchronized override fun setPaused(skillId: String, paused: Boolean) {
        if (paused) pausedIds.add(skillId) else pausedIds.remove(skillId)
    }
}

/** Skills with versions, approval and undo. */
class SkillBook(private val storage: SkillStorage, private val clock: () -> Long = System::currentTimeMillis) {

    /** A new skill, or a new version of one, waiting for the user's approval. */
    @Synchronized
    fun propose(json: String, skillId: String? = null): SkillVersion {
        val id = skillId ?: UUID.randomUUID().toString()
        val next = (storage.versions().filter { it.skillId == id }.maxOfOrNull { it.version } ?: 0) + 1
        // Only one pending version per skill: an older pending one is replaced.
        storage.versions().filter { it.skillId == id && it.status == SkillStatus.PENDING }
            .forEach { storage.save(it.copy(status = SkillStatus.REJECTED)) }
        val v = SkillVersion(id, next, JSONObject(json).toString(), SkillStatus.PENDING, clock())
        storage.save(v)
        return v
    }

    @Synchronized
    fun approve(skillId: String, version: Int): Boolean = mark(skillId, version, SkillStatus.APPROVED)

    @Synchronized
    fun reject(skillId: String, version: Int): Boolean = mark(skillId, version, SkillStatus.REJECTED)

    private fun mark(skillId: String, version: Int, status: SkillStatus): Boolean {
        val v = storage.versions().firstOrNull { it.skillId == skillId && it.version == version } ?: return false
        if (v.status != SkillStatus.PENDING) return false
        storage.save(v.copy(status = status))
        return true
    }

    /** Undoes the active version: the previous approved one (if any) takes over. */
    @Synchronized
    fun undo(skillId: String): Boolean {
        val current = active(skillId) ?: return false
        storage.save(current.copy(status = SkillStatus.UNDONE))
        return true
    }

    fun active(skillId: String): SkillVersion? = storage.versions()
        .filter { it.skillId == skillId && it.status == SkillStatus.APPROVED }
        .maxByOrNull { it.version }

    /** Approved, not paused: the skills that can run now. */
    fun running(): List<SkillVersion> {
        val paused = storage.paused()
        return skillIds().mapNotNull { active(it) }.filter { it.skillId !in paused }
    }

    fun pending(): List<SkillVersion> = storage.versions().filter { it.status == SkillStatus.PENDING }

    fun history(skillId: String): List<SkillVersion> =
        storage.versions().filter { it.skillId == skillId }.sortedByDescending { it.version }

    fun skillIds(): List<String> =
        storage.versions().sortedBy { it.created }.map { it.skillId }.distinct()

    fun isPaused(skillId: String) = skillId in storage.paused()

    fun setPaused(skillId: String, paused: Boolean) = storage.setPaused(skillId, paused)

    fun delete(skillId: String) = storage.deleteSkill(skillId)
}
