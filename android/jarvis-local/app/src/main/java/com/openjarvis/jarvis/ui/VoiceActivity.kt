package com.openjarvis.jarvis.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Switch
import android.widget.TextView
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.llm.Files
import com.openjarvis.jarvis.service.JarvisService

/** Background listening, wake word sensitivity, the voice, and the Android settings that matter. */
class VoiceActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var listenSwitch: Switch
    private lateinit var meter: TextView
    private lateinit var checks: TextView
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        val page = page("Voz")

        page.heading("Ouvir com o app fechado")
        page.label(
            "Diga \"Ei, Jarvis\" (ou \"Hey, Jarvis\"), faça uma pausinha curta e fale o pedido. Funciona com a tela bloqueada. " +
                "O Android exige um aviso fixo na barra (\"Jarvis ouvindo\") enquanto o microfone está ligado; nele há Pausar e Desligar. " +
                "Nada do que você fala é gravado ou enviado.",
            14f, Ui.MUTED,
        )
        listenSwitch = page.toggle("Ouvir \"Ei, Jarvis\" em segundo plano", app.settings.wakeEnabled) { on -> setListening(on) }

        page.label("Sensibilidade", 15f, top = 12)
        page.label("Mais alta: acorda mais fácil (e às vezes sem querer). Mais baixa: precisa falar mais claro.", 13f, Ui.MUTED)
        page.slider(100, (app.settings.sensitivity * 100).toInt()) { v ->
            app.settings.sensitivity = v / 100f
            app.ears.setSensitivity(v / 100f)
        }
        meter = page.label("", 13f, Ui.MUTED)

        page.toggle("Bip quando eu acordar", app.settings.beep) { app.settings.beep = it }
        page.toggle("Vibrar quando eu acordar", app.settings.vibrate) { app.settings.vibrate = it }
        page.toggle("Falar as respostas no chat", app.settings.speakInChat) { app.settings.speakInChat = it }

        page.label("Velocidade da fala", 15f, top = 12)
        page.slider(120, ((app.settings.speechRate - 0.6f) * 100).toInt()) { v -> app.settings.speechRate = 0.6f + v / 100f }
        page.button("Ouvir um exemplo") { app.speaker.speak("Olá! Eu sou o Jarvis e estou falando nesta velocidade.") }
        page.button("Vozes do celular (instalar voz offline)") { openSettings(Intent("com.android.settings.TTS_SETTINGS")) }

        page.heading("Para funcionar sempre")
        checks = page.label("", 14f)
        page.button("Tirar o Jarvis da economia de bateria") { batteryExemption() }
        page.button("Tornar o Jarvis o assistente padrão") {
            dialog(
                "Assistente padrão",
                "Na próxima tela, escolha \"App assistente digital\" (ou \"Assistência e entrada por voz\") e selecione Jarvis. " +
                    "Assim ele abre com o gesto de assistente ou segurando o botão Início, e consegue abrir apps sozinho mesmo em segundo plano.",
                yes = "Abrir",
            ) {
                openSettings(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS), Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        }
        page.button("Permitir abrir apps sozinho (sobrepor)") {
            openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        page.label(
            "Por que tudo isso? O Android economiza bateria fechando apps em segundo plano, e só deixa apps abrirem telas sozinhos se forem o assistente padrão ou tiverem a permissão de sobrepor. " +
                "Alguns fabricantes (Xiaomi, Samsung, Motorola) têm ainda uma opção própria de \"inicialização automática\" ou \"apps em suspensão\": coloque o Jarvis como permitido lá também.",
            13f, Ui.MUTED, top = 10,
        )
    }

    override fun onResume() {
        super.onResume()
        listenSwitch.isChecked = app.settings.wakeEnabled && JarvisService.running
        updateChecks()
        tick()
    }

    override fun onPause() {
        main.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun tick() {
        meter.text = if (JarvisService.running) {
            "Ouvindo agora. Nota da última escuta: %.2f (acorda acima de %.2f)".format(app.ears.lastWakeScore, 0.8f - 0.6f * app.settings.sensitivity)
        } else {
            "Desligado."
        }
        main.postDelayed({ tick() }, 300)
    }

    private fun setListening(on: Boolean) {
        if (!on) {
            JarvisService.stop(this)
            updateChecks()
            return
        }
        when {
            !Files.voskReady(this) -> {
                listenSwitch.isChecked = false
                dialog("Falta o reconhecimento de voz", "Baixe primeiro o modelo de voz (32 MB) em Modelo de IA.", yes = "Abrir") {
                    startActivity(Intent(this, ModelActivity::class.java))
                }
            }
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> {
                listenSwitch.isChecked = false
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            }
            Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> {
                listenSwitch.isChecked = false
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            }
            else -> {
                JarvisService.start(this)
                toast("Pronto! Diga \"Ei, Jarvis\".")
            }
        }
        updateChecks()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            listenSwitch.isChecked = true
        } else if (requestCode == REQ_NOTIFY) {
            // Works without it, but the "Jarvis ouvindo" notice may be hidden.
            JarvisService.start(this)
            listenSwitch.isChecked = true
        } else {
            toast("Sem o microfone eu não consigo ouvir.")
        }
    }

    private fun updateChecks() {
        val pm = getSystemService(PowerManager::class.java)
        val battery = pm.isIgnoringBatteryOptimizations(packageName)
        val assistant = JarvisApp.isDefaultAssistant(this)
        val overlay = Settings.canDrawOverlays(this)
        checks.text = listOf(
            (if (battery) "✓" else "✗") + " Fora da economia de bateria",
            (if (assistant) "✓" else "✗") + " Assistente padrão",
            (if (overlay) "✓" else "○") + " Abrir apps sozinho (opcional se for o assistente)",
        ).joinToString("\n")
    }

    @SuppressLint("BatteryLife")
    private fun batteryExemption() {
        openSettings(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
    }

    private fun openSettings(vararg intents: Intent) {
        for (i in intents) {
            if (runCatching { startActivity(i) }.isSuccess) return
        }
        toast("Este celular não tem essa tela. Procure nas Configurações.")
    }

    companion object {
        private const val REQ_MIC = 1
        private const val REQ_NOTIFY = 2
    }
}
