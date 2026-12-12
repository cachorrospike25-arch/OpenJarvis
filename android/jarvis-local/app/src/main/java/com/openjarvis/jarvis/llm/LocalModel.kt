package com.openjarvis.jarvis.llm

import com.openjarvis.jarvis.core.ChatModel
import com.openjarvis.jarvis.core.ContextFullException
import com.openjarvis.jarvis.core.Role
import java.io.File
import java.security.MessageDigest

/** The C++ side (app/src/main/cpp/jarvis_llm.cpp). */
object LlamaNative {
    @Volatile
    private var loaded = false

    @Synchronized
    fun ensureLoaded(nativeLibDir: String, safe: Boolean = false) {
        if (loaded) return
        System.loadLibrary("jarvis_llm")
        init(nativeLibDir, safe)
        loaded = true
    }

    external fun init(nativeLibDir: String, safe: Boolean)
    external fun load(path: String, nCtx: Int, nThreads: Int): Long
    external fun free(handle: Long)
    external fun append(handle: Long, text: String): Int
    external fun generate(handle: Long, grammar: String, maxTokens: Int, temperature: Float, seed: Int): ByteArray
    external fun stop(handle: Long)
    external fun used(handle: Long): Int
    external fun size(handle: Long): Int
    external fun saveSnapshot(handle: Long): Boolean
    external fun restoreSnapshot(handle: Long): Boolean
    external fun snapshotBytes(handle: Long): ByteArray
    external fun loadSnapshot(handle: Long, data: ByteArray): Boolean
}

/**
 * Qwen3.5 in llama.cpp, chat in ChatML with thinking turned off (short,
 * fast answers). The instructions are processed once and kept as a
 * snapshot, also on disk, so later starts skip that work.
 */
class LocalModel(
    val file: File,
    private val cacheDir: File,
    private val nCtx: Int,
    threads: Int,
    /** Exists only while the engine works: if the app dies, the next start knows the AI was the cause. */
    private val marker: File? = null,
) : ChatModel, AutoCloseable {
    private val handle: Long = guarded { LlamaNative.load(file.absolutePath, nCtx, threads) }
    private var seed = 1

    init {
        if (handle == 0L) throw IllegalStateException("Não consegui abrir o modelo ${file.name}. O arquivo pode estar incompleto.")
    }

    private inline fun <T> guarded(block: () -> T): T {
        runCatching { marker?.writeText("1") }
        try {
            return block()
        } finally {
            runCatching { marker?.delete() }
        }
    }

    @Synchronized
    override fun prime(system: String) = guarded { primeNow(system) }

    private fun primeNow(system: String) {
        val key = sha(file.name + "|" + file.length() + "|" + nCtx + "|b64|" + system).take(24)
        val cache = File(cacheDir, "instrucoes-$key.bin")
        if (cache.exists() && LlamaNative.loadSnapshot(handle, cache.readBytes())) return
        LlamaNative.restoreSnapshot(handle)
        val r = LlamaNative.append(handle, "<|im_start|>system\n$system<|im_end|>\n")
        if (r < 0) throw IllegalStateException("As instruções não couberam no modelo ($r).")
        LlamaNative.saveSnapshot(handle)
        runCatching {
            cacheDir.listFiles { f -> f.name.startsWith("instrucoes-") }?.forEach { it.delete() }
            cache.writeBytes(LlamaNative.snapshotBytes(handle))
        }
    }

    @Synchronized
    override fun reset() {
        LlamaNative.restoreSnapshot(handle)
    }

    private fun turn(role: Role, text: String) = when (role) {
        Role.USER -> "<|im_start|>user\n$text<|im_end|>\n"
        Role.TOOL -> "<|im_start|>user\n<tool_response>\n$text\n</tool_response><|im_end|>\n"
    }

    @Synchronized
    override fun append(role: Role, text: String) {
        if (guarded { LlamaNative.append(handle, turn(role, text)) } == -2) throw ContextFullException()
    }

    @Synchronized
    override fun send(role: Role, text: String, grammar: String): String = guarded { sendNow(role, text, grammar) }

    private fun sendNow(role: Role, text: String, grammar: String): String {
        // Thinking off: the assistant turn starts with an empty think block.
        val r = LlamaNative.append(handle, turn(role, text) + "<|im_start|>assistant\n<think>\n\n</think>\n\n")
        if (r == -2) throw ContextFullException()
        if (r < 0) throw IllegalStateException("Falha ao processar o texto ($r).")
        val out = LlamaNative.generate(handle, grammar, MAX_REPLY_TOKENS, 0.3f, seed++).toString(Charsets.UTF_8)
        LlamaNative.append(handle, "<|im_end|>\n")
        return out
    }

    override fun stop() = LlamaNative.stop(handle)

    @Synchronized
    override fun close() = LlamaNative.free(handle)

    companion object {
        const val MAX_REPLY_TOKENS = 320

        fun sha(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
