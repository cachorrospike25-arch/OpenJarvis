package com.openjarvis.jarvis.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.R
import com.openjarvis.jarvis.core.ClaudeModels
import com.openjarvis.jarvis.core.Conversation
import com.openjarvis.jarvis.core.Picture
import com.openjarvis.jarvis.core.Text
import com.openjarvis.jarvis.core.YesNo
import com.openjarvis.jarvis.llm.DownloadService
import com.openjarvis.jarvis.llm.DownloadState
import com.openjarvis.jarvis.llm.Files
import com.openjarvis.jarvis.llm.ModelCatalog
import com.openjarvis.jarvis.llm.ModelManager
import com.openjarvis.jarvis.service.JarvisService
import com.openjarvis.jarvis.service.Status
import com.openjarvis.jarvis.voice.Ears
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The chat: the orb, the conversation, a text box and the microphone. */
class MainActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var orb: OrbView
    private lateinit var statusLine: TextView
    private lateinit var modelChip: TextView
    private lateinit var vpnChip: TextView
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var mic: ImageButton
    private var setupCard: View? = null
    private lateinit var attachedChip: TextView
    private var attached: Picture? = null

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "jarvis-chat") }
    @Volatile private var busy = false
    @Volatile private var lastByVoice = false
    @Volatile private var pendingAsk: CompletableFuture<String?>? = null
    private var listenWhenReady = false

    private val statusWatcher: (Status.Now) -> Unit = { now -> if (!busy) showState(now.state) }
    private val modelWatcher: (ModelManager.State) -> Unit = { main.post { updateModelChip(); refreshSetup() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        buildLayout()
        if (!app.settings.welcomed) {
            app.settings.welcomed = true
            say(
                "Oi! Eu sou o Jarvis. Ouço e entendo sua voz aqui no celular, sem mandar o áudio para a internet. " +
                    "Para pensar, uso a IA do próprio celular (grátis e offline) ou o Claude, da Anthropic, se você colocar uma chave da API " +
                    "(bem mais esperto, lê prints e pesquisa na web; paga por uso). Primeiro, siga os passos abaixo uma vez.",
                speak = false,
            )
        }
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        app.launcher.foreground = true
        app.permissionAsker = { p -> runOnUiThread { requestPermissions(arrayOf(p), REQ_TOOL) } }
        Status.watch(statusWatcher)
        app.models.listen(modelWatcher)
        app.bundledDone = { main.post { updateModelChip(); refreshSetup() } }
        app.preloadLocalModel()
        DownloadState.watch(downloadWatcher)
        autoSetup()
        updateModelChip()
        refreshSetup()
        showCrashReport()
        if (listenWhenReady) {
            listenWhenReady = false
            main.postDelayed({ startListening() }, 300)
        }
    }

    override fun onPause() {
        app.launcher.foreground = false
        app.permissionAsker = null
        Status.unwatch(statusWatcher)
        app.models.unlisten(modelWatcher)
        app.bundledDone = null
        DownloadState.unwatch(downloadWatcher)
        super.onPause()
    }

    override fun onDestroy() {
        pendingAsk?.complete(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- layout

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            fitsSystemWindows = true
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(8), dp(4))
        }
        top.addView(TextView(this).apply {
            text = "JARVIS"
            textSize = 20f
            letterSpacing = 0.2f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.ACCENT)
        })
        modelChip = TextView(this).apply {
            textSize = 12f
            setTextColor(Ui.MUTED)
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = rounded(Ui.CARD, dp(10).toFloat())
            setOnClickListener {
                val screen = if (app.brain.activeBrain() == "local") ModelActivity::class.java else ClaudeActivity::class.java
                startActivity(Intent(this@MainActivity, screen))
            }
        }
        top.addView(modelChip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        vpnChip = TextView(this).apply {
            textSize = 12f
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = rounded(Ui.CARD, dp(10).toFloat())
            contentDescription = "VPN"
            setOnClickListener { startActivity(Intent(this@MainActivity, NetActivity::class.java)) }
        }
        top.addView(vpnChip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(TextView(this).apply {
            text = "⋮"
            textSize = 26f
            setTextColor(Ui.TEXT)
            setPadding(dp(16), dp(2), dp(12), dp(2))
            contentDescription = "Menu"
            setOnClickListener { menu(it) }
        })
        root.addView(top)

        orb = OrbView(this).apply { setOnClickListener { toggleListening() } }
        orb.contentDescription = "Tocar para falar"
        root.addView(orb, LinearLayout.LayoutParams(-1, dp(190)))
        statusLine = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Ui.MUTED)
        }
        root.addView(statusLine)

        chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        scroll = ScrollView(this).apply { addView(chat) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        attachedChip = TextView(this).apply {
            text = "Imagem anexada à próxima mensagem · tocar para tirar"
            textSize = 13f
            setTextColor(Ui.ACCENT)
            setPadding(dp(16), dp(6), dp(16), dp(2))
            visibility = View.GONE
            setOnClickListener { takeAttached() }
        }
        root.addView(attachedChip)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(10))
        }
        input = field("Escreva ou toque no microfone").apply {
            background = rounded(Ui.CARD, dp(22).toFloat())
            setPadding(dp(16), dp(10), dp(16), dp(10))
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_SEND || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    sendTyped()
                    true
                } else {
                    false
                }
            }
        }
        bottom.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_enviar)
            background = rounded(Ui.CARD, dp(22).toFloat())
            contentDescription = "Enviar"
            setOnClickListener { sendTyped() }
        }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(6) })
        mic = ImageButton(this).apply {
            setImageResource(R.drawable.ic_microfone)
            background = rounded(Ui.ACCENT, dp(23).toFloat())
            contentDescription = "Falar"
            setOnClickListener { toggleListening() }
        }
        bottom.addView(mic, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(6) })
        root.addView(bottom)
        setContentView(root)
        showState(Status.State.IDLE)
    }

    private fun menu(anchor: View) {
        val pop = PopupMenu(this, anchor)
        val items = listOf(
            "Regras" to RulesActivity::class.java,
            "Logins" to LoginsActivity::class.java,
            "Internet e VPN" to NetActivity::class.java,
            "Memórias" to MemoriesActivity::class.java,
            "Habilidades" to SkillsActivity::class.java,
            "Conectores" to ConnectorsActivity::class.java,
            "Modelo de IA" to ModelActivity::class.java,
            "Claude (opcional)" to ClaudeActivity::class.java,
            "Voz" to VoiceActivity::class.java,
            "Privacidade" to PrivacyActivity::class.java,
            "Ajuda" to HelpActivity::class.java,
        )
        items.forEachIndexed { i, (title, _) -> pop.menu.add(0, i, i, title) }
        pop.setOnMenuItemClickListener { item ->
            startActivity(Intent(this, items[item.itemId].second))
            true
        }
        pop.show()
    }

    private val downloadWatcher: (DownloadState.Progress) -> Unit = { p ->
        main.post {
            updateModelChip()
            if (p.stage == "pronto" || p.error != null) refreshSetup()
        }
    }

    /**
     * First start: the AI and the voice install by themselves, no taps. On Wi-Fi
     * right away; on mobile data the setup card asks first (it is about 540 MB).
     */
    private fun autoSetup() {
        val s = app.settings
        if (s.autoSetupDone || com.openjarvis.jarvis.llm.Bundled.preparing || com.openjarvis.jarvis.llm.Bundled.pending(this)) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val net = cm.activeNetwork ?: return
        if (cm.isActiveNetworkMetered || cm.getNetworkCapabilities(net) == null) return
        val needModel = app.models.installed == null && app.brain.activeBrain() != "claude"
        val needVosk = !Files.voskReady(this)
        s.autoSetupDone = true
        if (!needModel && !needVosk) return
        if (android.os.Build.VERSION.SDK_INT >= 33 && !notificationsAllowed(this)) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 3)
        }
        if (needVosk) DownloadService.start(this, ModelCatalog.VOSK)
        if (needModel) DownloadService.start(this, ModelCatalog.recommended(ModelCatalog.totalRamGb(this)))
        toast("Instalando a IA e a voz sozinho. Pode usar o celular enquanto isso.")
    }

    private fun updateModelChip() {
        val vpn = com.openjarvis.jarvis.tools.Vpn.active(this)
        vpnChip.text = if (vpn) "VPN ●" else "VPN ○"
        vpnChip.setTextColor(if (vpn) Ui.OK else Ui.MUTED)
        val installed = app.models.installed
        val brain = app.brain.activeBrain()
        modelChip.text = when {
            brain == "claude" -> "Claude · " + ClaudeModels.of(app.settings.claudeModel).title
            com.openjarvis.jarvis.llm.Bundled.preparing -> "preparando a IA…"
            com.openjarvis.jarvis.llm.Bundled.problem != null && installed == null -> "IA com problema"
            DownloadState.busy && installed == null -> DownloadState.current.let { p ->
                "instalando a IA " + (if (p.total > 0) "${p.done * 100 / p.total}%" else "…")
            }
            brain == null || installed == null -> "sem IA"
            app.models.state == ModelManager.State.LOADING -> "carregando IA…"
            app.models.state == ModelManager.State.FAILED -> "IA com problema"
            else -> installed.title.substringBefore(" (") + " · offline"
        }
        val trouble = brain == null || (brain == "local" && app.models.state == ModelManager.State.FAILED)
        modelChip.setTextColor(if (trouble) Ui.WARN else Ui.MUTED)
    }

    /** The 3 steps to get started, shown until they are done. */
    private var crashCard: View? = null

    /** "O Jarvis fechou sozinho": why, what was done, and the details to copy. */
    private fun showCrashReport() {
        crashCard?.let { chat.removeView(it) }
        crashCard = null
        val r = com.openjarvis.jarvis.llm.Guard.report(this) ?: return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Ui.CARD, dp(14).toFloat(), dp(1), Ui.WARN)
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        card.label("O Jarvis fechou sozinho da última vez", 15f, Ui.WARN, bold = true)
        card.label(
            "Motivo: ${r.why}." + if (app.settings.safeMode) {
                "\nLiguei o modo seguro: a IA usa menos memória e o modo mais simples do processador. Fica um pouco mais lenta, mas não deve fechar."
            } else "",
            14f, Ui.TEXT,
        )
        card.label("Se fechar de novo, toque em Copiar detalhes e cole na conversa com o Claude.", 13f, Ui.MUTED)
        card.buttons(
            "Copiar detalhes" to { _: View ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Jarvis", r.details))
                toast("Detalhes copiados")
            },
            "OK" to { _: View ->
                com.openjarvis.jarvis.llm.Guard.dismiss(this)
                showCrashReport()
            },
        )
        chat.addView(card, 0, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        crashCard = card
    }

    private fun refreshSetup() {
        setupCard?.let { chat.removeView(it) }
        setupCard = null
        val brain = app.brain.activeBrain()
        val needModel = brain == null
        val needVosk = !Files.voskReady(this)
        val needWake = !app.settings.wakeEnabled
        if (!needModel && !needVosk && !needWake) return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Ui.CARD, dp(14).toFloat(), dp(1), Color.rgb(30, 70, 90))
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        card.label("Para começar (uma vez só, com Wi-Fi):", 15f, Ui.ACCENT, bold = true)
        if (DownloadState.busy) card.label("Instalando sozinho agora (${DownloadState.current.item?.title?.substringBefore(" (") ?: "IA"}). Não precisa fazer nada; o progresso aparece no alto.", 14f, Ui.OK)
        card.label(
            when (brain) {
                "claude" -> "✓ Cérebro: Claude"
                "local" -> "✓ Cérebro: IA do celular"
                else -> "1. Escolher o cérebro: a IA do celular (baixar, grátis) ou o Claude (chave da API)"
            },
            14f, if (needModel) Ui.TEXT else Ui.OK,
        )
        card.label((if (needVosk) "2. Baixar o reconhecimento de voz (32 MB)" else "✓ Reconhecimento de voz baixado"), 14f, if (needVosk) Ui.TEXT else Ui.OK)
        card.label((if (needWake) "3. Ligar \"Ei, Jarvis\" com o app fechado" else "✓ Ouvindo \"Ei, Jarvis\""), 14f, if (needWake) Ui.TEXT else Ui.OK)
        when {
            needModel -> card.buttons(
                "Usar o Claude" to { _: View -> startActivity(Intent(this, ClaudeActivity::class.java)) },
                "Baixar a IA do celular" to { _: View -> startActivity(Intent(this, ModelActivity::class.java)) },
            )
            needVosk -> card.button("Abrir Modelo de IA", primary = true) { startActivity(Intent(this, ModelActivity::class.java)) }
            else -> card.button("Abrir Voz", primary = true) { startActivity(Intent(this, VoiceActivity::class.java)) }
        }
        chat.addView(card, 0, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        setupCard = card
    }

    // ------------------------------------------------------------------ chat

    private fun bubble(text: String, mine: Boolean): TextView {
        val t = TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextColor(if (mine) Ui.BG else Ui.TEXT)
            setLineSpacing(0f, 1.12f)
            background = rounded(if (mine) Ui.ACCENT else Ui.CARD, dp(16).toFloat())
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnLongClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Jarvis", text))
                toast("Copiado")
                true
            }
        }
        val lp = LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = dp(6)
            gravity = if (mine) Gravity.END else Gravity.START
            if (mine) marginStart = dp(48) else marginEnd = dp(48)
        }
        chat.addView(t, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return t
    }

    private fun say(text: String, speak: Boolean = app.settings.speakInChat) {
        val shown = Text.displayable(text)
        runOnUiThread { bubble(shown, mine = false) }
        if (speak) {
            showStateLater(Status.State.SPEAKING)
            app.speaker.speak(text) { runOnUiThread { if (!busy) showState(Status.State.IDLE) } }
        }
    }

    private fun sendTyped() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        lastByVoice = false
        pendingAsk?.let {
            bubble(text, mine = true)
            it.complete(text)
            return
        }
        send(text, takeAttached())
    }

    /** The picture waiting for the next message, if any (it goes once). */
    private fun takeAttached(): Picture? {
        val p = attached
        attached = null
        attachedChip.visibility = View.GONE
        input.hint = "Escreva ou toque no microfone"
        return p
    }

    private fun send(text: String, picture: Picture? = null) {
        if (busy) {
            toast("Espere eu terminar a resposta anterior.")
            return
        }
        app.speaker.stop()
        bubble(text, mine = true)
        busy = true
        showState(Status.State.THINKING)
        worker.execute {
            val answer = try {
                app.brain.handle(text, conversation, picture)
            } catch (t: Throwable) {
                "Deu um erro aqui: ${t.message ?: t.javaClass.simpleName}."
            }
            busy = false
            if (answer.isNotBlank()) say(answer, speak = app.settings.speakInChat || lastByVoice)
            runOnUiThread {
                if (!app.speaker.speaking) showState(Status.State.IDLE)
                updateModelChip()
                // A question from Jarvis after a spoken request: listen for the answer.
                if (lastByVoice && answer.trim().endsWith("?")) waitSpeechThenListen()
            }
        }
    }

    private fun waitSpeechThenListen() {
        main.postDelayed({
            if (app.speaker.speaking) waitSpeechThenListen() else startListening()
        }, 250)
    }

    /** Questions from the brain, answered by tapping or by voice. */
    private val conversation = object : Conversation {
        override fun note(text: String) = say(text)

        override fun confirm(question: String): Boolean {
            val future = CompletableFuture<Boolean>()
            var buttons: List<Button> = emptyList()
            runOnUiThread {
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(Ui.CARD, dp(14).toFloat(), dp(2), Ui.WARN)
                    setPadding(dp(14), dp(10), dp(14), dp(12))
                }
                card.label(question, 16f, Ui.TEXT, bold = true)
                val row = card.buttons("Sim" to { _: View -> future.complete(true) }, "Não" to { _: View -> future.complete(false) })
                buttons = (0 until row.childCount).map { row.getChildAt(it) as Button }
                chat.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
            if (lastByVoice || app.settings.speakInChat) app.speaker.speakAndWait(question)
            if (lastByVoice && !future.isDone) {
                showStateLater(Status.State.LISTENING)
                val req = app.ears.listen(Ears.YES_NO, startTimeoutMs = 7000, maxMs = 7000)
                CompletableFuture.runAsync {
                    when (YesNo.parse(req.await())) {
                        YesNo.Answer.YES -> future.complete(true)
                        YesNo.Answer.NO -> future.complete(false)
                        YesNo.Answer.UNCLEAR -> Unit
                    }
                }
            }
            val ok = try {
                future.get(90, TimeUnit.SECONDS)
            } catch (e: Exception) {
                false
            }
            app.ears.cancel()
            runOnUiThread {
                buttons.forEach { it.isEnabled = false }
                bubble(if (ok) "Sim" else "Não", mine = true)
                showState(Status.State.THINKING)
            }
            return ok
        }

        override fun ask(question: String): String? {
            val future = CompletableFuture<String?>()
            pendingAsk = future
            say(question, speak = lastByVoice || app.settings.speakInChat)
            if (lastByVoice) {
                while (app.speaker.speaking) Thread.sleep(100)
                val req = app.ears.listen(startTimeoutMs = 7000)
                CompletableFuture.runAsync { req.await()?.let { s -> runOnUiThread { bubble(s, mine = true) }; future.complete(s) } }
            }
            return try {
                future.get(120, TimeUnit.SECONDS)
            } catch (e: Exception) {
                null
            } finally {
                pendingAsk = null
            }
        }
    }

    // ----------------------------------------------------------- microphone

    private fun toggleListening() {
        if (app.ears.listening) {
            app.ears.cancel()
            return
        }
        if (busy) {
            app.brain.stop()
            return
        }
        startListening()
    }

    private fun startListening() {
        if (!Files.voskReady(this)) {
            dialog(
                "Falta o reconhecimento de voz",
                "Para eu entender sua voz sem internet, baixe uma vez o modelo de voz em português (32 MB).",
                yes = "Abrir Modelo de IA",
            ) { startActivity(Intent(this, ModelActivity::class.java)) }
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        app.speaker.stop()
        app.ears.pauseWake(true)
        showState(Status.State.LISTENING)
        val req = app.ears.listen(onPartial = { p -> runOnUiThread { input.setText(p) } })
        pollLevel()
        worker.execute {
            val heard = req.await()
            app.ears.pauseWake(false)
            runOnUiThread {
                input.setText("")
                if (heard.isNullOrBlank()) {
                    showState(Status.State.IDLE)
                    app.ears.problem?.let { toast(it) }
                } else {
                    lastByVoice = true
                    pendingAsk?.let {
                        bubble(heard, mine = true)
                        it.complete(heard)
                    } ?: send(heard, takeAttached())
                }
            }
        }
    }

    private fun pollLevel() {
        main.postDelayed({
            orb.setLevel(app.ears.level)
            if (app.ears.listening) pollLevel() else orb.setLevel(0f)
        }, 50)
    }

    private fun showStateLater(s: Status.State) = runOnUiThread { showState(s) }

    private fun showState(s: Status.State) {
        orb.state = when (s) {
            Status.State.LISTENING -> OrbView.State.LISTENING
            Status.State.THINKING -> OrbView.State.THINKING
            Status.State.SPEAKING -> OrbView.State.SPEAKING
            else -> OrbView.State.IDLE
        }
        statusLine.text = when (s) {
            Status.State.LISTENING -> "Ouvindo… (toque para parar)"
            Status.State.THINKING -> "Pensando… (toque no orbe para parar)"
            Status.State.SPEAKING -> "Falando…"
            Status.State.PAUSED -> "Pausado"
            else -> if (JarvisService.running) "Diga \"Ei, Jarvis\" ou toque no orbe" else "Toque no orbe para falar"
        }
        mic.alpha = if (s == Status.State.LISTENING) 0.6f else 1f
    }

    // ----------------------------------------------------------- intents

    private fun handle(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(EXTRA_PERMISSION)?.let { requestPermissions(arrayOf(it), REQ_TOOL) }
        if (intent.getBooleanExtra(EXTRA_LISTEN, false) || intent.action == Intent.ACTION_ASSIST || intent.action == Intent.ACTION_VOICE_COMMAND) {
            listenWhenReady = true
        }
        intent.getStringExtra(EXTRA_RUN_SKILL)?.let { name ->
            worker.execute {
                val skill = app.skills.running().mapNotNull { app.brain.parse(it) }.firstOrNull { it.name == name }
                if (skill == null) say("A habilidade $name não está mais ativa.") else say(app.brain.runSkill(skill, conversation))
            }
        }
        if (intent.action == Intent.ACTION_SEND) {
            val type = intent.type ?: ""
            if (type.startsWith("text/")) {
                val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                if (shared.isNotEmpty()) offerShared(shared)
            } else if (type.startsWith("image/")) {
                val uri = sharedImage(intent)
                if (uri == null) say("Não consegui abrir a imagem.", speak = false) else receiveImage(uri)
            }
            intent.action = null
        }
    }

    private fun offerShared(text: String) {
        val clipped = Text.clip(text, 1500)
        bubble("Compartilhado comigo:\n«$clipped»", mine = true)
        chat.card {
            label("O que eu faço com isso?", 15f, Ui.ACCENT, bold = true)
            buttons(
                "Resumir" to { _: View -> send("Resuma em até duas frases esta mensagem: «$clipped»") },
                "Sugerir resposta" to { _: View -> send("Sugira uma resposta curta e educada para esta mensagem: «$clipped»") },
            )
            buttons(
                "Lembrar disto" to { _: View -> send("Guarde na memória o fato importante desta mensagem: «$clipped»") },
                "Outra coisa" to { _: View ->
                    input.setText("Sobre a mensagem «${Text.clip(clipped, 300)}»: ")
                    input.setSelection(input.text.length)
                },
            )
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun sharedImage(intent: Intent): Uri? {
        val extra = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
        return extra ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
    }

    /** A print or photo shared with Jarvis: only Claude can read it. */
    private fun receiveImage(uri: Uri) {
        if (app.brain.activeBrain() != "claude") {
            say(
                "Recebi a imagem, mas a IA do celular não lê imagens. Para eu ler prints e fotos, coloque a chave do Claude em Menu › Claude. " +
                    "Sem ele: na conversa, segure a mensagem, toque em Copiar e compartilhe o texto comigo (ou cole aqui).",
                speak = false,
            )
            return
        }
        // Read it now, while Android still lets this screen open it.
        Thread({
            val shrunk = runCatching { Images.load(contentResolver, uri) }.getOrNull()
            runOnUiThread {
                if (shrunk == null) say("Não consegui abrir essa imagem.", speak = false) else offerPicture(shrunk)
            }
        }, "jarvis-imagem").start()
    }

    private fun offerPicture(shrunk: Images.Shrunk) {
        val picture = shrunk.picture
        chat.addView(ImageView(this).apply {
            setImageBitmap(shrunk.thumb)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Imagem compartilhada"
        }, LinearLayout.LayoutParams(-2, dp(220)).apply {
            gravity = Gravity.END
            topMargin = dp(6)
        })
        chat.card {
            label("O que eu faço com a imagem?", 15f, Ui.ACCENT, bold = true)
            buttons(
                "Descrever" to { _: View -> send(DESCRIBE, picture) },
                "Resumir" to { _: View -> send(SUMMARIZE, picture) },
            )
            buttons(
                "Sugerir resposta" to { _: View -> send(REPLY, picture) },
                "Outra coisa" to { _: View ->
                    attached = picture
                    attachedChip.visibility = View.VISIBLE
                    input.hint = "Pergunte sobre a imagem"
                    input.requestFocus()
                },
            )
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        when (requestCode) {
            REQ_MIC -> if (granted) startListening() else say("Sem a permissão do microfone eu não consigo ouvir. Você ainda pode escrever.", speak = false)
            REQ_TOOL -> if (granted) say("Permissão dada. Pode pedir de novo.", speak = false)
            else say("Tudo bem, sem essa permissão. Dá para mudar depois em Configurações › Apps › Jarvis › Permissões.", speak = false)
        }
    }

    companion object {
        const val EXTRA_LISTEN = "ouvir"
        const val EXTRA_PERMISSION = "permissao"
        const val EXTRA_RUN_SKILL = "rodar_habilidade"
        private const val REQ_MIC = 1
        private const val REQ_TOOL = 2
        private const val DESCRIBE = "Descreva esta imagem em poucas frases."
        private const val SUMMARIZE = "Resuma em até duas frases o que esta imagem diz. Se for um print de conversa ou de texto, o conteúdo; se não, o que aparece nela."
        private const val REPLY = "Isto é um print de uma conversa. Sugira uma resposta curta e educada para a última mensagem da outra pessoa."

        fun notificationsAllowed(activity: Activity): Boolean =
            Build.VERSION.SDK_INT < 33 || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}
