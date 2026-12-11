package com.openjarvis.jarvis.core

import org.json.JSONArray
import org.json.JSONObject

/** READ only looks; ACT changes something (in the phone or in a connected service). */
enum class Kind { READ, ACT }

/** One argument of a tool. type: string, integer, number, boolean or any. */
data class Param(
    val name: String,
    val type: String,
    val description: String = "",
    val required: Boolean = false,
)

/** Something Jarvis can do. Phone tools, Jarvis's own tools and connector tools. */
interface Tool {
    val name: String
    val description: String
    val params: List<Param>
    val kind: Kind

    /** Ask the user before every run (calls, posts, every connector action). */
    val confirm: Boolean

    /** Connector this tool belongs to, or null for the phone and Jarvis itself. */
    val connector: ConnectorRef? get() = null

    /** Plain Portuguese of exactly what will happen, shown before confirming. */
    fun describe(args: JSONObject): String

    fun run(args: JSONObject): String

    /** JSON Schema of the arguments, for Claude's tool definitions. */
    fun schema(): JSONObject = Schemas.fromParams(params)
}

/** Builds the JSON Schema Claude sees for each tool. */
object Schemas {
    fun fromParams(params: List<Param>): JSONObject {
        val props = JSONObject()
        for (p in params) {
            val s = JSONObject()
            if (p.type in setOf("string", "integer", "number", "boolean", "array", "object")) s.put("type", p.type)
            if (p.description.isNotBlank()) s.put("description", p.description)
            props.put(p.name, s)
        }
        val schema = JSONObject().put("type", "object").put("properties", props)
        val required = params.filter { it.required }.map { it.name }
        if (required.isNotEmpty()) schema.put("required", JSONArray(required))
        return schema
    }
}

/** What the gate needs to know about a connector. */
data class ConnectorRef(val id: String, val name: String, val permission: Permission, val enabled: Boolean)

/** Per-connector permission chosen by the user. */
enum class Permission(val label: String) {
    READ_ONLY("só ler"),
    READ_AND_ACT("ler e agir"),
}

/** A tool written as a few lambdas. */
class SimpleTool(
    override val name: String,
    override val description: String,
    override val params: List<Param> = emptyList(),
    override val kind: Kind = Kind.READ,
    override val confirm: Boolean = false,
    private val describeWith: (JSONObject) -> String = { "usar $name" },
    /** A full JSON Schema when the flat parameter list is not enough (skills). */
    private val fullSchema: JSONObject? = null,
    private val runWith: (JSONObject) -> String,
) : Tool {
    override fun describe(args: JSONObject) = describeWith(args)
    override fun run(args: JSONObject) = runWith(args)
    override fun schema(): JSONObject = fullSchema?.let { JSONObject(it.toString()) } ?: Schemas.fromParams(params)
}

/** Checks a call's arguments against the tool's parameters. Returns problems in Portuguese. */
object Args {
    fun problems(tool: Tool, args: JSONObject): List<String> {
        val out = mutableListOf<String>()
        val known = tool.params.associateBy { it.name }
        for (key in args.keys()) {
            val p = known[key]
            if (p == null) {
                out.add("o campo \"$key\" não existe em ${tool.name}")
                continue
            }
            if (!typeOk(p.type, args.opt(key))) out.add("o campo \"$key\" deve ser ${typeName(p.type)}")
        }
        for (p in tool.params) {
            if (p.required && (!args.has(key(p)) || args.opt(key(p)) == JSONObject.NULL)) {
                out.add("falta o campo \"${p.name}\"")
            }
        }
        return out
    }

    private fun key(p: Param) = p.name

    fun typeOk(type: String, v: Any?): Boolean = when (type) {
        "string" -> v is String
        "integer" -> v is Int || v is Long || (v is Number && v.toDouble() % 1.0 == 0.0)
        "number" -> v is Number
        "boolean" -> v is Boolean
        "array" -> v is JSONArray
        "object" -> v is JSONObject
        else -> true
    }

    fun typeName(type: String) = when (type) {
        "string" -> "texto"
        "integer" -> "número inteiro"
        "number" -> "número"
        "boolean" -> "verdadeiro ou falso"
        "array" -> "lista"
        "object" -> "objeto"
        else -> type
    }
}

/** All the tools Jarvis has right now. Connector tools come and go. */
class ToolRegistry {
    private val fixed = LinkedHashMap<String, Tool>()

    @Volatile
    private var dynamic: List<Tool> = emptyList()

    fun add(tool: Tool) {
        fixed[tool.name] = tool
    }

    fun setConnectorTools(tools: List<Tool>) {
        dynamic = tools.filter { it.name !in fixed }
    }

    fun all(): List<Tool> = fixed.values.toList() + dynamic

    /** Tools the model may call: connector tools only when their connector is on. */
    fun available(): List<Tool> = all().filter { it.connector?.enabled != false }

    operator fun get(name: String): Tool? = fixed[name] ?: dynamic.firstOrNull { it.name == name }
}
