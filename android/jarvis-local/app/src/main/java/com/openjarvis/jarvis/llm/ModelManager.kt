package com.openjarvis.jarvis.llm

import android.content.Context
import android.util.Log
import com.openjarvis.jarvis.core.ChatModel
import com.openjarvis.jarvis.store.Settings
import java.io.File
import java.util.concurrent.Executors

/** Keeps one local model loaded (a 2B model uses about 1.5 GB of RAM). */
class ModelManager(private val context: Context, private val settings: Settings) {
    enum class State { NONE, LOADING, READY, FAILED }

    @Volatile
    var state = State.NONE
        private set

    @Volatile
    var problem: String? = null
        private set

    @Volatile
    private var model: LocalModel? = null
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "jarvis-modelo") }
    private val listeners = mutableSetOf<(State) -> Unit>()

    /** Called after it loads: the brain prepares its instructions right away. */
    var onLoaded: (() -> Unit)? = null

    fun listen(l: (State) -> Unit) = synchronized(listeners) { listeners.add(l) }

    fun unlisten(l: (State) -> Unit) = synchronized(listeners) { listeners.remove(l) }

    private fun set(s: State) {
        state = s
        synchronized(listeners) { listeners.toList() }.forEach { runCatching { it(s) } }
    }

    val installed: Download? get() = Files.installedModel(context, settings)

    /** The model for the brain: loads it the first time (blocking the worker thread). */
    fun get(): ChatModel? {
        model?.let { return it }
        if (installed == null) return null
        val f = loader.submit<LocalModel?> { loadNow() }
        return f.get()
    }

    /** Starts loading in the background, if a model is installed. */
    fun preload() {
        if (model == null && installed != null && state != State.LOADING) loader.execute { loadNow() }
    }

    fun reloadSoon() {
        loader.execute {
            unloadNow()
            loadNow()
        }
    }

    fun unload() = loader.execute { unloadNow() }

    private fun unloadNow() {
        model?.let {
            runCatching { it.close() }
            model = null
        }
        set(State.NONE)
    }

    private fun loadNow(): LocalModel? {
        model?.let { return it }
        val d = installed ?: return null
        set(State.LOADING)
        return try {
            // Safe mode (turned on by Guard after the app died while the AI worked): basic CPU code,
            // 2 threads and half the context, so it fits and runs on any phone.
            val safe = settings.safeMode
            LlamaNative.ensureLoaded(context.applicationInfo.nativeLibraryDir, safe)
            val cores = Runtime.getRuntime().availableProcessors()
            // Big cores only: phones usually have 4 fast + 4 slow; slow ones slow everything down.
            val threads = if (safe) 2 else settings.threads.takeIf { it > 0 } ?: (cores / 2).coerceIn(2, 4)
            val cache = File(context.cacheDir, "llm").apply { mkdirs() }
            val m = LocalModel(Files.file(context, d), cache, if (safe) CONTEXT_TOKENS / 2 else CONTEXT_TOKENS, threads, Guard.marker(context))
            model = m
            problem = null
            set(State.READY)
            onLoaded?.invoke()
            m
        } catch (t: Throwable) {
            Log.e("Jarvis", "model load failed", t)
            problem = t.message ?: t.javaClass.simpleName
            set(State.FAILED)
            null
        }
    }

    companion object {
        const val CONTEXT_TOKENS = 4096
    }
}
