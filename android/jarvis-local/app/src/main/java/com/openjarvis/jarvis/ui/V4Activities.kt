package com.openjarvis.jarvis.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.core.Login
import com.openjarvis.jarvis.core.Prompt
import com.openjarvis.jarvis.tools.LoginHelper
import com.openjarvis.jarvis.tools.Vpn
import kotlin.concurrent.thread

/** Menu › Regras: the user rewrites how Jarvis answers. */
class RulesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = JarvisApp.of(this)
        val page = page("Regras do Jarvis")
        page.label(
            "Este é o jeito do Jarvis responder. Reescreva como quiser: nome, tom, tamanho das respostas, gírias, assuntos. " +
                "Vale para a IA do celular e para o Claude. A parte técnica (como ele usa as ferramentas) entra sozinha.",
            14f, Ui.MUTED,
        )
        val box = field("", app.settings.rules ?: Prompt.DEFAULT_RULES, multiline = true).apply {
            minLines = 12
            background = rounded(Ui.CARD, dp(12).toFloat())
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        page.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        page.button("Salvar", primary = true) {
            val t = box.text.toString().trim()
            app.settings.rules = if (t.isEmpty() || t == Prompt.DEFAULT_RULES) null else t
            thread(name = "jarvis-regras") { app.rulesChanged() }
            toast("Regras salvas. A próxima resposta já segue elas.")
            finish()
        }
        page.button("Voltar às regras padrão") {
            dialog("Voltar às regras padrão?", "O texto que você escreveu será trocado pelo original.", yes = "Voltar") {
                box.setText(Prompt.DEFAULT_RULES)
            }
        }
    }
}

/** Menu › Logins: the user's logins, encrypted, behind the phone's own lock. */
class LoginsActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var list: LinearLayout
    private var unlocked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots and no preview in "recent apps": passwords show here.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        app = JarvisApp.of(this)
        unlocked = savedInstanceState?.getBoolean("aberto") == true
        val page = page("Logins")
        page.label(
            "Guarde aqui o usuário e a senha dos apps que você quiser. Depois diga \"entra no Instagram com meu login\": " +
                "eu abro o app e deixo uma notificação com Copiar usuário e Copiar senha. " +
                "Tudo fica só neste celular, criptografado, e a IA nunca vê as senhas.",
            14f, Ui.MUTED,
        )
        page.button("Guardar um login", primary = true) { edit(null) }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list)
        if (!unlocked) askUnlock() else refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("aberto", unlocked)
    }

    private fun askUnlock() {
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isDeviceSecure) {
            unlocked = true
            list.label("Atenção: este celular não tem senha de bloqueio de tela. Quem pegar o celular desbloqueado vê estes logins.", 14f, Ui.WARN).tag = "aviso"
            refresh()
            return
        }
        @Suppress("DEPRECATION")
        val i = km.createConfirmDeviceCredentialIntent("Logins do Jarvis", "Confirme que é você")
        if (i == null) {
            unlocked = true
            refresh()
        } else {
            startActivityForResult(i, UNLOCK)
        }
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != UNLOCK) return
        if (resultCode == RESULT_OK) {
            unlocked = true
            refresh()
        } else {
            finish()
        }
    }

    private fun refresh() {
        if (!unlocked) return
        val keep = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.tag == "aviso" }
        list.removeAllViews()
        keep.forEach { list.addView(it) }
        val items = app.db.logins.list()
        if (items.isEmpty()) {
            list.label("Nenhum login guardado ainda.", 15f)
            return
        }
        for (l in items) {
            list.card {
                label(l.app, 17f, bold = true)
                label("Usuário: ${l.user}", 14f, Ui.MUTED)
                val pass = label("Senha: ••••••••", 14f, Ui.MUTED)
                buttons(
                    "Mostrar senha" to { v: View ->
                        val showing = pass.text.toString() != "Senha: ••••••••"
                        pass.text = if (showing) "Senha: ••••••••" else "Senha: ${l.password}"
                        (v as TextView).text = if (showing) "Mostrar senha" else "Esconder"
                    },
                    "Copiar usuário" to { _: View -> LoginHelper.copy(this@LoginsActivity, l.user, "Usuário do Jarvis"); toast("Usuário copiado") },
                    "Copiar senha" to { _: View -> LoginHelper.copy(this@LoginsActivity, l.password, "Senha do Jarvis"); toast("Senha copiada (some em 1 minuto)") },
                )
                buttons(
                    "Abrir o app" to { _: View ->
                        LoginHelper.notify(this@LoginsActivity, l)
                        LoginHelper.launchIntent(this@LoginsActivity, l)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            ?: toast("Não achei o app ${l.app} instalado.")
                    },
                    "Editar" to { _: View -> edit(l) },
                    "Apagar" to { _: View ->
                        dialog("Apagar o login de ${l.app}?", "Não dá para desfazer.", yes = "Apagar") {
                            app.db.logins.delete(l.id)
                            refresh()
                        }
                    },
                )
            }
        }
    }

    private fun edit(old: Login?) {
        if (!unlocked) return askUnlock()
        val name = field("App ou site (ex.: Instagram)", old?.app ?: "")
        val user = field("Usuário, e-mail ou telefone", old?.user ?: "").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val pass = field("Senha", old?.password ?: "", secret = true)
        var pkg: String? = old?.pkg
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(name)
        box.button("Escolher entre os apps instalados") { pickApp { label, p -> name.setText(label); pkg = p } }
        box.addView(user)
        box.addView(pass)
        box.label("Para um site, escreva o endereço começando com https:// no lugar do nome.", 12f, Ui.MUTED)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (old == null) "Guardar login" else "Editar login")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Salvar") { _, _ ->
                val n = name.text.toString().trim()
                if (n.isEmpty() || pass.text.isEmpty()) {
                    toast("Falta o nome do app ou a senha.")
                    return@setPositiveButton
                }
                if (old != null && n != old.app && pkg == old.pkg) pkg = null
                app.db.logins.save(Login(old?.id ?: 0, n, pkg, user.text.toString().trim(), pass.text.toString()))
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun pickApp(onPick: (String, String) -> Unit) {
        val pm = packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Qual app?")
            .setItems(apps.map { it.first }.toTypedArray()) { _, i -> onPick(apps[i].first, apps[i].second) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    companion object {
        private const val UNLOCK = 41
    }
}

/** Menu › Internet e VPN. */
class NetActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var status: TextView
    private lateinit var chosen: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        val page = page("Internet e VPN")

        page.heading("Internet")
        page.label(
            "Com a internet ligada, o Jarvis pesquisa (\"pesquisa quem ganhou o jogo ontem\"), lê sites e vê a previsão do tempo. " +
                "Sem conta e sem chave: as pesquisas vão para o DuckDuckGo (ou a Wikipédia) e o tempo para o Open-Meteo.",
            14f, Ui.MUTED,
        )
        page.toggle("Deixar o Jarvis usar a internet", app.settings.webSearch) { app.settings.webSearch = it }

        page.heading("VPN")
        status = page.label("", 16f, bold = true)
        page.label(
            "O Android não deixa um app ligar a VPN de outro. Então o Jarvis vê se ela está ligada e abre o seu app de VPN " +
                "quando você diz \"liga a VPN\". Com a VPN ligada, tudo o que o Jarvis faz na internet passa por ela.",
            14f, Ui.MUTED,
        )
        chosen = page.label("", 14f)
        page.button("Escolher o app de VPN") { pickVpn() }
        page.button("Abrir a VPN agora", primary = true) {
            val i = app.settings.vpnApp?.let { packageManager.getLaunchIntentForPackage(it) } ?: Intent(Settings.ACTION_VPN_SETTINGS)
            startActivity(i)
        }
        page.heading("VPN sempre ligada")
        page.label(
            "Para a VPN ligar sozinha sempre que o celular conectar: Configurações do Android › Rede e internet › VPN › " +
                "engrenagem do seu app de VPN › ligue \"VPN sempre ativa\" (e, se quiser, \"Bloquear conexões sem VPN\").",
            14f, Ui.MUTED,
        )
        page.button("Abrir as configurações de VPN do Android") { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
        page.heading("Não tem VPN?")
        page.label("Duas gratuitas e confiáveis: Proton VPN (sem limite de dados) e 1.1.1.1 da Cloudflare (WARP).", 14f, Ui.MUTED)
        page.buttons(
            "Proton VPN" to { _: View -> store("ch.protonvpn.android") },
            "1.1.1.1 (WARP)" to { _: View -> store("com.cloudflare.onedotonedotonedotone") },
        )
    }

    override fun onResume() {
        super.onResume()
        val on = Vpn.active(this)
        status.text = if (on) "● VPN ligada" else "○ VPN desligada"
        status.setTextColor(if (on) Ui.OK else Ui.WARN)
        chosen.text = "App de VPN: " + (Vpn.appName(this, app.settings.vpnApp) ?: "nenhum escolhido (abro as configurações do Android)")
    }

    private fun store(pkg: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))) }
            .onFailure { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))) }
    }

    private fun pickVpn() {
        val pm = packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != packageName }
            .distinctBy { it.second }
            // VPN apps first.
            .sortedWith(compareBy({ !Regex("vpn|warp|1\\.1\\.1\\.1|proton|nord|surfshark|express|wireguard|openvpn", RegexOption.IGNORE_CASE).containsMatchIn(it.first + " " + it.second) }, { it.first.lowercase() }))
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Qual é o seu app de VPN?")
            .setItems(apps.map { it.first }.toTypedArray()) { _, i ->
                app.settings.vpnApp = apps[i].second
                onResume()
            }
            .setNeutralButton("Nenhum") { _, _ ->
                app.settings.vpnApp = null
                onResume()
            }
            .show()
    }
}
