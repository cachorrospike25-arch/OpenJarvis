package com.openjarvis.jarvis.llm

import android.app.ActivityManager
import android.content.Context
import com.openjarvis.jarvis.store.Settings
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** A file to download once, checked by size and SHA-256. */
data class Download(
    val id: String,
    val title: String,
    val url: String,
    val fileName: String,
    val bytes: Long,
    val sha256: String,
    val license: String,
)

/** Open models (Apache 2.0), quantized for phones. Picked by the phone's RAM. */
object ModelCatalog {
    val SMALL = Download(
        "qwen35-0.8b", "Leve (Qwen3.5 0.8B, 507 MB)",
        "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_0.gguf",
        "Qwen3.5-0.8B-Q4_0.gguf", 507_154_688L,
        "444406ddd926550c724ec18d5120a9d40ded44908a063b0e66e9a7e5464c652c", "Apache 2.0",
    )
    val MEDIUM = Download(
        "qwen35-2b", "Equilibrado (Qwen3.5 2B, 1,2 GB)",
        "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_0.gguf",
        "Qwen3.5-2B-Q4_0.gguf", 1_214_873_856L,
        "cd70221bebaee0503e0f6717e174250cd7825aa88438b3aabec9ad55731d9bb1", "Apache 2.0",
    )
    val LARGE = Download(
        "qwen35-4b", "Mais esperto (Qwen3.5 4B, 2,6 GB)",
        "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_0.gguf",
        "Qwen3.5-4B-Q4_0.gguf", 2_583_221_408L,
        "298fcb5fe7a77ccc79745ae24751560c5ac56874caff4bb39b1f2055bd72b8bb", "Apache 2.0",
    )
    val ALL = listOf(SMALL, MEDIUM, LARGE)

    /**
     * The light model in a compact version (3-bit): it is the one inside the
     * "IA já instalada" APK, so the APK stays under 500 MB. Listed only when
     * it is on the phone.
     */
    val BUILT_IN = Download(
        "qwen35-0.8b-compacto", "Leve compacto (Qwen3.5 0.8B, 441 MB)",
        "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q3_K_S.gguf",
        "Qwen3.5-0.8B-Q3_K_S.gguf", 440_750_336L,
        "4649ee78ff7cbad4e9fe4c0bab3b73a7c70096b51e36ef299469b08989a93c39", "Apache 2.0",
    )

    /** Every model the app knows how to use. */
    val KNOWN = ALL + BUILT_IN

    /** Vosk small Portuguese model for offline speech recognition (Apache 2.0). */
    val VOSK = Download(
        "vosk-pt", "Reconhecimento de voz em português (Vosk, 32 MB)",
        "https://alphacephei.com/vosk/models/vosk-model-small-pt-0.3.zip",
        "vosk-model-small-pt-0.3.zip", 32_453_112L,
        "6e1ce909032e1afa7a88e68a3d628ecafff302bdf195befab308826c395e93b7", "Apache 2.0",
    )

    fun totalRamGb(context: Context): Double {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.totalMem / 1_073_741_824.0
    }

    /**
     * The phone reports a bit less than the RAM on the box (8 GB shows as
     * about 7.4). 4B is smarter but slow on mid-range phones: only on 12 GB.
     */
    fun recommended(ramGb: Double): Download = when {
        ramGb >= 10.5 -> LARGE
        ramGb >= 5.0 -> MEDIUM
        else -> SMALL
    }

    fun fits(d: Download, ramGb: Double): Boolean = when (d) {
        LARGE -> ramGb >= 7.0
        MEDIUM -> ramGb >= 3.5
        else -> true
    }

    fun byFile(name: String?) = KNOWN.firstOrNull { it.fileName == name }
}

/** Where downloaded files live (app private storage: no permission needed, removed on uninstall). */
object Files {
    fun models(context: Context) = File(context.getExternalFilesDir(null) ?: context.filesDir, "modelos").apply { mkdirs() }

    fun file(context: Context, d: Download) = File(models(context), d.fileName)

    fun voskDir(context: Context) = File(context.filesDir, "vosk-pt")

    fun voskReady(context: Context) = File(voskDir(context), "am/final.mdl").exists()

    /** A model counts as ready only when it was fully downloaded and checked. */
    fun ready(context: Context, d: Download): Boolean {
        val f = file(context, d)
        return f.exists() && f.length() == d.bytes && File(f.path + ".ok").exists()
    }

    /** Unpacks the Vosk zip, dropping its top folder, refusing paths outside the target. */
    fun installVosk(input: InputStream, dest: File) {
        val tmp = File(dest.path + ".tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        ZipInputStream(input.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val inner = e.name.substringAfter('/', "")
                if (inner.isEmpty()) continue
                val out = File(tmp, inner)
                if (!out.canonicalPath.startsWith(tmp.canonicalPath + File.separator)) throw IOException("zip inválido")
                if (e.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { z.copyTo(it) }
                }
            }
        }
        if (!File(tmp, "am/final.mdl").exists()) throw IOException("modelo de voz incompleto")
        dest.deleteRecursively()
        if (!tmp.renameTo(dest)) throw IOException("não consegui instalar o modelo de voz")
    }

    fun installedModel(context: Context, settings: Settings): Download? =
        ModelCatalog.byFile(settings.model)?.takeIf { ready(context, it) }
            ?: ModelCatalog.ALL.reversed().firstOrNull { ready(context, it) }
            ?: ModelCatalog.BUILT_IN.takeIf { ready(context, it) }
}
