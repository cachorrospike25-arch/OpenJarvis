package com.openjarvis.jarvis

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/** The phone's own speech recognizer and voice, in Brazilian Portuguese. Main thread only. */
class Voice(
    context: Context,
    private val onLevel: (Float) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onProblem: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val recognizer: SpeechRecognizer? =
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    private var heard: ((String?) -> Unit)? = null

    private var ttsReady = false
    private val waitingToSpeak = mutableListOf<Pair<String, () -> Unit>>()
    private val whenDone = HashMap<String, () -> Unit>()
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        main.post { onTtsReady(status == TextToSpeech.SUCCESS) }
    }

    var isSpeaking = false
        private set
    val isListening: Boolean get() = heard != null

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) = finished(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) = finished(utteranceId)
            override fun onError(utteranceId: String, errorCode: Int) = finished(utteranceId)
        })
    }

    private fun onTtsReady(ok: Boolean) {
        ttsReady = ok
        if (ok) {
            val result = tts.setLanguage(Locale.forLanguageTag("pt-BR"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                onProblem("A voz em português não está instalada: Configurações > Idioma > Saída de texto para voz.")
            }
        } else {
            onProblem("A voz do celular não iniciou; as respostas vão só aparecer na tela.")
        }
        val pending = waitingToSpeak.toList()
        waitingToSpeak.clear()
        pending.forEach { (text, done) -> speak(text, done) }
    }

    private fun finished(id: String) {
        main.post {
            val done = whenDone.remove(id) ?: return@post
            if (whenDone.isEmpty()) isSpeaking = false
            done()
        }
    }

    fun speak(text: String, done: () -> Unit = {}) {
        if (text.isBlank()) {
            main.post(done)
            return
        }
        if (!ttsReady) {
            if (tts.defaultEngine == null) main.post(done) else waitingToSpeak.add(text to done)
            return
        }
        val id = UUID.randomUUID().toString()
        whenDone[id] = done
        isSpeaking = true
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) finished(id)
    }

    /** Stops talking; pending "done" callbacks are dropped on purpose. */
    fun stopSpeaking() {
        whenDone.clear()
        waitingToSpeak.clear()
        isSpeaking = false
        tts.stop()
    }

    /** Listens once; calls back with what was said, or null for silence or errors. */
    fun listen(callback: (String?) -> Unit) {
        val r = recognizer ?: run {
            onProblem("Este celular não tem reconhecimento de voz. Instale o app Google e tente de novo, ou digite.")
            callback(null)
            return
        }
        cancelListening()
        heard = callback
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = onLevel(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = onLevel(0f)
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onPartial)
            }

            override fun onResults(results: Bundle?) {
                deliver(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
            }

            override fun onError(error: Int) {
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        onProblem("Preciso da permissão do microfone.")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        onProblem("O reconhecimento de voz precisa de internet.")
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                        onProblem("O microfone está ocupado por outro app.")
                }
                deliver(null)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        r.startListening(intent)
    }

    private fun deliver(text: String?) {
        val callback = heard ?: return
        heard = null
        onLevel(0f)
        callback(text?.trim()?.takeIf { it.isNotEmpty() })
    }

    fun cancelListening() {
        if (heard != null) {
            heard = null
            recognizer?.cancel()
            onLevel(0f)
        }
    }

    fun release() {
        cancelListening()
        recognizer?.destroy()
        tts.stop()
        tts.shutdown()
    }
}
