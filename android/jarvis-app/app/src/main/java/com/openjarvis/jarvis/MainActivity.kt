package com.openjarvis.jarvis

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {

    private lateinit var orb: OrbView
    private lateinit var status: TextView
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var voice: Voice
    private lateinit var brain: Brain

    private val worker = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("jarvis", MODE_PRIVATE) }
    private var thinking = false
    private var keyDialog: AlertDialog? = null
    private var pendingConfirm: Confirmation? = null
    private var listenWhenReady = false
    private var attachment: Attachment? = null

    private val cyan = Color.rgb(34, 211, 238)

    // ------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        voice = Voice(
            this,
            onLevel = { orb.setLevel(it) },
            onPartial = { status.text = "“$it”" },
            onProblem = { addBubble(it, mine = false, note = true) },
        )
        val tools = PhoneTools(this) { permission -> runOnUiThread { requestPermissions(arrayOf(permission), REQ_ONE) } }
        brain = Brain({ ClaudeClient(key(), prefs.getString("modelo", null) ?: DEFAULT_MODEL) }, tools, ::confirmFromWorker)

        if (savedInstanceState == null) {
            addBubble("Olá! Toque na esfera e fale, ou escreva aqui embaixo. Experimente: “tenho mensagem nova?”", mine = false, note = true)
            askStartupPermissions()
            listenWhenReady = !receiveShared(intent) && (isVoiceLaunch(intent) || prefs.getBoolean("ouvir_ao_abrir", true))
        }
    }

    override fun onResume() {
        super.onResume()
        if (key().isEmpty()) {
            showKeyDialog()
        } else if (listenWhenReady) {
            listenWhenReady = false
            greetAndListen()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (receiveShared(intent)) return
        if (isVoiceLaunch(intent) && !thinking) startListening()
    }

    override fun onPause() {
        super.onPause()
        if (pendingConfirm == null) {
            voice.cancelListening()
            if (!thinking) setState(OrbView.State.IDLE)
        }
    }

    override fun onDestroy() {
        pendingConfirm?.finish(false)
        voice.release()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun isVoiceLaunch(i: Intent?) =
        i?.action == Intent.ACTION_ASSIST || i?.action == Intent.ACTION_VOICE_COMMAND

    // ------------------------------------------------------- shared content

    /** Share > Jarvis from any app: keep the text or print for the next question. */
    private fun receiveShared(i: Intent?): Boolean {
        if (i?.action != Intent.ACTION_SEND) return false
        val text = i.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            i.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (text == null && uri == null) return false
        // Consume the intent so a rotation or a return does not receive it twice.
        setIntent(Intent(Intent.ACTION_MAIN))
        status.text = "Recebendo…"
        Thread {
            val image = uri?.let { loadImage(it) }
            runOnUiThread { onShared(text, image, failedImage = uri != null && image == null) }
        }.start()
        return true
    }

    private fun onShared(text: String?, image: String?, failedImage: Boolean) {
        if (text == null && image == null) {
            addBubble("Não consegui abrir o que você compartilhou.", mine = false, note = true)
            setState(OrbView.State.IDLE)
            return
        }
        attachment = Attachment(text, image)
        val label = when {
            image != null && text != null -> "📎 Print e texto recebidos"
            image != null -> "📎 Print recebido"
            else -> "📎 " + text!!.take(280) + if (text.length > 280) "…" else ""
        }
        addBubble(label, mine = true)
        if (failedImage) addBubble("Não consegui abrir a imagem; fiquei só com o texto.", mine = false, note = true)
        addBubble("Recebi. O que você quer que eu faça com isso? Ex.: “resume”, “o que responder?”", mine = false, note = true)
        if (key().isEmpty()) return
        setState(OrbView.State.SPEAKING)
        voice.speak("Recebi. O que você quer que eu faça com isso?") {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startListening() else setState(OrbView.State.IDLE)
        }
    }

    /** Shared image -> JPEG of at most 1568 px on the long side, base64. */
    private fun loadImage(uri: Uri): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1568) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return@runCatching null
        val scale = minOf(1f, 1568f / maxOf(bitmap.width, bitmap.height))
        val sized = if (scale < 1f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        sized.compress(Bitmap.CompressFormat.JPEG, 85, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    // -------------------------------------------------------------------- UI

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(5, 7, 13), Color.rgb(8, 18, 36), Color.rgb(5, 7, 13)),
            )
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(8), dp(4))
        }
        top.addView(
            TextView(this).apply {
                text = "J.A.R.V.I.S."
                setTextColor(cyan)
                textSize = 20f
                letterSpacing = 0.25f
                typeface = Typeface.create("sans-serif-light", Typeface.BOLD)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val menu = TextView(this).apply {
            text = "⋮"
            textSize = 26f
            setTextColor(Color.rgb(203, 213, 225))
            gravity = Gravity.CENTER
            contentDescription = "Menu"
            setOnClickListener { showMenu(it) }
        }
        top.addView(menu, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(top)

        orb = OrbView(this).apply {
            contentDescription = "Falar com o Jarvis"
            isClickable = true
            setOnClickListener { onOrbTap() }
            setOnLongClickListener {
                newConversation()
                true
            }
        }
        root.addView(orb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250)))

        status = TextView(this).apply {
            text = "Toque para falar"
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 15f
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(dp(24), 0, dp(24), dp(8))
        }
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(12))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(chat)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(12))
        }
        input = EditText(this).apply {
            hint = "Escreva para o Jarvis…"
            setHintTextColor(Color.rgb(100, 116, 139))
            setTextColor(Color.WHITE)
            textSize = 16f
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.rgb(15, 23, 42))
                setStroke(dp(1), Color.argb(90, 34, 211, 238))
            }
            setOnEditorActionListener { _, action, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_SEND || enter) {
                    sendTyped()
                    true
                } else {
                    false
                }
            }
        }
        bar.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val send = ImageButton(this).apply {
            setImageResource(R.drawable.ic_enviar)
            contentDescription = "Enviar"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cyan)
            }
            setOnClickListener { sendTyped() }
        }
        bar.addView(send, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        root.addView(bar)

        // Edge to edge (always on from Android 15): keep content clear of bars and keyboard.
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        return root
    }

    private fun addBubble(text: String, mine: Boolean, note: Boolean = false) {
        val bubble = TextView(this).apply {
            this.text = text
            textSize = if (note) 14f else 16f
            setTextColor(
                when {
                    note -> Color.rgb(148, 163, 184)
                    mine -> Color.rgb(224, 247, 255)
                    else -> Color.rgb(229, 231, 235)
                },
            )
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.82).toInt()
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                when {
                    note -> setColor(Color.TRANSPARENT)
                    mine -> {
                        setColor(Color.argb(40, 34, 211, 238))
                        setStroke(dp(1), Color.argb(110, 34, 211, 238))
                    }
                    else -> setColor(Color.rgb(17, 24, 39))
                }
            }
        }
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = when {
                note -> Gravity.CENTER_HORIZONTAL
                mine -> Gravity.END
                else -> Gravity.START
            }
            topMargin = dp(8)
        }
        chat.addView(bubble, params)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun setState(state: OrbView.State) {
        orb.state = state
        status.text = when (state) {
            OrbView.State.IDLE -> "Toque para falar"
            OrbView.State.LISTENING -> "Ouvindo…"
            OrbView.State.THINKING -> "Pensando…"
            OrbView.State.SPEAKING -> "Falando… (toque para interromper)"
        }
    }

    // ------------------------------------------------------------ talking

    private fun greetAndListen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        setState(OrbView.State.SPEAKING)
        voice.speak("Pois não?") { startListening() }
    }

    private fun onOrbTap() {
        when {
            pendingConfirm != null -> return
            thinking -> status.text = "Ainda pensando… um instante."
            voice.isSpeaking -> {
                voice.stopSpeaking()
                startListening()
            }
            voice.isListening -> {
                voice.cancelListening()
                setState(OrbView.State.IDLE)
            }
            else -> startListening()
        }
    }

    private fun startListening() {
        if (key().isEmpty()) {
            showKeyDialog()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        voice.stopSpeaking()
        setState(OrbView.State.LISTENING)
        voice.listen { heard -> onHeard(heard) }
    }

    private fun onHeard(heard: String?) {
        if (heard == null) {
            setState(OrbView.State.IDLE)
            return
        }
        val text = Logic.stripWakeWord(heard)
        if (text.isEmpty()) {
            setState(OrbView.State.SPEAKING)
            voice.speak("Pois não?") { startListening() }
            return
        }
        if (Logic.isSleep(text)) {
            addBubble(text, mine = true)
            setState(OrbView.State.SPEAKING)
            voice.speak("Às ordens.") { setState(OrbView.State.IDLE) }
            return
        }
        submit(text, byVoice = true)
    }

    private fun sendTyped() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || thinking) return
        input.setText("")
        if (key().isEmpty()) {
            showKeyDialog()
            return
        }
        submit(text, byVoice = false)
    }

    private fun submit(text: String, byVoice: Boolean) {
        if (Logic.isNewConversation(text)) {
            newConversation()
            return
        }
        addBubble(text, mine = true)
        thinking = true
        voice.stopSpeaking()
        setState(OrbView.State.THINKING)
        val shared = attachment
        attachment = null
        worker.execute {
            val answer = try {
                brain.ask(text, shared)
            } catch (e: ClaudeError) {
                brain.reset()
                e.message ?: "Algo deu errado."
            } catch (e: Exception) {
                brain.reset()
                "Algo deu errado: ${e.message}"
            }
            runOnUiThread { showAnswer(answer, byVoice) }
        }
    }

    private fun showAnswer(answer: String, byVoice: Boolean) {
        thinking = false
        if (isDestroyed) return
        addBubble(Logic.displayable(answer), mine = false)
        if (!prefs.getBoolean("falar", true) && !byVoice) {
            setState(OrbView.State.IDLE)
            return
        }
        setState(OrbView.State.SPEAKING)
        voice.speak(Logic.speakable(answer)) {
            // Conversation mode: after answering a spoken request, listen for the follow-up.
            if (byVoice && prefs.getBoolean("continuar", true) && hasWindowFocus()) startListening() else setState(OrbView.State.IDLE)
        }
    }

    private fun newConversation() {
        voice.stopSpeaking()
        voice.cancelListening()
        attachment = null
        worker.execute { brain.reset() }
        chat.removeAllViews()
        addBubble("Nova conversa. Do que você precisa?", mine = false, note = true)
        setState(OrbView.State.IDLE)
    }

    // ---------------------------------------------------------- confirming

    /** A yes/no question asked by voice and on screen; the first answer wins. */
    private inner class Confirmation(val question: String) {
        val latch = CountDownLatch(1)
        @Volatile var answer = false
        var dialog: AlertDialog? = null
        private var done = false

        fun finish(ok: Boolean) {
            if (done) return
            done = true
            answer = ok
            pendingConfirm = null
            voice.cancelListening()
            voice.stopSpeaking()
            dialog?.dismiss()
            addBubble(if (ok) "✔ Autorizado" else "✖ Cancelado", mine = false, note = true)
            setState(OrbView.State.THINKING)
            latch.countDown()
        }
    }

    /** Called by the Brain on the worker thread; blocks until the user answers. */
    private fun confirmFromWorker(question: String): Boolean {
        val confirmation = Confirmation(question)
        runOnUiThread {
            if (isDestroyed) {
                confirmation.latch.countDown()
                return@runOnUiThread
            }
            pendingConfirm = confirmation
            confirmation.dialog = AlertDialog.Builder(this, R.style.Theme_Jarvis_Dialog)
                .setTitle("Confirmar")
                .setMessage(question)
                .setPositiveButton("Sim") { _, _ -> confirmation.finish(true) }
                .setNegativeButton("Não") { _, _ -> confirmation.finish(false) }
                .setOnCancelListener { confirmation.finish(false) }
                .show()
            setState(OrbView.State.SPEAKING)
            voice.speak("$question Diga sim ou não.") {
                if (pendingConfirm !== confirmation) return@speak
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return@speak
                setState(OrbView.State.LISTENING)
                voice.listen { heard ->
                    // Silence: leave the buttons on screen.
                    if (heard != null) confirmation.finish(Logic.isYes(heard)) else status.text = "Toque em Sim ou Não"
                }
            }
        }
        if (!confirmation.latch.await(2, TimeUnit.MINUTES)) {
            runOnUiThread { confirmation.finish(false) }
            return false
        }
        return confirmation.answer
    }

    // ----------------------------------------------------- settings & menu

    private fun key(): String = prefs.getString("chave", "") ?: ""

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Nova conversa")
        popup.menu.add(0, 2, 1, "Chave do Claude")
        popup.menu.add(0, 3, 2, "Mostrar uma mensagem ao Jarvis")
        popup.menu.add(0, 4, 3, "Permissões do celular")
        popup.menu.add(0, 5, 4, "Continuar ouvindo após responder").apply {
            isCheckable = true
            isChecked = prefs.getBoolean("continuar", true)
        }
        popup.menu.add(0, 6, 5, "Ouvir ao abrir o app").apply {
            isCheckable = true
            isChecked = prefs.getBoolean("ouvir_ao_abrir", true)
        }
        popup.menu.add(0, 7, 6, "Falar respostas escritas").apply {
            isCheckable = true
            isChecked = prefs.getBoolean("falar", true)
        }
        popup.menu.add(0, 8, 7, "Como usar")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> newConversation()
                2 -> showKeyDialog(force = true)
                3 -> showShareHelp()
                4 -> openAppSettings()
                5 -> toggle("continuar")
                6 -> toggle("ouvir_ao_abrir")
                7 -> toggle("falar")
                8 -> showHelp()
            }
            true
        }
        popup.show()
    }

    private fun toggle(name: String) {
        prefs.edit().putBoolean(name, !prefs.getBoolean(name, true)).apply()
    }

    private fun showKeyDialog(force: Boolean = false) {
        if (keyDialog?.isShowing == true) return
        val field = EditText(this).apply {
            hint = "sk-ant-…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(22), dp(8), dp(22), 0)
            addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val builder = AlertDialog.Builder(this, R.style.Theme_Jarvis_Dialog)
            .setTitle("Chave do Claude")
            .setMessage(
                "O Jarvis usa a sua chave da API do Claude. Toque em Criar chave, faça login, crie a chave, " +
                    "copie e cole aqui. Ela fica guardada só neste celular.",
            )
            .setView(box)
            .setPositiveButton("Salvar", null)
            .setNeutralButton("Criar chave") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.anthropic.com/settings/keys")))
            }
        if (force || key().isNotEmpty()) builder.setNegativeButton("Cancelar", null)
        val dialog = builder.create()
        dialog.setCancelable(key().isNotEmpty())
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = field.text.toString().replace(Regex("\\s+"), "")
                if (!value.startsWith("sk-ant-")) {
                    field.error = "A chave começa com sk-ant-"
                    return@setOnClickListener
                }
                prefs.edit().putString("chave", value).apply()
                dialog.dismiss()
                addBubble("Chave guardada. Pode falar comigo!", mine = false, note = true)
                listenWhenReady = false
                greetAndListen()
            }
        }
        keyDialog = dialog
        dialog.show()
    }

    private fun showShareHelp() {
        AlertDialog.Builder(this, R.style.Theme_Jarvis_Dialog)
            .setTitle("Mostrar uma mensagem ao Jarvis")
            .setMessage(
                """
                O Jarvis não lê suas mensagens sozinho: você escolhe o que mostrar.

                • Texto: segure a mensagem (WhatsApp, SMS, e-mail…), toque em Compartilhar e escolha Jarvis. Ou copie e cole na caixa de texto.
                • Print: tire um print da tela, toque em Compartilhar e escolha Jarvis.

                Depois diga o que quer: “resume”, “o que eu respondo?”, “isso é golpe?”.
                """.trimIndent(),
            )
            .setPositiveButton("Entendi", null)
            .show()
    }

    private fun openAppSettings() {
        askStartupPermissions()
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun askStartupPermissions() {
        val wanted = listOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), REQ_START)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (requestCode == REQ_MIC && micGranted) startListening()
        if (requestCode == REQ_START && micGranted && key().isNotEmpty() && !voice.isListening && !thinking) greetAndListen()
        if (!micGranted && Manifest.permission.RECORD_AUDIO in permissions) {
            addBubble("Sem o microfone eu só consigo conversar por escrito. Para liberar: ⋮ > Permissões do celular.", mine = false, note = true)
        }
    }

    private fun showHelp() {
        AlertDialog.Builder(this, R.style.Theme_Jarvis_Dialog)
            .setTitle("Como usar")
            .setMessage(
                """
                • Toque na esfera e fale. Toque de novo para interromper.
                • Segure a esfera para começar uma conversa nova.
                • Depois de responder, ele já escuta a continuação. Diga “obrigado” para encerrar.
                • Antes de ligar ou postar, ele pergunta. Responda “sim” ou toque no botão.
                • Para ele ler uma mensagem ou um print: Compartilhar > Jarvis.

                Exemplos:
                (depois de compartilhar uma mensagem) “O que eu respondo?”
                “Manda um WhatsApp pra minha mãe dizendo que chego às sete.”
                “Liga pro João.”
                “O que tenho na agenda hoje?”
                “Posta no X: bom dia, pessoal!”
                “Me acorda às seis e meia.”
                “Liga a lanterna.”
                “Como chego no shopping?”
                “Qual a previsão do tempo amanhã?”
                """.trimIndent(),
            )
            .setPositiveButton("Entendi", null)
            .show()
    }

    companion object {
        private const val REQ_START = 1
        private const val REQ_ONE = 2
        private const val REQ_MIC = 3
    }
}
