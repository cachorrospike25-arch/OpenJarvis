package com.openjarvis.jarvis.store

import android.content.Context
import com.openjarvis.jarvis.core.ClaudeModels

/** Switches and choices. The only secret here, the Claude key, is stored encrypted. */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    /** The user wants Jarvis listening for "Ei, Jarvis" in the background. */
    var wakeEnabled: Boolean
        get() = p.getBoolean("ouvir", false)
        set(v) = p.edit().putBoolean("ouvir", v).apply()

    /** 0..1: how easily the wake word triggers. */
    var sensitivity: Float
        get() = p.getFloat("sensibilidade", 0.5f)
        set(v) = p.edit().putFloat("sensibilidade", v.coerceIn(0f, 1f)).apply()

    var beep: Boolean
        get() = p.getBoolean("bip", true)
        set(v) = p.edit().putBoolean("bip", v).apply()

    var vibrate: Boolean
        get() = p.getBoolean("vibrar", true)
        set(v) = p.edit().putBoolean("vibrar", v).apply()

    /** Speak answers in the chat screen too (the background always speaks). */
    var speakInChat: Boolean
        get() = p.getBoolean("falar_no_chat", true)
        set(v) = p.edit().putBoolean("falar_no_chat", v).apply()

    var speechRate: Float
        get() = p.getFloat("velocidade_voz", 1.05f)
        set(v) = p.edit().putFloat("velocidade_voz", v.coerceIn(0.6f, 1.8f)).apply()

    /** File name of the model in use (see ModelCatalog). */
    var model: String?
        get() = p.getString("modelo", null)
        set(v) = p.edit().putString("modelo", v).apply()

    var threads: Int
        get() = p.getInt("threads", 0)
        set(v) = p.edit().putInt("threads", v).apply()

    /** Which brain answers: "local", "claude" or "auto" (core/Claude.kt, BrainMode). */
    var brainMode: String
        get() = p.getString("modo_cerebro", "auto") ?: "auto"
        set(v) = p.edit().putString("modo_cerebro", v).apply()

    var claudeModel: String
        get() = p.getString("modelo_claude", ClaudeModels.DEFAULT) ?: ClaudeModels.DEFAULT
        set(v) = p.edit().putString("modelo_claude", v).apply()

    /** The user's own rules for how Jarvis answers (Menu › Regras); null = the default ones. */
    var rules: String?
        get() = p.getString("regras", null)
        set(v) = p.edit().putString("regras", v?.trim()?.ifEmpty { null }).apply()

    /** Package of the VPN app Jarvis opens for "liga a VPN" (null = Android's VPN settings). */
    /** Time of the last process exit already reported (llm/Guard.kt). */
    var lastExitSeen: Long
        get() = p.getLong("ultimo_fechamento", 0L)
        set(v) = p.edit().putLong("ultimo_fechamento", v).apply()

    /** Turned on after the app died while the AI was working (see llm/Guard.kt). */
    var safeMode: Boolean
        get() = p.getBoolean("modo_seguro", false)
        set(v) = p.edit().putBoolean("modo_seguro", v).apply()

    /** The first start already queued the AI and voice downloads (so a model the user deletes is not fetched again). */
    var autoSetupDone: Boolean
        get() = p.getBoolean("auto_ia", false)
        set(v) = p.edit().putBoolean("auto_ia", v).apply()

    var vpnApp: String?
        get() = p.getString("app_vpn", null)
        set(v) = p.edit().putString("app_vpn", v).apply()

    /** Jarvis may use the internet: searches, sites and weather (and Claude's web search). */
    var webSearch: Boolean
        get() = p.getBoolean("busca_web", true)
        set(v) = p.edit().putBoolean("busca_web", v).apply()

    /** The Claude API key, already encrypted with the Keystore key (never stored in the clear). */
    var claudeKeySealed: String?
        get() = p.getString("chave_claude", null)
        set(v) = p.edit().putString("chave_claude", v).apply()

    /** Shown once: the welcome and the honest list of limits. */
    var welcomed: Boolean
        get() = p.getBoolean("boas_vindas", false)
        set(v) = p.edit().putBoolean("boas_vindas", v).apply()

    fun clear() = p.edit().clear().apply()
}
