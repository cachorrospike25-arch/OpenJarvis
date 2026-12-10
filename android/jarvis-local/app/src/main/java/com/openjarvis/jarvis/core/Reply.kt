package com.openjarvis.jarvis.core

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** What the model said in one turn. */
sealed class Reply {
    data class Answer(val text: String) : Reply()
    data class Call(val tool: String, val args: JSONObject) : Reply()
    data class Invalid(val raw: String) : Reply()

    companion object {
        fun parse(raw: String): Reply {
            val text = raw.trim()
            val start = text.indexOf('{')
            if (start < 0) return if (text.isNotEmpty()) Answer(text) else Invalid(raw)
            val obj = try {
                JSONTokener(text.substring(start)).nextValue() as? JSONObject
            } catch (e: JSONException) {
                null
            } ?: return Invalid(raw)
            obj.optString("resposta").takeIf { obj.has("resposta") }?.let { return Answer(it.trim()) }
            val tool = obj.optString("ferramenta").trim()
            if (tool.isNotEmpty()) return Call(tool, obj.optJSONObject("args") ?: JSONObject())
            return Invalid(raw)
        }
    }
}
