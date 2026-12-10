package com.openjarvis.jarvis.ui

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.core.Learning
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "O que eu sei sobre você": see, edit and delete everything Jarvis learned. */
class MemoriesActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        val page = page("O que eu sei sobre você")
        page.label(
            "Tudo aqui fica só neste celular, criptografado. Eu uso estes fatos para responder melhor. " +
                "Você pode corrigir ou apagar qualquer um.",
            14f, Ui.MUTED,
        )
        page.button("Ensinar algo novo", primary = true) {
            form("Ensinar ao Jarvis", listOf(field("Ex.: Minha mãe se chama Ana"))) { v ->
                Learning.remember(app.db.memories, v[0])
                refresh()
            }
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list)
        page.button("Apagar tudo o que sei", danger = true) {
            dialog("Apagar todas as memórias?", "Não dá para desfazer.", yes = "Apagar") {
                app.db.memories.clear()
                refresh()
            }
        }
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val items = app.db.memories.list()
        if (items.isEmpty()) {
            list.label("Ainda não sei nada sobre você. Conte coisas como \"eu moro em Recife\" ou \"meu filho se chama Pedro\".", 15f)
            return
        }
        val fmt = SimpleDateFormat("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))
        for (m in items) {
            list.card {
                label(m.text, 16f)
                label("Aprendido em ${fmt.format(Date(m.created))}", 12f, Ui.MUTED)
                buttons(
                    "Editar" to {
                        form("Editar", listOf(field("", m.text))) { v ->
                            if (v[0].isNotBlank()) app.db.memories.update(m.id, v[0].trim())
                            refresh()
                        }
                    },
                    "Apagar" to {
                        app.db.memories.delete(m.id)
                        refresh()
                    },
                )
            }
        }
    }
}
