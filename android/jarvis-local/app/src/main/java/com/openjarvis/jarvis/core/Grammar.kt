package com.openjarvis.jarvis.core

import org.json.JSONObject

/**
 * GBNF grammar that forces the local model to answer with exactly one JSON:
 * {"resposta": "..."} or {"ferramenta": "<one of the tools>", "args": {...}}
 * with only the argument names and types each tool accepts. A small model
 * then cannot invent tools or break the format.
 */
object Grammar {
    const val SKILL_TOOL = "criar_habilidade"

    val EVENTS = listOf(
        "carregador_conectado", "carregador_desconectado", "fone_conectado", "fone_desconectado", "ao_ligar_celular",
    )

    private const val COMMON = """
ws ::= [ \t\n]?
str ::= "\"" chr* "\""
chr ::= [^"\\\x00-\x1F] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F])
int ::= "-"? [0-9] [0-9]? [0-9]? [0-9]? [0-9]? [0-9]? [0-9]? [0-9]? [0-9]?
num ::= int ("." [0-9] [0-9]? [0-9]? [0-9]? [0-9]? [0-9]?)?
bool ::= "true" | "false"
value ::= str | num | bool | "null" | obj | arr
obj ::= "{" ws ( str ws ":" ws value ( ws "," ws str ws ":" ws value )* )? ws "}"
arr ::= "[" ws ( value ( ws "," ws value )* )? ws "]"
"""

    private fun lit(text: String): String = "\"" + JSONObject.quote(text).replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun typeRule(type: String) = when (type) {
        "string" -> "str"
        "integer" -> "int"
        "number" -> "num"
        "boolean" -> "bool"
        "array" -> "arr"
        "object" -> "obj"
        else -> "value"
    }

    fun build(tools: List<Tool>): String {
        val sb = StringBuilder()
        val calls = mutableListOf<String>()
        val steps = mutableListOf<String>()
        tools.forEachIndexed { i, tool ->
            val id = "t$i"
            val args = if (tool.name == SKILL_TOOL) {
                "skill-args"
            } else {
                if (tool.params.isEmpty()) {
                    sb.append("args-$id ::= \"{\" ws \"}\"\n")
                } else {
                    val kv = tool.params.joinToString(" | ") { p -> "${lit(p.name)} ws \":\" ws ${typeRule(p.type)}" }
                    sb.append("kv-$id ::= $kv\n")
                    sb.append("args-$id ::= \"{\" ws ( kv-$id ( ws \",\" ws kv-$id )* )? ws \"}\"\n")
                }
                "args-$id"
            }
            sb.append(
                "call-$id ::= \"{\" ws \"\\\"ferramenta\\\"\" ws \":\" ws ${lit(tool.name)} ws \",\" ws " +
                    "\"\\\"args\\\"\" ws \":\" ws $args ws \"}\"\n",
            )
            calls.add("call-$id")
            if (tool.name != SKILL_TOOL) steps.add("call-$id")
        }
        val answer = "\"{\" ws \"\\\"resposta\\\"\" ws \":\" ws str ws \"}\""
        sb.append("root ::= $answer").append(if (calls.isEmpty()) "" else " | " + calls.joinToString(" | ")).append('\n')
        if (tools.any { it.name == SKILL_TOOL }) {
            val say = "\"{\" ws \"\\\"dizer\\\"\" ws \":\" ws str ws \"}\""
            sb.append("step ::= $say").append(if (steps.isEmpty()) "" else " | " + steps.joinToString(" | ")).append('\n')
            sb.append(
                """
skill-args ::= "{" ws "\"nome\"" ws ":" ws str ws "," ws "\"gatilho\"" ws ":" ws gatilho ws "," ws "\"passos\"" ws ":" ws "[" ws step ( ws "," ws step )? ( ws "," ws step )? ( ws "," ws step )? ( ws "," ws step )? ( ws "," ws step )? ws "]" ws "}"
gatilho ::= "{" ws "\"tipo\"" ws ":" ws "\"frase\"" ws "," ws "\"valor\"" ws ":" ws str ws "}" | "{" ws "\"tipo\"" ws ":" ws "\"horario\"" ws "," ws "\"valor\"" ws ":" ws hhmm ws ( "," ws "\"dias\"" ws ":" ws dias ws )? "}" | "{" ws "\"tipo\"" ws ":" ws "\"evento\"" ws "," ws "\"valor\"" ws ":" ws evento ws "}"
hhmm ::= "\"" [0-2] [0-9] ":" [0-5] [0-9] "\""
dias ::= "\"todos\"" | "\"uteis\"" | "\"fim_de_semana\""
evento ::= """.trimStart() + EVENTS.joinToString(" | ") { lit(it) } + "\n",
            )
        }
        sb.append(COMMON)
        return sb.toString()
    }
}
