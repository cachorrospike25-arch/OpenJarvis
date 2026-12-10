package com.openjarvis.jarvis.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.openjarvis.jarvis.core.OpenWakeWord
import com.openjarvis.jarvis.core.WakeDetector
import com.openjarvis.jarvis.llm.Files
import com.openjarvis.jarvis.store.Settings
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The microphone, 100% on the phone. One thread reads 80 ms at a time and
 * gives it either to the wake word detector ("Ei, Jarvis") or to the Vosk
 * recognizer when Jarvis is waiting for a command or a yes/no answer.
 * No audio is ever saved or sent anywhere.
 */
class Ears(private val context: Context, private val settings: Settings) {

    /** Called on a new thread when the wake word is heard; the command is already being recorded. */
    fun interface WakeListener {
        fun onWake(command: Request)
    }

    class Request internal constructor(
        val grammar: String?,
        val startTimeoutMs: Long,
        val maxMs: Long,
        val onPartial: ((String) -> Unit)?,
    ) {
        val result = CompletableFuture<String?>()

        /** Waits for what was said (null: silence, cancelled or not understood). */
        fun await(): String? = runCatching { result.get(maxMs + 4000, TimeUnit.MILLISECONDS) }.getOrNull()
    }

    @Volatile private var wakeListener: WakeListener? = null
    @Volatile private var wakeArmed = false
    @Volatile private var wakePaused = false
    @Volatile private var request: Request? = null
    @Volatile private var running = false
    private var worker: Thread? = null

    private var vosk: Model? = null
    private var detector: WakeDetector? = null

    /** Microphone loudness 0..1, for the orb. */
    @Volatile
    var level = 0f
        private set

    @Volatile
    var problem: String? = null
        private set

    val voskReady get() = Files.voskReady(context)

    fun hasPermission() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------ wake word

    fun startWakeLoop(listener: WakeListener) {
        wakeListener = listener
        wakeArmed = true
        wakePaused = false
        ensureRunning()
    }

    fun stopWakeLoop() {
        wakeArmed = false
        wakeListener = null
    }

    /** While Jarvis talks or thinks, its own voice must not wake it. */
    fun pauseWake(paused: Boolean) {
        wakePaused = paused
        if (!paused) synchronized(this) { detector?.reset() }
    }

    fun setSensitivity(value: Float) {
        detector?.sensitivity = value
    }

    val lastWakeScore: Float get() = detector?.lastScore ?: 0f

    // --------------------------------------------------------- recognition

    /** Starts recording a command (or an answer); call [Request.await] on a worker thread. */
    fun listen(
        grammar: List<String>? = null,
        startTimeoutMs: Long = 6000,
        maxMs: Long = 12_000,
        onPartial: ((String) -> Unit)? = null,
    ): Request {
        val req = Request(grammar?.let { JSONArray(it + "[unk]").toString() }, startTimeoutMs, maxMs, onPartial)
        if (!voskReady) {
            problem = "O reconhecimento de voz ainda não foi baixado (Menu > Modelo de IA)."
            req.result.complete(null)
            return req
        }
        if (!hasPermission()) {
            problem = "Preciso da permissão do microfone."
            req.result.complete(null)
            return req
        }
        synchronized(this) {
            request?.result?.complete(null)
            request = req
        }
        ensureRunning()
        return req
    }

    fun cancel() {
        request?.result?.complete(null)
    }

    val listening get() = request != null

    /** Loads the speech model ahead of time (about a second). */
    fun prepare() {
        thread(name = "jarvis-vosk-load") { runCatching { voskModel() } }
    }

    @Synchronized
    private fun voskModel(): Model {
        vosk?.let { return it }
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        return Model(Files.voskDir(context).absolutePath).also { vosk = it }
    }

    @Synchronized
    private fun wakeDetector(): WakeDetector {
        detector?.let { return it }
        val a = context.assets
        fun read(name: String) = a.open("wakeword/$name").use { it.readBytes() }
        val scorer = OpenWakeWord(read("melspectrogram.onnx"), read("embedding_model.onnx"), read("hey_jarvis_v0.1.onnx"))
        return WakeDetector(scorer, settings.sensitivity).also { detector = it }
    }

    // ---------------------------------------------------------------- loop

    @Synchronized
    private fun ensureRunning() {
        if (running && worker?.isAlive == true) return
        running = true
        worker = thread(name = "jarvis-microfone", priority = Thread.MAX_PRIORITY) {
            try {
                loop()
            } catch (t: Throwable) {
                Log.e("Jarvis", "microphone loop", t)
                problem = "O microfone parou: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                running = false
                request?.result?.complete(null)
                request = null
            }
        }
    }

    fun shutdown() {
        stopWakeLoop()
        cancel()
        running = false
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        if (!hasPermission()) {
            problem = "Preciso da permissão do microfone."
            return
        }
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, OpenWakeWord.FRAME * 2 * 8),
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            problem = "Não consegui abrir o microfone (outro app pode estar usando)."
            return
        }
        problem = null
        val frame = ShortArray(OpenWakeWord.FRAME)
        var recognizer: Recognizer? = null
        var active: Request? = null
        var started = 0L
        var heard = false
        var idleSince = System.currentTimeMillis()
        rec.startRecording()
        try {
            while (running) {
                var got = 0
                while (got < frame.size && running) {
                    val n = rec.read(frame, got, frame.size - got)
                    if (n <= 0) throw IllegalStateException("leitura do microfone falhou ($n)")
                    got += n
                }
                level = loudness(frame)

                val req = request
                if (req != null) {
                    idleSince = System.currentTimeMillis()
                    if (req !== active) {
                        recognizer?.close()
                        recognizer = newRecognizer(req)
                        active = req
                        started = System.currentTimeMillis()
                        heard = false
                    }
                    val r = recognizer ?: break
                    val elapsed = System.currentTimeMillis() - started
                    if (r.acceptWaveForm(frame, frame.size)) {
                        val text = textOf(r.result, "text")
                        if (text.isNotEmpty()) req.result.complete(text)
                        else if (heard || elapsed > req.startTimeoutMs) req.result.complete(null)
                    } else {
                        val partial = textOf(r.partialResult, "partial")
                        if (partial.isNotEmpty()) {
                            heard = true
                            req.onPartial?.invoke(partial)
                        }
                        if (!heard && elapsed > req.startTimeoutMs) req.result.complete(null)
                        if (elapsed > req.maxMs) req.result.complete(textOf(r.finalResult, "text").ifEmpty { null })
                    }
                    if (req.result.isDone) {
                        synchronized(this) { if (request === req) request = null }
                        recognizer?.close()
                        recognizer = null
                        active = null
                    }
                    continue
                }

                if (wakeArmed) {
                    idleSince = System.currentTimeMillis()
                    if (wakePaused) continue
                    val d = wakeDetector()
                    if (d.feed(frame)) {
                        // Start recording the command right away: no word is lost.
                        val command = Request(null, 5000, 12_000, null)
                        synchronized(this) { request = command }
                        wakePaused = true
                        val l = wakeListener
                        thread(name = "jarvis-acordou") { l?.onWake(command) }
                    }
                } else if (System.currentTimeMillis() - idleSince > 3000) {
                    break // Nothing to listen for: release the microphone.
                }
            }
        } finally {
            recognizer?.close()
            rec.stop()
            rec.release()
            level = 0f
        }
    }

    private fun newRecognizer(req: Request): Recognizer {
        val model = voskModel()
        val r = if (req.grammar != null) Recognizer(model, SAMPLE_RATE.toFloat(), req.grammar) else Recognizer(model, SAMPLE_RATE.toFloat())
        // Start-silence limit, end-of-speech pause, maximum length (seconds).
        r.setEndpointerDelays(req.startTimeoutMs / 1000f, 0.7f, req.maxMs / 1000f)
        return r
    }

    private fun textOf(json: String?, key: String): String =
        runCatching { JSONObject(json ?: "{}").optString(key) }.getOrDefault("").replace("[unk]", "").trim()

    private fun loudness(frame: ShortArray): Float {
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val rms = sqrt(sum / frame.size)
        val db = 20 * log10(rms.coerceAtLeast(1.0) / 32768.0)
        return ((db + 60) / 50).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val SAMPLE_RATE = OpenWakeWord.SAMPLE_RATE

        /** Words for yes/no answers, so the recognizer picks only among these. */
        val YES_NO = listOf(
            "sim", "não", "nao", "pode", "claro", "confirmo", "confirma", "cancela", "cancelar",
            "negativo", "positivo", "ok", "isso", "manda", "pare", "espera", "pode sim", "não pode",
        )
    }
}
