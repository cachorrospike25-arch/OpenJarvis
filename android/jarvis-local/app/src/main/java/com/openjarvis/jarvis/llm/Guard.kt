package com.openjarvis.jarvis.llm

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.openjarvis.jarvis.store.Settings
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Finds out why the app closed by itself, and protects the next start.
 *
 * - While the AI engine works, a marker file exists (LocalModel.guarded). If the
 *   app dies then (native crash, out of memory), the next start finds the marker
 *   and turns on safe mode: basic CPU code, 2 threads, half the context.
 * - Android 11+ tells why the last process ended (ApplicationExitInfo); Java
 *   crashes are written by our own handler. Both become a short report the user
 *   can copy from the chat screen. Nothing leaves the phone by itself.
 */
object Guard {
    fun marker(context: Context) = File(context.filesDir, "ia-rodando")
    private fun reportFile(context: Context) = File(context.filesDir, "ultimo-fechamento.txt")
    private fun javaFile(context: Context) = File(context.filesDir, "ultimo-erro-java.txt")

    /** Call once in Application.onCreate. */
    fun install(context: Context, settings: Settings) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                javaFile(app).writeText("Thread ${t.name}\n" + sw.toString().take(6000))
            }
            previous?.uncaughtException(t, e)
        }
        runCatching { check(app, settings) }
    }

    private fun check(context: Context, settings: Settings) {
        val diedInAi = marker(context).exists()
        marker(context).delete()
        val exit = lastExit(context, settings)
        val java = javaFile(context).takeIf { it.exists() }?.readText()
        javaFile(context).delete()
        val crashed = diedInAi || java != null || exit?.abnormal == true
        if (!crashed) return
        val turnedOn = diedInAi && !settings.safeMode
        if (diedInAi) settings.safeMode = true
        val why = when {
            exit?.reason == "falta de memória" || exit?.reason == "pouca memória" -> "o Android fechou o Jarvis por falta de memória"
            exit?.reason == "erro no motor da IA" || diedInAi -> "o motor da IA travou"
            java != null -> "um erro no app"
            else -> exit?.reason ?: "motivo desconhecido"
        }
        val text = buildString {
            append("Jarvis ${versionName(context)} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}\n")
            append("RAM: %.1f GB · CPU: %s\n".format(ModelCatalog.totalRamGb(context), Build.SUPPORTED_ABIS.joinToString()))
            append("Fechou durante a IA: ${if (diedInAi) "sim" else "não"} · modo seguro: ${if (settings.safeMode) "ligado" else "desligado"}\n")
            exit?.let { append("Motivo do Android: ${it.reason} (${it.code})${it.detail}\n") }
            java?.let { append("\nErro:\n$it\n") }
        }
        reportFile(context).writeText(
            "$why\n" + (if (turnedOn) "1" else "0") + "\n" + text,
        )
    }

    data class Report(val why: String, val safeModeTurnedOn: Boolean, val details: String)

    /** The report of the last unexpected close, until the user dismisses it. */
    fun report(context: Context): Report? {
        val f = reportFile(context)
        if (!f.exists()) return null
        val lines = f.readText().split("\n", limit = 3)
        if (lines.size < 3) return null
        return Report(lines[0], lines[1] == "1", lines[2])
    }

    fun dismiss(context: Context) = reportFile(context).delete()

    private class Exit(val reason: String, val code: Int, val abnormal: Boolean, val detail: String)

    private fun lastExit(context: Context, settings: Settings): Exit? {
        if (Build.VERSION.SDK_INT < 30) return null
        val am = context.getSystemService(ActivityManager::class.java)
        val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return null
        // Each exit is reported once.
        val seen = settings.lastExitSeen
        if (info.timestamp <= seen) return null
        settings.lastExitSeen = info.timestamp
        val (reason, abnormal) = when (info.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "erro no motor da IA" to true
            ApplicationExitInfo.REASON_CRASH -> "erro no app" to true
            ApplicationExitInfo.REASON_LOW_MEMORY -> "falta de memória" to true
            ApplicationExitInfo.REASON_ANR -> "o app travou" to true
            ApplicationExitInfo.REASON_SIGNALED ->
                (if (info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) "pouca memória" else "fechado pelo sistema") to
                    (info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE)
            ApplicationExitInfo.REASON_EXIT_SELF -> "saiu" to false
            ApplicationExitInfo.REASON_USER_REQUESTED -> "fechado pelo usuário" to false
            else -> "código ${info.reason}" to false
        }
        val detail = buildString {
            append(" · em ").append(SimpleDateFormat("dd/MM HH:mm", Locale("pt", "BR")).format(Date(info.timestamp)))
            append(" · memória usada: ${info.pss / 1024} MB (rss ${info.rss / 1024} MB)")
            info.description?.let { append(" · ").append(it.take(300)) }
            if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || info.reason == ApplicationExitInfo.REASON_ANR) {
                runCatching { info.traceInputStream?.use { append("\n").append(readable(it.readBytes())) } }
            }
        }
        return Exit(reason, info.reason, abnormal, detail)
    }

    /** The native crash record is binary: keep the readable lines that matter (signal, library, function). */
    fun readable(bytes: ByteArray): String {
        val runs = mutableListOf<String>()
        val sb = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e) sb.append(c.toChar()) else {
                if (sb.length >= 6) runs.add(sb.toString())
                sb.setLength(0)
            }
        }
        if (sb.length >= 6) runs.add(sb.toString())
        val keys = listOf("SIG", "signal", "Abort", "abort", "fault", "ggml", "llama", "jarvis", "Cause", "GGML", "assert")
        return runs.filter { r -> keys.any { r.contains(it) } }.distinct().take(25).joinToString("\n") { it.take(200) }
    }

    private fun versionName(context: Context) =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
}
