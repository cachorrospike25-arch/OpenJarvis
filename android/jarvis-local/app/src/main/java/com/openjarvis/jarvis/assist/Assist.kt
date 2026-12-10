package com.openjarvis.jarvis.assist

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.openjarvis.jarvis.ui.MainActivity

/**
 * Lets the user pick Jarvis as the phone's digital assistant (long press on
 * Home, the assistant gesture or the headset button). Being the assistant
 * also lets Jarvis open apps while working in the background.
 *
 * "Ok Google"-style hotword hardware is reserved by Android for system apps,
 * so the wake word runs in JarvisService instead.
 */
class JarvisInteractionService : VoiceInteractionService()

class JarvisSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = JarvisSession(this)
}

class JarvisSession(service: JarvisSessionService) : VoiceInteractionSession(service) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_LISTEN, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startAssistantActivity(intent) }.onFailure { context.startActivity(intent) }
        hide()
    }
}

/** Android asks every assistant for a recognizer. Jarvis's own lives in voice/Ears.kt. */
class JarvisRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(listener: Callback?) {}

    override fun onStopListening(listener: Callback?) {}
}
