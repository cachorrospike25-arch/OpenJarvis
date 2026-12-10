package com.openjarvis.jarvis

import com.openjarvis.jarvis.core.ActivityLog
import com.openjarvis.jarvis.core.ConnectorRef
import com.openjarvis.jarvis.core.Conversation
import com.openjarvis.jarvis.core.Kind
import com.openjarvis.jarvis.core.LogEntry
import com.openjarvis.jarvis.core.Param
import com.openjarvis.jarvis.core.Permission
import com.openjarvis.jarvis.core.Tool
import org.json.JSONObject

class MemoryLog : ActivityLog {
    val entries = mutableListOf<LogEntry>()
    override fun add(entry: LogEntry) {
        entries.add(entry)
    }
}

/** Answers every confirmation with [answer] and records the questions. */
class FakeConversation(var answer: Boolean = false) : Conversation {
    val questions = mutableListOf<String>()
    val notes = mutableListOf<String>()
    override fun note(text: String) {
        notes.add(text)
    }

    override fun confirm(question: String): Boolean {
        questions.add(question)
        return answer
    }

    override fun ask(question: String): String? = null
}

/** A tool that counts its runs. */
class CountingTool(
    override val name: String,
    override val kind: Kind,
    override val confirm: Boolean = false,
    override val connector: ConnectorRef? = null,
    override val params: List<Param> = emptyList(),
) : Tool {
    var runs = 0
    override val description = "teste $name"
    override fun describe(args: JSONObject) = "fazer $name"
    override fun run(args: JSONObject): String {
        runs++
        return "$name feito"
    }
}

fun connector(permission: Permission, enabled: Boolean = true) = ConnectorRef("c1", "Agenda Web", permission, enabled)
