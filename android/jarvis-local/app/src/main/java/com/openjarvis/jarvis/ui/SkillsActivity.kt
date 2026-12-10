package com.openjarvis.jarvis.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.core.SkillStatus
import com.openjarvis.jarvis.core.Skills
import com.openjarvis.jarvis.service.SkillScheduler
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Skills: approve, pause, see history, undo, edit and delete. */
class SkillsActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var list: LinearLayout
    private val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.forLanguageTag("pt-BR"))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        val page = page("Habilidades")
        page.label(
            "Habilidades são receitas: um gatilho (uma frase, um horário ou um evento) e passos com as ferramentas que eu já tenho. " +
                "Elas não instalam nem rodam código novo. Só funcionam depois que você toca em Aprovar, e ações que mudam algo sempre pedem confirmação.",
            14f, Ui.MUTED,
        )
        page.label("Peça por voz: \"Jarvis, todo dia às 7 me diga a agenda\" ou \"quando eu disser modo cinema, abaixa o volume\".", 14f, Ui.TEXT)
        page.button("Nova habilidade", primary = true) { newSkill() }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun changed() {
        SkillScheduler.reschedule(this)
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val book = app.skills
        val pending = book.pending()
        if (pending.isNotEmpty()) list.heading("Esperando sua aprovação")
        for (v in pending) {
            val checked = Skills.check(v.json, app.registry, app.gate)
            list.card {
                val name = runCatching { JSONObject(v.json).optString("nome") }.getOrDefault("?")
                label(name + if (v.version > 1) " (mudança, versão ${v.version})" else "", 17f, Ui.WARN, bold = true)
                val skill = checked.skill
                if (skill != null) {
                    label(Skills.explain(skill, app.registry), 14f)
                    buttons(
                        "Aprovar" to {
                            book.approve(v.skillId, v.version)
                            toast("Aprovada: ${skill.name}")
                            changed()
                        },
                        "Recusar" to {
                            book.reject(v.skillId, v.version)
                            changed()
                        },
                    )
                } else {
                    label("Esta receita tem problemas e não pode ser aprovada:\n• " + checked.errors.joinToString("\n• "), 14f, Ui.DANGER)
                    buttons("Recusar" to {
                        book.reject(v.skillId, v.version)
                        changed()
                    })
                }
            }
        }

        val ids = book.skillIds()
        val active = ids.mapNotNull { book.active(it) }
        list.heading(if (active.isEmpty()) "Nenhuma habilidade ativa" else "Ativas")
        for (v in active) {
            val skill = app.brain.parse(v)
            val paused = book.isPaused(v.skillId)
            list.card {
                label((skill?.name ?: "Habilidade") + if (paused) " (pausada)" else "", 17f, if (paused) Ui.MUTED else Ui.ACCENT, bold = true)
                if (skill != null) label(Skills.explain(skill, app.registry), 14f)
                else label("Uma ferramenta usada aqui não existe mais (um conector foi removido?). Ela não vai rodar.", 14f, Ui.DANGER)
                buttons(
                    (if (paused) "Retomar" else "Pausar") to {
                        book.setPaused(v.skillId, !paused)
                        changed()
                    },
                    "Histórico" to { history(v.skillId) },
                )
                buttons(
                    "Editar" to { edit(v.skillId, v.json) },
                    "Apagar" to {
                        dialog("Apagar \"${skill?.name}\"?", "Apaga também o histórico.", yes = "Apagar") {
                            book.delete(v.skillId)
                            changed()
                        }
                    },
                )
            }
        }

        val inactive = ids.filter { id -> book.active(id) == null && book.pending().none { it.skillId == id } }
        if (inactive.isNotEmpty()) list.heading("Desativadas")
        for (id in inactive) {
            val last = book.history(id).firstOrNull() ?: continue
            val name = runCatching { JSONObject(last.json).optString("nome") }.getOrDefault("?")
            list.card {
                label("$name (${last.status.label})", 15f, Ui.MUTED)
                buttons("Histórico" to { history(id) }, "Apagar" to {
                    book.delete(id)
                    changed()
                })
            }
        }
    }

    private fun history(skillId: String) {
        val versions = app.skills.history(skillId)
        val text = versions.joinToString("\n") { "versão ${it.version}: ${it.status.label} (${fmt.format(Date(it.created))})" }
        val b = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Histórico")
            .setMessage(text)
            .setNegativeButton("Fechar", null)
        if (app.skills.active(skillId) != null) {
            b.setPositiveButton("Desfazer a versão ativa") { _, _ ->
                app.skills.undo(skillId)
                val now = app.skills.active(skillId)
                toast(if (now != null) "Voltei para a versão ${now.version}." else "Desfeita: a habilidade ficou desativada.")
                changed()
            }
        }
        val undone = versions.firstOrNull { it.status == SkillStatus.UNDONE || it.status == SkillStatus.REJECTED }
        if (undone != null) {
            b.setNeutralButton("Propor versão ${undone.version} de novo") { _, _ ->
                app.skills.propose(undone.json, skillId)
                changed()
            }
        }
        b.show()
    }

    private fun edit(skillId: String?, json: String) {
        val box = field("receita em JSON", JSONObject(json).toString(2), multiline = true)
        form(
            if (skillId == null) "Nova habilidade" else "Editar (vira uma versão nova)",
            listOf(box),
            note = "Campos: nome, gatilho {tipo: frase|horario|evento, valor, dias}, passos [{dizer} ou {ferramenta, args, confirmar}]. Precisa de aprovação.",
        ) { v ->
            val checked = Skills.check(v[0], app.registry, app.gate)
            if (!checked.ok) {
                dialog("A receita tem problemas", "• " + checked.errors.joinToString("\n• "), no = null)
            } else {
                app.skills.propose(JSONObject(v[0]).toString(), skillId)
                toast("Salva. Agora toque em Aprovar.")
                changed()
            }
        }
    }

    private fun newSkill() {
        val templates = listOf(
            "Bom dia (dias úteis às 7h)" to """{"nome": "Bom dia", "gatilho": {"tipo": "horario", "valor": "07:00", "dias": "uteis"}, "passos": [{"dizer": "Bom dia!"}, {"ferramenta": "status_celular", "args": {}}, {"ferramenta": "agenda", "args": {"dias": 1}}]}""",
            "Modo cinema (frase)" to """{"nome": "Modo cinema", "gatilho": {"tipo": "frase", "valor": "modo cinema"}, "passos": [{"ferramenta": "volume", "args": {"nivel": 0, "tipo": "toque"}}, {"ferramenta": "lanterna", "args": {"ligar": false}}, {"dizer": "Modo cinema ligado. Bom filme!"}]}""",
            "Carregador conectado" to """{"nome": "Carregando", "gatilho": {"tipo": "evento", "valor": "carregador_conectado"}, "passos": [{"ferramenta": "status_celular", "args": {}}]}""",
            "Escrever do zero (avançado)" to """{"nome": "Minha habilidade", "gatilho": {"tipo": "frase", "valor": "minha frase"}, "passos": [{"dizer": "Olá!"}]}""",
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Começar de um modelo")
            .setItems(templates.map { it.first }.toTypedArray()) { _, i -> edit(null, templates[i].second) }
            .show()
    }
}
