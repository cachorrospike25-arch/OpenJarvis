package com.openjarvis.jarvis.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.core.BrainMode
import com.openjarvis.jarvis.core.ClaudeModels
import java.util.concurrent.Executors

/** Claude as Jarvis's brain: the API key, who answers, the model, web search, and what leaves the phone. */
class ClaudeActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var keyStatus: TextView
    private lateinit var keyField: EditText
    private lateinit var checkResult: TextView
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "jarvis-chave") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        val page = page("Claude")
        page.label(
            "Com o Claude, da Anthropic, eu fico bem mais esperto: entendo pedidos difíceis, leio prints e fotos que você me mostra " +
                "e pesquiso na web. Sua voz continua sendo ouvida e transcrita aqui no celular.",
            14f, Ui.MUTED,
        )

        page.heading("1. Sua chave da API")
        page.label(
            "A chave é criada no site da Anthropic, com um cartão: você paga só o que usar, direto para a Anthropic. " +
                "A assinatura do app Claude (Pro ou Max) não vale aqui: a API é cobrada à parte.",
            14f, Ui.MUTED,
        )
        keyStatus = page.label("", 15f, bold = true)
        keyField = field("Cole aqui a chave (sk-ant-…)", secret = true)
        page.addView(keyField, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        page.buttons("Colar" to { _: View -> paste() }, "Salvar" to { _: View -> save() }, "Testar" to { _: View -> test() })
        checkResult = page.label("", 13f, Ui.MUTED)
        page.button("Criar uma chave no site da Anthropic") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEYS_URL))) }
                .onFailure { toast("Abra no navegador: $KEYS_URL") }
        }
        page.label(
            "No site: entre (ou crie a conta), adicione créditos em Billing, crie a chave, toque em Copiar e volte aqui. " +
                "Ela fica guardada criptografada no cofre do Android e não aparece mais no app depois de salva.",
            12f, Ui.MUTED,
        )
        page.button("Apagar a chave", danger = true) { erase() }

        page.heading("2. Quem responde")
        page.choices(
            listOf(
                Triple(BrainMode.AUTO.id, "Automático (recomendado)", "O Claude quando houver internet; sem internet, a IA do celular, se estiver baixada."),
                Triple(BrainMode.CLAUDE.id, "Sempre o Claude", "Nunca usa a IA do celular. Sem internet, eu aviso."),
                Triple(BrainMode.LOCAL.id, "Só no celular", "Nada vai para a internet. Grátis e offline, mas menos esperto e sem ler imagens."),
            ),
            selected = BrainMode.of(app.settings.brainMode).id,
        ) { id ->
            app.settings.brainMode = id
            app.preloadLocalModel()
        }

        page.heading("3. Modelo do Claude")
        page.choices(
            ClaudeModels.ALL.map { Triple(it.id, it.title, it.detail) },
            selected = ClaudeModels.of(app.settings.claudeModel).id,
        ) { id -> app.settings.claudeModel = id }
        page.label(
            "Preços da Anthropic em dólar por milhão de tokens (entrada / saída); uma pergunta comum usa alguns milhares. " +
                "Eu peço respostas curtas e reaproveito o começo da conversa (cache) para gastar menos. " +
                "No site da Anthropic dá para pôr um limite de gasto por mês.",
            12f, Ui.MUTED,
        )

        page.heading("4. Pesquisa na web")
        page.toggle("Pesquisar na web (notícias, clima, preços)", app.settings.webSearch) { app.settings.webSearch = it }
        page.label("Cada pesquisa custa US\$ 0,01 (US\$ 10 a cada mil), além dos tokens. Faço no máximo 3 por pedido.", 12f, Ui.MUTED)

        page.heading("O que vai para a Anthropic")
        page.label(
            "Quando o Claude responde, vão para a Anthropic (api.anthropic.com): o texto do seu pedido (já transcrito aqui), " +
                "suas memórias, o resultado das ferramentas que ele usar (por exemplo, o contato ou o evento da agenda que ele consultou) " +
                "e as imagens que você me mostrar. O áudio da sua voz nunca vai. " +
                "A Anthropic não usa o que passa pela API para treinar modelos (veja os termos no site dela). " +
                "Ações no celular e nos conectores continuam pedindo sua confirmação. No modo \"Só no celular\", nada disso sai.",
            13f,
        )
        refreshKey()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun refreshKey() {
        val k = app.claudeKey()
        keyStatus.text = if (k == null) "Nenhuma chave salva." else "✓ Chave salva (termina em …${k.takeLast(4)})"
        keyStatus.setTextColor(if (k == null) Ui.WARN else Ui.OK)
    }

    private fun typedKey(): String = keyField.text.toString().replace(Regex("\\s"), "")

    private fun paste() {
        val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this).toString() else ""
        if (text.isBlank()) toast("Não há nada copiado. Copie a chave no site e toque em Colar.")
        else keyField.setText(text.trim())
    }

    private fun save() {
        val key = typedKey()
        if (key.isEmpty()) {
            toast("Cole a chave primeiro.")
            return
        }
        val store = {
            app.setClaudeKey(key)
            keyField.setText("")
            refreshKey()
            toast("Chave salva.")
            test(key)
        }
        if (key.startsWith("sk-ant-")) store()
        else dialog("Isso é uma chave do Claude?", "As chaves da API do Claude começam com sk-ant-. Salvar mesmo assim?", yes = "Salvar") { store() }
    }

    private fun test(key: String? = typedKey().ifEmpty { null } ?: app.claudeKey()) {
        if (key == null) {
            checkResult.setTextColor(Ui.WARN)
            checkResult.text = "Não há chave para testar."
            return
        }
        val model = ClaudeModels.of(app.settings.claudeModel)
        checkResult.setTextColor(Ui.MUTED)
        checkResult.text = "Testando…"
        worker.execute {
            val why = app.claude.check(key, model.id)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                checkResult.setTextColor(if (why == null) Ui.OK else Ui.WARN)
                checkResult.text = why
                    ?: "✓ A chave funciona com o ${model.title}. O teste não gasta nada; se faltar crédito na conta, eu aviso na primeira pergunta."
            }
        }
    }

    private fun erase() {
        if (app.claudeKey() == null) {
            toast("Não há chave salva.")
            return
        }
        dialog("Apagar a chave?", "Eu paro de usar o Claude até você colocar uma chave de novo. A chave continua valendo no site da Anthropic: para cancelar de vez, apague por lá.", yes = "Apagar") {
            app.setClaudeKey(null)
            refreshKey()
            checkResult.text = ""
            toast("Chave apagada do celular.")
        }
    }

    /** Radio buttons with a bold title and a muted line under it. */
    private fun LinearLayout.choices(options: List<Triple<String, String, String>>, selected: String, onPick: (String) -> Unit) {
        val group = RadioGroup(context)
        val ids = mutableMapOf<Int, String>()
        for ((id, title, detail) in options) {
            val text = SpannableStringBuilder(title).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val start = length
                append("\n").append(detail)
                setSpan(ForegroundColorSpan(Ui.MUTED), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.85f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val button = RadioButton(context).apply {
                this.id = View.generateViewId()
                this.text = text
                textSize = 15f
                setTextColor(Ui.TEXT)
                buttonTintList = ColorStateList.valueOf(Ui.ACCENT)
                setPadding(dp(6), dp(8), 0, dp(8))
                isChecked = id == selected
            }
            ids[button.id] = id
            group.addView(button, RadioGroup.LayoutParams(-1, -2))
        }
        group.setOnCheckedChangeListener { _, checked -> ids[checked]?.let(onPick) }
        addView(group, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    }

    companion object {
        const val KEYS_URL = "https://platform.claude.com/keys/api-keys"
    }
}
