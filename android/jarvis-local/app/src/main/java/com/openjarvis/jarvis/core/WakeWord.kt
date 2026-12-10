package com.openjarvis.jarvis.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer

/** Turns 80 ms of audio into a wake word score (0..1). */
interface WakeScorer : Closeable {
    fun score(frame: ShortArray): Float
    fun reset()
}

/**
 * openWakeWord "hey jarvis" on ONNX Runtime, all on the phone:
 * audio (16 kHz) -> mel spectrogram -> speech embedding -> classifier.
 * Same steps as the Python openwakeword package, 1280 samples at a time.
 */
class OpenWakeWord(melModel: ByteArray, embeddingModel: ByteArray, wakeModel: ByteArray) : WakeScorer {
    private val env = OrtEnvironment.getEnvironment().apply {
        // ONNX Runtime ships usage telemetry; Jarvis promises none. The Android
        // uploader is also removed from the manifest (tools:node="remove").
        runCatching { setTelemetry(false) }
    }
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
    }
    private val mel = env.createSession(melModel, options)
    private val embedding = env.createSession(embeddingModel, options)
    private val wake = env.createSession(wakeModel, options)
    private val melIn = mel.inputNames.first()
    private val embIn = embedding.inputNames.first()
    private val wakeIn = wake.inputNames.first()

    private val raw = ShortArray(RAW_KEEP)
    private var rawCount = 0
    private val mels = ArrayDeque<FloatArray>()
    private val features = ArrayDeque<FloatArray>()
    private var frames = 0

    init {
        reset()
    }

    override fun reset() {
        rawCount = 0
        mels.clear()
        repeat(MEL_WINDOW) { mels.addLast(FloatArray(MEL_BINS) { 1f }) }
        features.clear()
        repeat(FEATURE_WINDOW) { features.addLast(FloatArray(EMBEDDING)) }
        frames = 0
    }

    override fun score(frame: ShortArray): Float {
        require(frame.size == FRAME) { "frame must have $FRAME samples" }
        // Keep the last 1280 + 480 samples: the mel model needs 3 frames of context.
        val keep = minOf(rawCount, RAW_KEEP - FRAME)
        System.arraycopy(raw, rawCount - keep, raw, 0, keep)
        System.arraycopy(frame, 0, raw, keep, FRAME)
        rawCount = keep + FRAME

        // 1. Mel spectrogram (x/10 + 2, as openwakeword does).
        val audio = FloatArray(rawCount) { raw[it].toFloat() }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(1, rawCount.toLong())).use { t ->
            mel.run(mapOf(melIn to t)).use { r ->
                val out = (r[0].value as Array<*>)
                // Shape [1, 1, frames, 32]
                @Suppress("UNCHECKED_CAST")
                val rows = ((out[0] as Array<*>)[0] as Array<FloatArray>)
                for (row in rows) {
                    mels.addLast(FloatArray(MEL_BINS) { row[it] / 10f + 2f })
                }
            }
        }
        while (mels.size > MEL_KEEP) mels.removeFirst()

        // 2. Embedding of the last 76 mel frames.
        val window = FloatArray(MEL_WINDOW * MEL_BINS)
        val start = mels.size - MEL_WINDOW
        for (i in 0 until MEL_WINDOW) System.arraycopy(mels[start + i], 0, window, i * MEL_BINS, MEL_BINS)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(window), longArrayOf(1, MEL_WINDOW.toLong(), MEL_BINS.toLong(), 1)).use { t ->
            embedding.run(mapOf(embIn to t)).use { r ->
                // Shape [1, 1, 1, 96]
                @Suppress("UNCHECKED_CAST")
                val v = (((r[0].value as Array<*>)[0] as Array<*>)[0] as Array<FloatArray>)[0]
                features.addLast(v.copyOf())
            }
        }
        while (features.size > FEATURE_WINDOW) features.removeFirst()

        // 3. Classifier over the last 16 embeddings (about 1.3 s).
        val input = FloatArray(FEATURE_WINDOW * EMBEDDING)
        features.forEachIndexed { i, f -> System.arraycopy(f, 0, input, i * EMBEDDING, EMBEDDING) }
        val score = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, FEATURE_WINDOW.toLong(), EMBEDDING.toLong())).use { t ->
            wake.run(mapOf(wakeIn to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                (r[0].value as Array<FloatArray>)[0][0]
            }
        }
        frames++
        // The first second has no real history yet.
        return if (frames <= WARMUP_FRAMES) 0f else score
    }

    override fun close() {
        wake.close()
        embedding.close()
        mel.close()
        options.close()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME = 1280
        private const val RAW_KEEP = FRAME + 480
        private const val MEL_BINS = 32
        private const val MEL_WINDOW = 76
        private const val MEL_KEEP = 200
        private const val EMBEDDING = 96
        private const val FEATURE_WINDOW = 16
        private const val WARMUP_FRAMES = 16
    }
}

/**
 * When to wake: the score must pass the threshold, and then Jarvis rests
 * for a moment so one "Ei, Jarvis" does not count twice.
 */
class WakeDetector(private val scorer: WakeScorer, sensitivity: Float = 0.5f) {
    /** 0 = hard to wake (fewer false alarms), 1 = easy to wake. */
    @Volatile
    var sensitivity: Float = sensitivity.coerceIn(0f, 1f)

    val threshold: Float get() = 0.8f - 0.6f * sensitivity

    private var cooldown = 0

    @Volatile
    var lastScore = 0f
        private set

    /** True when the wake word ends in this frame. */
    fun feed(frame: ShortArray): Boolean {
        val s = scorer.score(frame)
        lastScore = s
        if (cooldown > 0) {
            cooldown--
            return false
        }
        if (s >= threshold) {
            cooldown = COOLDOWN_FRAMES
            return true
        }
        return false
    }

    fun reset() {
        scorer.reset()
        cooldown = 0
    }

    companion object {
        /** About 2 seconds. */
        const val COOLDOWN_FRAMES = 25
    }
}
