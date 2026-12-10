package com.openjarvis.jarvis.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.openjarvis.jarvis.core.Text
import com.openjarvis.jarvis.store.Settings
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The phone's own text-to-speech in Brazilian Portuguese. Prefers a voice
 * that works offline; [problem] says in plain words when there is none.
 */
class Speaker(context: Context, private val settings: Settings) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val ready = CountDownLatch(1)
    private val done = ConcurrentHashMap<String, () -> Unit>()

    @Volatile
    var problem: String? = null
        private set

    @Volatile
    var speaking = false
        private set

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status -> setup(status == TextToSpeech.SUCCESS) }

    private fun setup(ok: Boolean) {
        if (!ok) {
            problem = "A voz do celular não iniciou. Instale \"Serviços de voz do Google\" ou outro motor de voz."
            ready.countDown()
            return
        }
        val br = Locale.forLanguageTag("pt-BR")
        val result = tts.setLanguage(br)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            problem = "A voz em português não está instalada: Configurações > Idioma > Saída de texto para voz > instalar dados de voz."
        }
        // Prefer a Brazilian voice that does not need the internet.
        val offline = runCatching {
            tts.voices?.filter { v: Voice -> v.locale.language == "pt" && !v.isNetworkConnectionRequired }
                ?.sortedWith(compareByDescending<Voice> { it.locale.country == "BR" }.thenByDescending { it.quality })
                ?.firstOrNull()
        }.getOrNull()
        if (offline != null) {
            tts.voice = offline
        } else if (problem == null) {
            problem = "Sua voz em português pode precisar de internet. Para ficar 100% offline: Configurações > Saída de texto para voz > " +
                "Instalar dados de voz > Português (Brasil)."
        }
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) = finish(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) = finish(utteranceId)
            override fun onError(utteranceId: String, errorCode: Int) = finish(utteranceId)
            override fun onStop(utteranceId: String, interrupted: Boolean) = finish(utteranceId)
        })
        ready.countDown()
    }

    private fun finish(id: String) {
        done.remove(id)?.invoke()
        if (done.isEmpty()) {
            speaking = false
            audio.abandonAudioFocusRequest(focus)
        }
    }

    /** Speaks and calls [then] when finished (on a binder thread). */
    fun speak(text: String, then: () -> Unit = {}) {
        val clean = Text.speakable(text)
        if (clean.isBlank() || !ready.await(5, TimeUnit.SECONDS) || tts.defaultEngine == null) {
            then()
            return
        }
        val id = UUID.randomUUID().toString()
        done[id] = then
        speaking = true
        audio.requestAudioFocus(focus)
        tts.setSpeechRate(settings.speechRate)
        if (tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) finish(id)
    }

    /** Speaks and waits until the sentence ends (worker threads only). */
    fun speakAndWait(text: String) {
        val latch = CountDownLatch(1)
        speak(text) { latch.countDown() }
        latch.await(60, TimeUnit.SECONDS)
    }

    fun stop() {
        val pending = done.keys.toList()
        tts.stop()
        pending.forEach(::finish)
    }

    fun release() {
        stop()
        tts.shutdown()
    }
}
