package com.openjarvis.jarvis.llm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.R
import com.openjarvis.jarvis.ui.ModelActivity
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

/** Progress of the current download, watched by the Modelo de IA screen. */
object DownloadState {
    data class Progress(val item: Download?, val done: Long, val total: Long, val stage: String, val error: String? = null)

    @Volatile
    var current = Progress(null, 0, 0, "")
        private set

    private val main = Handler(Looper.getMainLooper())
    private val watchers = mutableSetOf<(Progress) -> Unit>()

    fun watch(w: (Progress) -> Unit) {
        synchronized(watchers) { watchers.add(w) }
        main.post { w(current) }
    }

    fun unwatch(w: (Progress) -> Unit) = synchronized(watchers) { watchers.remove(w) }

    fun set(p: Progress) {
        current = p
        val list = synchronized(watchers) { watchers.toList() }
        main.post { list.forEach { it(p) } }
    }

    val busy get() = current.item != null && current.error == null && current.stage != "pronto"
}

/**
 * Downloads models in the background with a progress notification. Resumes
 * where it stopped and checks the SHA-256 before using any file. This and
 * the connectors are the only times Jarvis uses the internet.
 */
class DownloadService : Service() {
    private val queue = ArrayDeque<Download>()
    private var worker: Thread? = null
    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true
            synchronized(queue) { queue.clear() }
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(EXTRA_ID)
        val item = (ModelCatalog.ALL + ModelCatalog.VOSK).firstOrNull { it.id == id }
        startInForeground(notification(item?.title ?: "Jarvis", 0, 0, "preparando"))
        if (item != null) synchronized(queue) { if (queue.none { it.id == item.id }) queue.addLast(item) }
        if (worker?.isAlive != true) {
            cancelled = false
            worker = thread(name = "jarvis-download") { runQueue() }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun runQueue() {
        while (true) {
            val item = synchronized(queue) { queue.removeFirstOrNull() } ?: break
            try {
                fetch(item)
            } catch (e: Exception) {
                val msg = if (cancelled) "cancelado" else (e.message ?: e.javaClass.simpleName)
                DownloadState.set(DownloadState.Progress(item, 0, item.bytes, "erro", msg))
                notifyDone("Download parado: ${item.title}", msg)
            }
        }
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    private fun fetch(item: Download) {
        val target = if (item == ModelCatalog.VOSK) File(cacheDir, item.fileName) else Files.file(this, item)
        val part = File(target.path + ".part")
        val ok = File(target.path + ".ok")
        if (item != ModelCatalog.VOSK && Files.ready(this, item)) {
            DownloadState.set(DownloadState.Progress(item, item.bytes, item.bytes, "pronto"))
            return
        }
        ok.delete()
        var lastNotify = 0L
        download(item.url, part, item.bytes) { done ->
            val now = System.currentTimeMillis()
            if (now - lastNotify > 700) {
                lastNotify = now
                DownloadState.set(DownloadState.Progress(item, done, item.bytes, "baixando"))
                update(notification(item.title, done, item.bytes, "baixando"))
            }
        }
        DownloadState.set(DownloadState.Progress(item, item.bytes, item.bytes, "conferindo"))
        update(notification(item.title, 0, 0, "conferindo o arquivo"))
        if (part.length() != item.bytes) {
            part.delete()
            throw IOException("tamanho errado; baixe de novo")
        }
        val hash = sha256(part)
        if (!hash.equals(item.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("o arquivo veio diferente do esperado (hash); baixe de novo")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("não consegui salvar o arquivo")
        if (item == ModelCatalog.VOSK) {
            DownloadState.set(DownloadState.Progress(item, item.bytes, item.bytes, "instalando"))
            unzipVosk(target, Files.voskDir(this))
            target.delete()
        } else {
            ok.writeText(item.sha256)
            val app = application as JarvisApp
            if (app.settings.model == null || !Files.ready(this, ModelCatalog.byFile(app.settings.model) ?: item)) {
                app.settings.model = item.fileName
            }
            app.models.reloadSoon()
        }
        DownloadState.set(DownloadState.Progress(item, item.bytes, item.bytes, "pronto"))
        notifyDone("Pronto: ${item.title}", "Baixado e conferido. Já funciona sem internet.")
    }

    private fun download(start: String, part: File, total: Long, progress: (Long) -> Unit) {
        var attempts = 0
        while (true) {
            try {
                downloadOnce(start, part, total, progress)
                return
            } catch (e: IOException) {
                if (cancelled || ++attempts >= 5) throw e
                Thread.sleep(3000L * attempts)
            }
        }
    }

    private fun downloadOnce(start: String, part: File, total: Long, progress: (Long) -> Unit) {
        var url = start
        var have = if (part.exists()) part.length() else 0L
        if (have >= total) return
        var redirects = 0
        while (true) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", "jarvis-local")
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            val code = c.responseCode
            if (code in 300..399) {
                val next = c.getHeaderField("Location") ?: throw IOException("redirecionamento sem destino")
                c.disconnect()
                url = URL(URL(url), next).toString()
                if (++redirects > 8) throw IOException("redirecionamentos demais")
                continue
            }
            if (code == 416) {
                c.disconnect()
                return
            }
            if (code != 200 && code != 206) {
                c.disconnect()
                throw IOException("o servidor respondeu $code")
            }
            if (code == 200) have = 0L
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have)
                out.seek(have)
                c.inputStream.use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled) throw IOException("cancelado")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        progress(have)
                    }
                }
            }
            c.disconnect()
            if (have < total) throw IOException("a conexão caiu")
            return
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Unpacks the zip, dropping its top folder, refusing paths outside the target. */
    private fun unzipVosk(zip: File, dest: File) {
        val tmp = File(dest.path + ".tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        ZipInputStream(zip.inputStream().buffered()).use { z ->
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

    private fun notification(title: String, done: Long, total: Long, stage: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, ModelActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (total > 0) "%s: %.0f de %.0f MB".format(stage, done / 1e6, total / 1e6) else stage
        return Notification.Builder(this, JarvisApp.CHANNEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_notificacao)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .setProgress(if (total > 0) 1000 else 0, if (total > 0) (done * 1000 / total).toInt() else 0, total <= 0)
            .addAction(Notification.Action.Builder(null, "Cancelar", cancel).build())
            .build()
    }

    private fun update(n: Notification) = getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)

    private fun notifyDone(title: String, text: String) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, ModelActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID + 1,
            Notification.Builder(this, JarvisApp.CHANNEL_DOWNLOAD)
                .setSmallIcon(R.drawable.ic_notificacao)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val NOTIFICATION_ID = 40
        const val EXTRA_ID = "id"
        const val ACTION_CANCEL = "cancelar"

        fun start(context: Context, item: Download) {
            context.startForegroundService(Intent(context, DownloadService::class.java).putExtra(EXTRA_ID, item.id))
        }

        fun cancel(context: Context) {
            context.startService(Intent(context, DownloadService::class.java).setAction(ACTION_CANCEL))
        }
    }
}
