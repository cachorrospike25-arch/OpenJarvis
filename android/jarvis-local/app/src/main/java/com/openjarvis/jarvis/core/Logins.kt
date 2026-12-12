package com.openjarvis.jarvis.core

/** A login the user keeps for an app or site. Stored encrypted (store/Db.kt); the model never sees it. */
data class Login(
    val id: Long = 0,
    /** Name as the user says it: "Instagram", "Banco do Brasil". */
    val app: String,
    /** Android package to open, when the user picked an installed app. */
    val pkg: String? = null,
    val user: String,
    val password: String,
)

interface LoginStore {
    fun list(): List<Login>
    fun save(login: Login): Login
    fun delete(id: Long)
}

object Logins {
    /** The login for what the user said: exact name, then a name that contains it (or the reverse). */
    fun match(all: List<Login>, said: String): Login? {
        val w = clean(said)
        if (w.isEmpty()) return null
        return all.firstOrNull { clean(it.app) == w }
            ?: all.firstOrNull { clean(it.app).contains(w) }
            ?: all.firstOrNull { w.contains(clean(it.app)) && clean(it.app).length >= 2 }
    }

    private fun clean(s: String) = Text.fold(s).replace(Regex("^(o|a|no|na|meu|minha)\\s+"), "").replace(Regex("[^a-z0-9]+"), "")
}
