package com.openjarvis.jarvis.store

import android.content.Context

/** Plain switches and choices (nothing personal here). */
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

    /** Shown once: the welcome and the honest list of limits. */
    var welcomed: Boolean
        get() = p.getBoolean("boas_vindas", false)
        set(v) = p.edit().putBoolean("boas_vindas", v).apply()

    fun clear() = p.edit().clear().apply()
}
