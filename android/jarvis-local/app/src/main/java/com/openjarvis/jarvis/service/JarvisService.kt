package com.openjarvis.jarvis.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.R
import com.openjarvis.jarvis.core.Conversation
import com.openjarvis.jarvis.core.Skill
import com.openjarvis.jarvis.core.YesNo
import com.openjarvis.jarvis.ui.MainActivity
import com.openjarvis.jarvis.voice.Ears
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What Jarvis is doing now, for the orb on screen. */
object Status {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING, PAUSED, OFF }

    data class Now(val state: State, val heard: String = "", val said: String = "")

    @Volatile
    var now = Now(State.OFF)
        private set
    private val main = Handler(Looper.getMainLooper())
    private val watchers = mutableSetOf<(Now) -> Unit>()

    fun watch(w: (Now) -> Unit) {
        synchronized(watchers) { watchers.add(w) }
        main.post { w(now) }
    }

    fun unwatch(w: (Now) -> Unit) = synchronized(watchers) { watchers.remove(w) }

    fun set(n: Now) {
        now = n
        val list = synchronized(watchers) { watchers.toList() }
        main.post { list.forEach { it(n) } }
    }
}

/**
 * Listens for "Ei, Jarvis" with the app closed and the screen off. Android
 * requires a fixed notification for this ("Jarvis ouvindo"), with Pausar and
 * Desligar. Everything heard is processed on the phone and then discarded.
 */
class JarvisService : Service() {
    private lateinit var app: JarvisApp
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "jarvis-voz") }
    private var paused = false
    private var pendingConfirm: CompletableFuture<Boolean>? = null
    private var receiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app = JarvisApp.of(this)
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                app.settings.wakeEnabled = false
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                paused = true
                app.ears.stopWakeLoop()
                Status.set(Status.Now(Status.State.PAUSED))
                update()
                return START_STICKY
            }
            ACTION_RESUME -> paused = false
            ACTION_ANSWER -> {
                pendingConfirm?.complete(intent.getBooleanExtra(EXTRA_YES, false))
                return START_STICKY
            }
        }
        if (!canListen()) {
            shutdown()
            return START_NOT_STICKY
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        } catch (e: Exception) {
            // Android 12+ refuses a microphone service started from the background.
            Log.w("Jarvis", "startForeground refused", e)
            BootReceiver.tapToStart(this)
            stopSelf()
            return START_NOT_STICKY
        }
        registerEvents()
        if (!paused) startListening()
        update()
        return START_STICKY
    }

    private fun canListen(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && app.ears.voskReady

    private fun startListening() {
        app.ears.prepare()
        app.preloadLocalModel()
        app.ears.startWakeLoop { command -> worker.execute { conversation(command) } }
        Status.set(Status.Now(Status.State.IDLE))
    }

    private fun shutdown() {
        app.ears.stopWakeLoop()
        app.ears.cancel()
        unregisterEvents()
        Status.set(Status.Now(Status.State.OFF))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        app.ears.stopWakeLoop()
        unregisterEvents()
        worker.shutdownNow()
        if (Status.now.state != Status.State.OFF) Status.set(Status.Now(Status.State.OFF))
        super.onDestroy()
    }

    // --------------------------------------------------------- conversation

    private fun feedback() {
        if (app.settings.vibrate) {
            runCatching { getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE)) }
        }
        if (app.settings.beep) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45)
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 120)
                Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 400)
            }
        }
    }

    /** One exchange after the wake word, plus follow-ups while Jarvis is asking something. */
    private fun conversation(first: Ears.Request) {
        try {
            feedback()
            Status.set(Status.Now(Status.State.LISTENING))
            var heard = first.await()
            var rounds = 0
            while (!heard.isNullOrBlank() && rounds < 4) {
                rounds++
                Status.set(Status.Now(Status.State.THINKING, heard))
                val answer = try {
                    app.brain.handle(heard, voice)
                } catch (t: Throwable) {
                    Log.e("Jarvis", "brain", t)
                    "Deu um erro aqui: ${t.message ?: t.javaClass.simpleName}."
                }
                say(answer, heard)
                // A question waits for the answer, without the wake word.
                if (!answer.trim().endsWith("?")) break
                Status.set(Status.Now(Status.State.LISTENING))
                heard = app.ears.listen(startTimeoutMs = 6000).await()
            }
        } finally {
            Status.set(Status.Now(if (paused) Status.State.PAUSED else Status.State.IDLE))
            app.ears.pauseWake(false)
        }
    }

    private fun say(text: String, heard: String = "") {
        if (text.isBlank()) return
        Status.set(Status.Now(Status.State.SPEAKING, heard, text))
        app.speaker.speakAndWait(text)
    }

    /** Questions in the background: by voice, or by tapping Sim/Não in the notification. */
    private val voice = object : Conversation {
        override fun note(text: String) = say(text)

        override fun confirm(question: String): Boolean {
            val future = CompletableFuture<Boolean>()
            pendingConfirm = future
            showConfirm(question)
            try {
                repeat(2) { attempt ->
                    say(if (attempt == 0) question else "Não entendi. Diga sim ou não.")
                    if (future.isDone) return future.get()
                    Status.set(Status.Now(Status.State.LISTENING))
                    val req = app.ears.listen(Ears.YES_NO, startTimeoutMs = 6000, maxMs = 6000)
                    val spoken = CompletableFuture.supplyAsync { req.await() }
                    // Whatever comes first: a tap or a voice answer.
                    val answer = CompletableFuture.anyOf(future, spoken).get(15, TimeUnit.SECONDS)
                    if (future.isDone) {
                        app.ears.cancel()
                        return future.get()
                    }
                    when (YesNo.parse(answer as String?)) {
                        YesNo.Answer.YES -> return true
                        YesNo.Answer.NO -> return false
                        YesNo.Answer.UNCLEAR -> Unit
                    }
                }
                return false
            } catch (e: Exception) {
                return false
            } finally {
                pendingConfirm = null
                getSystemService(NotificationManager::class.java).cancel(CONFIRM_ID)
            }
        }

        override fun ask(question: String): String? {
            say(question)
            Status.set(Status.Now(Status.State.LISTENING))
            return app.ears.listen(startTimeoutMs = 7000).await()
        }
    }

    private fun showConfirm(question: String) {
        fun answer(yes: Boolean) = PendingIntent.getService(
            this, if (yes) 11 else 12,
            Intent(this, JarvisService::class.java).setAction(ACTION_ANSWER).putExtra(EXTRA_YES, yes),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        getSystemService(NotificationManager::class.java).notify(
            CONFIRM_ID,
            Notification.Builder(this, JarvisApp.CHANNEL_ACTIONS)
                .setSmallIcon(R.drawable.ic_notificacao)
                .setContentTitle("O Jarvis pede confirmação")
                .setContentText(question)
                .setStyle(Notification.BigTextStyle().bigText(question))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setTimeoutAfter(20_000)
                .addAction(Notification.Action.Builder(null, "Sim", answer(true)).build())
                .addAction(Notification.Action.Builder(null, "Não", answer(false)).build())
                .build(),
        )
    }

    // --------------------------------------------------------------- skills

    /** Runs a skill now (time or event trigger), speaking the result. */
    fun runSkill(skill: Skill) {
        worker.execute {
            app.ears.pauseWake(true)
            try {
                Status.set(Status.Now(Status.State.THINKING, skill.name))
                say(app.brain.runSkill(skill, voice))
            } finally {
                Status.set(Status.Now(if (paused) Status.State.PAUSED else Status.State.IDLE))
                app.ears.pauseWake(false)
            }
        }
    }

    private fun registerEvents() {
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val event = when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED -> "carregador_conectado"
                    Intent.ACTION_POWER_DISCONNECTED -> "carregador_desconectado"
                    AudioManager.ACTION_HEADSET_PLUG ->
                        if (isInitialStickyBroadcast) null
                        else if (intent.getIntExtra("state", 0) == 1) "fone_conectado" else "fone_desconectado"
                    else -> null
                } ?: return
                SkillScheduler.skillsForEvent(app, event).forEach(::runSkill)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, filter, RECEIVER_NOT_EXPORTED) else registerReceiver(r, filter)
        receiver = r
    }

    private fun unregisterEvents() {
        receiver?.let { runCatching { unregisterReceiver(it) } }
        receiver = null
    }

    // --------------------------------------------------------- notification

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun action(name: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, JarvisService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, JarvisApp.CHANNEL_LISTEN)
            .setSmallIcon(R.drawable.ic_notificacao)
            .setContentTitle(if (paused) "Jarvis pausado" else "Jarvis ouvindo")
            .setContentText(if (paused) "Toque em Retomar para eu voltar a ouvir." else "Diga \"Ei, Jarvis\". Nada sai do celular.")
            .setOngoing(true)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (paused) {
            b.addAction(Notification.Action.Builder(null, "Retomar", action(ACTION_RESUME, 2)).build())
        } else {
            b.addAction(Notification.Action.Builder(null, "Pausar", action(ACTION_PAUSE, 3)).build())
        }
        b.addAction(Notification.Action.Builder(null, "Desligar", action(ACTION_STOP, 4)).build())
        return b.build()
    }

    private fun update() = getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())

    companion object {
        const val NOTIFICATION_ID = 10
        private const val CONFIRM_ID = 11
        const val ACTION_STOP = "desligar"
        const val ACTION_PAUSE = "pausar"
        const val ACTION_RESUME = "retomar"
        const val ACTION_ANSWER = "responder"
        const val EXTRA_YES = "sim"

        @Volatile
        var instance: JarvisService? = null
            private set

        /** Call from a visible screen (Android only allows the microphone service from there). */
        fun start(context: Context) {
            JarvisApp.of(context).settings.wakeEnabled = true
            context.startForegroundService(Intent(context, JarvisService::class.java).setAction(ACTION_RESUME))
        }

        fun stop(context: Context) {
            JarvisApp.of(context).settings.wakeEnabled = false
            instance?.let { context.startService(Intent(context, JarvisService::class.java).setAction(ACTION_STOP)) }
        }

        val running get() = instance != null
    }
}
