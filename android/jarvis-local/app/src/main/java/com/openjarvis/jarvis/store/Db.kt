package com.openjarvis.jarvis.store

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.openjarvis.jarvis.core.ActivityLog
import com.openjarvis.jarvis.core.ConnectorConfig
import com.openjarvis.jarvis.core.LogEntry
import com.openjarvis.jarvis.core.Login
import com.openjarvis.jarvis.core.LoginStore
import com.openjarvis.jarvis.core.Memory
import com.openjarvis.jarvis.core.MemoryStore
import com.openjarvis.jarvis.core.Permission
import com.openjarvis.jarvis.core.RemoteTool
import com.openjarvis.jarvis.core.Sealer
import com.openjarvis.jarvis.core.SkillStatus
import com.openjarvis.jarvis.core.SkillStorage
import com.openjarvis.jarvis.core.SkillVersion
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** The AES key that encrypts everything Jarvis stores. It never leaves the Android Keystore. */
object Keys {
    private const val ALIAS = "jarvis_dados_v1"

    @Volatile
    private var cached: SecretKey? = null

    fun get(): SecretKey {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: run {
                val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                gen.init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
                gen.generateKey()
            }
            cached = key
            return key
        }
    }

    /** Erases the key: everything stored becomes unreadable (used by "Apagar tudo"). */
    fun destroy() {
        synchronized(this) {
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
            cached = null
        }
    }
}

/**
 * One SQLite file in the app's private folder. Every personal value
 * (memories, skills, tokens, the activity log) is encrypted field by field
 * with the Keystore key; only ids, dates and switches are plain.
 */
class Db(context: Context, private val sealer: Sealer) :
    SQLiteOpenHelper(context, "jarvis.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE memoria (id INTEGER PRIMARY KEY AUTOINCREMENT, texto TEXT NOT NULL, criado INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE habilidade (skill TEXT NOT NULL, versao INTEGER NOT NULL, receita TEXT NOT NULL, " +
                "estado TEXT NOT NULL, criado INTEGER NOT NULL, PRIMARY KEY (skill, versao))",
        )
        db.execSQL("CREATE TABLE habilidade_pausada (skill TEXT PRIMARY KEY)")
        db.execSQL(
            "CREATE TABLE conector (id TEXT PRIMARY KEY, nome TEXT NOT NULL, tipo TEXT NOT NULL, url TEXT NOT NULL, " +
                "token TEXT NOT NULL, permissao TEXT NOT NULL, ligado INTEGER NOT NULL, ferramentas TEXT NOT NULL, criado INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE registro (id INTEGER PRIMARY KEY AUTOINCREMENT, quando INTEGER NOT NULL, origem TEXT NOT NULL, " +
                "acao TEXT NOT NULL, detalhe TEXT NOT NULL, resultado TEXT NOT NULL)",
        )
        createLogins(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createLogins(db)
    }

    private fun createLogins(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS login (id INTEGER PRIMARY KEY AUTOINCREMENT, app TEXT NOT NULL, pacote TEXT NOT NULL, " +
                "usuario TEXT NOT NULL, senha TEXT NOT NULL, criado INTEGER NOT NULL)",
        )
    }

    fun seal(s: String) = sealer.seal(s)

    /** A value that cannot be opened (key erased) reads as empty instead of crashing. */
    fun open(s: String): String? = runCatching { sealer.open(s) }.getOrNull()

    fun wipe() {
        val db = writableDatabase
        for (t in listOf("memoria", "habilidade", "habilidade_pausada", "conector", "registro", "login")) db.delete(t, null, null)
    }

    // -------------------------------------------------------------- memories

    val memories = object : MemoryStore {
        override fun list(): List<Memory> = readableDatabase.query("memoria", null, null, null, null, null, "criado DESC").use { c ->
            val out = mutableListOf<Memory>()
            while (c.moveToNext()) {
                val text = open(c.getString(1)) ?: continue
                out.add(Memory(c.getLong(0), text, c.getLong(2)))
            }
            out
        }

        override fun add(text: String): Memory {
            val now = System.currentTimeMillis()
            val id = writableDatabase.insert("memoria", null, ContentValues().apply {
                put("texto", seal(text))
                put("criado", now)
            })
            return Memory(id, text, now)
        }

        override fun update(id: Long, text: String) {
            writableDatabase.update("memoria", ContentValues().apply { put("texto", seal(text)) }, "id = ?", arrayOf(id.toString()))
        }

        override fun delete(id: Long) {
            writableDatabase.delete("memoria", "id = ?", arrayOf(id.toString()))
        }

        override fun clear() {
            writableDatabase.delete("memoria", null, null)
        }
    }

    // ---------------------------------------------------------------- skills

    val skills = object : SkillStorage {
        override fun versions(): List<SkillVersion> =
            readableDatabase.query("habilidade", null, null, null, null, null, "criado, versao").use { c ->
                val out = mutableListOf<SkillVersion>()
                while (c.moveToNext()) {
                    val json = open(c.getString(2)) ?: continue
                    val status = runCatching { SkillStatus.valueOf(c.getString(3)) }.getOrDefault(SkillStatus.REJECTED)
                    out.add(SkillVersion(c.getString(0), c.getInt(1), json, status, c.getLong(4)))
                }
                out
            }

        override fun save(v: SkillVersion) {
            writableDatabase.insertWithOnConflict("habilidade", null, ContentValues().apply {
                put("skill", v.skillId)
                put("versao", v.version)
                put("receita", seal(v.json))
                put("estado", v.status.name)
                put("criado", v.created)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }

        override fun deleteSkill(skillId: String) {
            writableDatabase.delete("habilidade", "skill = ?", arrayOf(skillId))
            writableDatabase.delete("habilidade_pausada", "skill = ?", arrayOf(skillId))
        }

        override fun paused(): Set<String> = readableDatabase.query("habilidade_pausada", null, null, null, null, null, null).use { c ->
            val out = mutableSetOf<String>()
            while (c.moveToNext()) out.add(c.getString(0))
            out
        }

        override fun setPaused(skillId: String, paused: Boolean) {
            if (paused) {
                writableDatabase.insertWithOnConflict("habilidade_pausada", null, ContentValues().apply { put("skill", skillId) }, SQLiteDatabase.CONFLICT_IGNORE)
            } else {
                writableDatabase.delete("habilidade_pausada", "skill = ?", arrayOf(skillId))
            }
        }
    }

    // ------------------------------------------------------------ connectors

    fun connectors(): List<ConnectorConfig> = readableDatabase.query("conector", null, null, null, null, null, "criado").use { c ->
        val out = mutableListOf<ConnectorConfig>()
        while (c.moveToNext()) {
            out.add(
                ConnectorConfig(
                    id = c.getString(0),
                    name = c.getString(1),
                    type = c.getString(2),
                    url = open(c.getString(3)) ?: "",
                    token = open(c.getString(4)) ?: "",
                    permission = runCatching { Permission.valueOf(c.getString(5)) }.getOrDefault(Permission.READ_ONLY),
                    enabled = c.getInt(6) == 1,
                    tools = RemoteTool.listFromJson(open(c.getString(7))),
                ),
            )
        }
        out
    }

    fun saveConnector(cfg: ConnectorConfig) {
        val created = readableDatabase.rawQuery("SELECT criado FROM conector WHERE id = ?", arrayOf(cfg.id)).use { c ->
            if (c.moveToFirst()) c.getLong(0) else System.currentTimeMillis()
        }
        writableDatabase.insertWithOnConflict("conector", null, ContentValues().apply {
            put("id", cfg.id)
            put("nome", cfg.name)
            put("tipo", cfg.type)
            put("url", seal(cfg.url))
            put("token", seal(cfg.token))
            put("permissao", cfg.permission.name)
            put("ligado", if (cfg.enabled) 1 else 0)
            put("ferramentas", seal(RemoteTool.listToJson(cfg.tools)))
            put("criado", created)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteConnector(id: String) {
        writableDatabase.delete("conector", "id = ?", arrayOf(id))
    }

    // ---------------------------------------------------------------- logins

    /** App name, package, user and password: every field encrypted with the Keystore key. */
    val logins = object : LoginStore {
        override fun list(): List<Login> = readableDatabase.query("login", null, null, null, null, null, "criado").use { c ->
            val out = mutableListOf<Login>()
            while (c.moveToNext()) {
                val app = open(c.getString(1)) ?: continue
                out.add(Login(c.getLong(0), app, open(c.getString(2))?.ifBlank { null }, open(c.getString(3)) ?: "", open(c.getString(4)) ?: ""))
            }
            out.sortedBy { it.app.lowercase() }
        }

        override fun save(login: Login): Login {
            val v = ContentValues().apply {
                put("app", seal(login.app))
                put("pacote", seal(login.pkg ?: ""))
                put("usuario", seal(login.user))
                put("senha", seal(login.password))
            }
            if (login.id > 0) {
                writableDatabase.update("login", v, "id = ?", arrayOf(login.id.toString()))
                return login
            }
            v.put("criado", System.currentTimeMillis())
            return login.copy(id = writableDatabase.insert("login", null, v))
        }

        override fun delete(id: Long) {
            writableDatabase.delete("login", "id = ?", arrayOf(id.toString()))
        }
    }

    // ---------------------------------------------------------- activity log

    val log = object : ActivityLog {
        override fun add(entry: LogEntry) {
            writableDatabase.insert("registro", null, ContentValues().apply {
                put("quando", entry.time)
                put("origem", seal(entry.source))
                put("acao", seal(entry.action))
                put("detalhe", seal(entry.detail))
                put("resultado", seal(entry.result))
            })
            // Keep the last 500 lines.
            writableDatabase.execSQL("DELETE FROM registro WHERE id NOT IN (SELECT id FROM registro ORDER BY id DESC LIMIT 500)")
        }
    }

    fun logEntries(limit: Int = 200): List<LogEntry> =
        readableDatabase.query("registro", null, null, null, null, null, "id DESC", limit.toString()).use { c ->
            val out = mutableListOf<LogEntry>()
            while (c.moveToNext()) {
                out.add(LogEntry(c.getLong(1), open(c.getString(2)) ?: "?", open(c.getString(3)) ?: "?", open(c.getString(4)) ?: "", open(c.getString(5)) ?: ""))
            }
            out
        }

    fun clearLog() {
        writableDatabase.delete("registro", null, null)
    }
}
