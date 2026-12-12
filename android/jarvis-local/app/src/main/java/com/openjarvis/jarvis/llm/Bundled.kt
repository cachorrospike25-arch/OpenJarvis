package com.openjarvis.jarvis.llm

import android.content.Context
import android.util.Log
import com.openjarvis.jarvis.store.Settings
import java.io.File
import java.io.IOException

/**
 * The "IA já instalada" APK carries the light model and the Portuguese voice
 * model in its assets (folder ia/). On the first start they are copied to the
 * same place a download would put them, so everything works with no download
 * and no internet. The copy runs once; afterwards the files are just there.
 */
object Bundled {
    private const val DIR = "ia"

    /** True while the copy runs (the chat chip says "preparando a IA"). */
    @Volatile
    var preparing = false
        private set

    @Volatile
    var problem: String? = null
        private set

    /** Written after the first copy, so a model the user deletes is not copied again. */
    private fun doneMark(context: Context) = File(context.filesDir, "ia-embutida.ok")

    private fun has(context: Context, name: String) = runCatching { context.assets.list(DIR)?.contains(name) == true }.getOrDefault(false)

    /** Is there anything still to unpack? (cheap: only looks at the asset list and the target files) */
    fun pending(context: Context): Boolean = !doneMark(context).exists() && (
        ModelCatalog.KNOWN.any { has(context, it.fileName) && !Files.ready(context, it) } ||
            (has(context, ModelCatalog.VOSK.fileName) && !Files.voskReady(context))
        )

    /** Copies what the APK brings; call on a worker thread. Returns true when something new was installed. */
    fun install(context: Context, settings: Settings): Boolean {
        if (!pending(context)) return false
        preparing = true
        problem = null
        var any = false
        try {
            for (d in ModelCatalog.KNOWN) {
                if (!has(context, d.fileName) || Files.ready(context, d)) continue
                val target = Files.file(context, d)
                val part = File(target.path + ".part")
                context.assets.open("$DIR/${d.fileName}").use { input -> part.outputStream().use { input.copyTo(it, 1 shl 20) } }
                if (part.length() != d.bytes) {
                    part.delete()
                    throw IOException("a IA dentro do app veio com tamanho errado")
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw IOException("não consegui guardar a IA")
                File(target.path + ".ok").writeText(d.sha256)
                if (settings.model == null || ModelCatalog.byFile(settings.model)?.let { Files.ready(context, it) } != true) settings.model = d.fileName
                any = true
            }
            if (has(context, ModelCatalog.VOSK.fileName) && !Files.voskReady(context)) {
                context.assets.open("$DIR/${ModelCatalog.VOSK.fileName}").use { Files.installVosk(it, Files.voskDir(context)) }
                any = true
            }
            doneMark(context).writeText("1")
        } catch (t: Throwable) {
            Log.e("Jarvis", "bundled model copy failed", t)
            problem = (t.message ?: t.javaClass.simpleName) + ". Libere espaço no celular e abra o Jarvis de novo."
        } finally {
            preparing = false
        }
        return any
    }
}
