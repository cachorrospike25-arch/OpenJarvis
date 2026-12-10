package com.openjarvis.jarvis.core

import org.json.JSONObject

/**
 * Where a conversation happens: the chat screen or the voice in the
 * background. All calls block the worker thread until the user answers.
 */
interface Conversation {
    /** A short note in the chat (or spoken, in voice mode). */
    fun note(text: String)

    /** Asks a yes/no question by voice or tap. Silence or doubt counts as no. */
    fun confirm(question: String): Boolean

    /** Asks one short question and returns the answer (null for silence). */
    fun ask(question: String): String?
}

/** One line of the activity log the user can read in the app. */
data class LogEntry(
    val time: Long,
    val source: String,
    val action: String,
    val detail: String,
    val result: String,
)

interface ActivityLog {
    fun add(entry: LogEntry)
}

/**
 * Every tool call goes through here. It enforces the connector rules:
 * a switched-off connector does nothing, a "só ler" connector cannot act,
 * and every action that changes something waits for the user's yes.
 */
class Gate(
    private val log: ActivityLog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class Outcome { DONE, CANCELLED, BLOCKED, FAILED }

    data class Result(val outcome: Outcome, val text: String)

    fun needsConfirmation(tool: Tool): Boolean =
        tool.confirm || (tool.connector != null && tool.kind == Kind.ACT)

    /** Why this call is not allowed at all, or null when it may run. */
    fun blockedReason(tool: Tool): String? {
        val c = tool.connector ?: return null
        if (!c.enabled) return "O conector ${c.name} está desligado. Ligue em Conectores para usar."
        if (tool.kind == Kind.ACT && c.permission == Permission.READ_ONLY) {
            return "O conector ${c.name} está como \"só ler\". Para eu poder agir nele, mude para \"ler e agir\" em Conectores."
        }
        return null
    }

    fun execute(tool: Tool, args: JSONObject, conversation: Conversation, extraConfirm: Boolean = false): Result {
        val source = tool.connector?.name ?: "celular"
        val what = runCatching { tool.describe(args) }.getOrDefault("usar ${tool.name}")
        blockedReason(tool)?.let { reason ->
            record(source, tool.name, what, "bloqueado")
            return Result(Outcome.BLOCKED, reason)
        }
        val problems = Args.problems(tool, args)
        if (problems.isNotEmpty()) {
            return Result(Outcome.FAILED, "Pedido incompleto: " + problems.joinToString("; ") + ".")
        }
        if (needsConfirmation(tool) || extraConfirm) {
            val where = tool.connector?.let { " (no ${it.name})" } ?: ""
            val ok = conversation.confirm("Posso $what$where?")
            if (!ok) {
                record(source, tool.name, what, "cancelado")
                return Result(Outcome.CANCELLED, "Cancelado: não fiz nada.")
            }
        }
        return try {
            val out = tool.run(args)
            if (tool.kind == Kind.ACT || tool.connector != null) record(source, tool.name, what, "feito")
            Result(Outcome.DONE, out)
        } catch (e: ToolError) {
            if (tool.kind == Kind.ACT || tool.connector != null) record(source, tool.name, what, "erro: ${e.message}")
            Result(Outcome.FAILED, e.message ?: "Não deu certo.")
        } catch (e: Exception) {
            record(source, tool.name, what, "erro: ${e.javaClass.simpleName}")
            Result(Outcome.FAILED, "Não deu certo (${e.message ?: e.javaClass.simpleName}).")
        }
    }

    private fun record(source: String, action: String, detail: String, result: String) {
        runCatching { log.add(LogEntry(clock(), source, action, Text.clip(detail, 300), Text.clip(result, 200))) }
    }
}
