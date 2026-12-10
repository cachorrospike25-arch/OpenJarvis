package com.openjarvis.jarvis.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.core.ConnectorConfig
import com.openjarvis.jarvis.core.Permission
import com.openjarvis.jarvis.core.Rest
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/** Services the user connects on purpose: MCP servers and simple REST APIs. */
class ConnectorsActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        val page = page("Conectores")
        page.label(
            "Conecte serviços para eu administrar por você: um servidor MCP (o padrão de conectores de IA) ou qualquer API REST. " +
                "O token fica criptografado no cofre do Android. Toda ação que muda algo me faz perguntar antes, mostrando exatamente o que vou fazer.",
            14f, Ui.MUTED,
        )
        page.buttons(
            "+ Servidor MCP" to { addMcp() },
            "+ API REST" to { editRest(null) },
        )
        page.button("Registro de atividades") { showLog() }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list)
        page.label(
            "Login com OAuth (\"Entrar com Google\" etc.) ainda não está nesta versão: use serviços que aceitam um token ou chave de API. " +
                "Os conectores são a única parte que usa a internet, e só para o endereço que você colocou.",
            13f, Ui.MUTED, top = 18,
        )
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val all = app.connectors.list()
        if (all.isEmpty()) list.label("Nenhum conector ainda.", 15f, top = 14)
        for (c in all) {
            list.card {
                label(c.name, 17f, if (c.enabled) Ui.ACCENT else Ui.MUTED, bold = true)
                val host = runCatching { URI(c.url).host }.getOrNull() ?: c.url
                label("${if (c.type == ConnectorConfig.MCP) "MCP" else "REST"} · $host", 13f, Ui.MUTED)
                val visible = c.tools.count { it.on }
                label("Permissão: ${c.permission.label} · $visible de ${c.tools.size} ferramentas visíveis", 14f)
                if (c.url.startsWith("http://")) label("Atenção: endereço sem https; o token viaja sem criptografia. Use só na rede da sua casa.", 13f, Ui.WARN)
                toggle("Ligado", c.enabled) { on ->
                    app.connectors.save(c.copy(enabled = on))
                    refresh()
                }
                buttons(
                    "Permissão" to { choosePermission(c.permission) { p -> app.connectors.save(c.copy(permission = p)); refresh() } },
                    "Ferramentas" to { chooseTools(c) },
                )
                buttons(
                    (if (c.type == ConnectorConfig.MCP) "Atualizar" else "Editar") to {
                        if (c.type == ConnectorConfig.MCP) rediscover(c) else editRest(c)
                    },
                    "Apagar" to {
                        dialog("Apagar ${c.name}?", "O token é apagado deste celular.", yes = "Apagar") {
                            app.connectors.delete(c.id)
                            refresh()
                        }
                    },
                )
            }
        }
    }

    private fun choosePermission(current: Permission, then: (Permission) -> Unit) {
        val options = Permission.values()
        val labels = arrayOf(
            "Só ler: posso consultar, nunca mudar nada",
            "Ler e agir: posso mudar coisas, sempre perguntando antes",
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("O que eu posso fazer neste conector?")
            .setSingleChoiceItems(labels, options.indexOf(current)) { d, i ->
                then(options[i])
                d.dismiss()
            }
            .show()
    }

    private fun chooseTools(c: ConnectorConfig) {
        if (c.tools.isEmpty()) {
            toast("Este conector não tem ferramentas. Toque em Atualizar.")
            return
        }
        val checked = c.tools.map { it.on }.toBooleanArray()
        val names = c.tools.map { (if (it.readOnly) "[ler] " else "[agir] ") + it.name + " — " + it.description.take(80) }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Quais eu posso usar? (menos = respostas mais rápidas)")
            .setMultiChoiceItems(names, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Salvar") { _, _ ->
                app.connectors.save(c.copy(tools = c.tools.mapIndexed { i, t -> t.copy(on = checked[i]) }))
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun addMcp() {
        val name = field("Nome (ex.: Minha casa)")
        val url = field("Endereço do servidor (https://...)")
        val token = field("Token (se o serviço pedir)", secret = true)
        form(
            "Servidor MCP", listOf(name, url, token),
            note = "Cole o endereço \"Streamable HTTP\" do servidor. O token pode ser só a chave, \"Bearer chave\" ou \"Nome-Do-Cabeçalho: chave\".",
            ok = "Conectar",
        ) { v ->
            val address = v[1].trim()
            if (!address.startsWith("https://") && !address.startsWith("http://")) {
                toast("O endereço precisa começar com https://")
                return@form
            }
            choosePermission(Permission.READ_ONLY) { perm ->
                connect(UUID.randomUUID().toString(), v[0].trim(), address, v[2].trim(), perm)
            }
        }
    }

    private fun connect(id: String, name: String, url: String, token: String, perm: Permission, enabled: Boolean = true) {
        toast("Conectando…")
        thread {
            val result = runCatching { app.connectors.discover(url, token) }
            runOnUiThread {
                result.onSuccess { (serverName, tools) ->
                    val cfg = ConnectorConfig(id, name.ifBlank { serverName }, ConnectorConfig.MCP, url, token, perm, enabled, tools)
                    app.connectors.save(cfg)
                    refresh()
                    dialog(
                        "Conectado: ${cfg.name}",
                        "Encontrei ${tools.size} ferramentas (${tools.count { it.readOnly }} só leem). " +
                            (if (tools.size > tools.count { it.on }) "Deixei as primeiras ${tools.count { it.on }} visíveis; escolha em Ferramentas." else ""),
                        no = null,
                    )
                }.onFailure { e ->
                    dialog("Não consegui conectar", e.message ?: e.javaClass.simpleName, no = null)
                }
            }
        }
    }

    private fun rediscover(c: ConnectorConfig) {
        thread {
            val result = runCatching { app.connectors.discover(c.url, c.token) }
            runOnUiThread {
                result.onSuccess { (_, tools) ->
                    val wasOn = c.tools.associate { it.name to it.on }
                    app.connectors.save(c.copy(tools = tools.map { t -> t.copy(on = wasOn[t.name] ?: false) }))
                    toast("Atualizado: ${tools.size} ferramentas.")
                    refresh()
                }.onFailure { e -> dialog("Não consegui atualizar", e.message ?: "", no = null) }
            }
        }
    }

    private fun editRest(c: ConnectorConfig?) {
        val name = field("Nome (ex.: Casa inteligente)", c?.name ?: "")
        val url = field("Endereço base (https://...)", c?.url ?: "")
        val token = field("Token (opcional)", c?.token ?: "", secret = true)
        val actions = field(
            "Ações, uma por linha", c?.let { Rest.toText(it.tools) } ?: "", multiline = true,
        )
        form(
            "API REST", listOf(name, url, token, actions),
            note = "Uma ação por linha:  MÉTODO /caminho [corpo JSON] | descrição\n" +
                "Ex.: GET /api/states/sensor.sala | temperatura da sala\n" +
                "POST /api/services/light/turn_on {\"entity_id\": \"light.{comodo}\"} | acender a luz\n" +
                "{nome} vira um campo que eu preencho. GET só lê; os outros agem (e pedem confirmação).",
        ) { v ->
            val (tools, errors) = Rest.parseActions(v[3])
            if (errors.isNotEmpty() || tools.isEmpty() || !v[1].trim().startsWith("http")) {
                dialog("Confira", (errors + listOfNotNull(if (tools.isEmpty()) "nenhuma ação válida" else null, if (!v[1].trim().startsWith("http")) "o endereço precisa começar com https://" else null)).joinToString("\n"), no = null)
                return@form
            }
            val save = { perm: Permission ->
                app.connectors.save(
                    ConnectorConfig(
                        c?.id ?: UUID.randomUUID().toString(), v[0].trim().ifBlank { "API" }, ConnectorConfig.REST,
                        v[1].trim(), v[2].trim(), perm, c?.enabled ?: true, tools.map { t -> t.copy(on = c?.tools?.firstOrNull { it.name == t.name }?.on ?: true) },
                    ),
                )
                refresh()
            }
            if (c == null) choosePermission(Permission.READ_ONLY, save) else save(c.permission)
        }
    }

    private fun showLog() {
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.forLanguageTag("pt-BR"))
        val entries = app.db.logEntries()
        val text = if (entries.isEmpty()) "Nada registrado ainda." else entries.joinToString("\n\n") {
            "${fmt.format(Date(it.time))} · ${it.source}\n${it.detail} → ${it.result}"
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Registro de atividades")
            .setMessage(text)
            .setPositiveButton("Fechar", null)
            .setNegativeButton("Apagar registro") { _, _ -> app.db.clearLog() }
            .show()
    }
}
