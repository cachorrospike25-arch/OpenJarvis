package com.openjarvis.jarvis.ui

import android.app.Activity
import android.os.Bundle
import android.os.StatFs
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.llm.Download
import com.openjarvis.jarvis.llm.DownloadService
import com.openjarvis.jarvis.llm.DownloadState
import com.openjarvis.jarvis.llm.Files
import com.openjarvis.jarvis.llm.ModelCatalog
import com.openjarvis.jarvis.llm.ModelManager
import java.io.File

/** Pick, download (once) and switch the local AI model and the speech model. */
class ModelActivity : Activity() {
    private lateinit var app: JarvisApp
    private lateinit var list: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var progressText: TextView
    private var ram = 0.0

    private val watcher: (DownloadState.Progress) -> Unit = { p -> show(p) }
    private val modelWatcher: (ModelManager.State) -> Unit = { runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = JarvisApp.of(this)
        ram = ModelCatalog.totalRamGb(this)
        val page = page("Modelo de IA")
        val rec = ModelCatalog.recommended(ram)
        page.label(
            "Meu cérebro é um modelo de IA aberto que roda dentro do celular: sem conta, sem pagar, sem internet depois de baixado. " +
                "Seu celular tem %.1f GB de memória: o recomendado é \"%s\".".format(ram, rec.title.substringBefore(" (")),
            14f, Ui.MUTED,
        )
        page.label("Baixe com Wi-Fi e o celular na tomada. O download continua de onde parou se cair.", 14f, Ui.MUTED)
        page.label(
            "Usa o Claude? Então a IA do celular é opcional: no modo Automático ela responde quando não há internet. " +
                "O modelo de voz é necessário de qualquer jeito, porque eu entendo sua voz aqui no celular.",
            14f, Ui.ACCENT,
        )
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        page.addView(progress, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        progressText = page.label("", 13f, Ui.MUTED)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list)
        page.label(
            "Modelos: Qwen3.5 (Apache 2.0), arquivos GGUF da Unsloth no Hugging Face. Voz: Vosk (Apache 2.0). " +
                "Cada arquivo é conferido pelo código SHA-256 antes de ser usado. Respostas de um modelo pequeno erram mais que as de IAs na nuvem: confira o que for importante.",
            12f, Ui.MUTED, top = 18,
        )
        refresh()
    }

    override fun onResume() {
        super.onResume()
        DownloadState.watch(watcher)
        app.models.listen(modelWatcher)
        refresh()
    }

    override fun onPause() {
        DownloadState.unwatch(watcher)
        app.models.unlisten(modelWatcher)
        super.onPause()
    }

    private fun freeGb(): Double = runCatching {
        val dir = Files.models(this)
        StatFs(dir.path).availableBytes / 1e9
    }.getOrDefault(0.0)

    private fun show(p: DownloadState.Progress) {
        if (p.item == null) {
            progress.progress = 0
            progressText.text = ""
            return
        }
        progress.progress = if (p.total > 0) (p.done * 1000 / p.total).toInt() else 0
        progressText.text = when {
            p.error != null -> "${p.item.title}: ${p.error}"
            p.stage == "baixando" -> "%s: %.0f de %.0f MB".format(p.item.title.substringBefore(" ("), p.done / 1e6, p.total / 1e6)
            p.stage == "conferindo" -> "Conferindo o arquivo (SHA-256)…"
            p.stage == "instalando" -> "Instalando o reconhecimento de voz…"
            p.stage == "pronto" -> "Pronto: ${p.item.title.substringBefore(" (")}"
            else -> p.stage
        }
        progressText.setTextColor(if (p.error != null) Ui.DANGER else Ui.MUTED)
        if (p.stage == "pronto" || p.error != null) refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        list.heading("Reconhecimento de voz")
        val voskOk = Files.voskReady(this)
        list.card {
            label(ModelCatalog.VOSK.title, 16f, bold = true)
            label(if (voskOk) "✓ Instalado. Entendo sua voz sem internet." else "Necessário para falar comigo.", 14f, if (voskOk) Ui.OK else Ui.WARN)
            if (!voskOk) button("Baixar (32 MB)", primary = true) { start(ModelCatalog.VOSK) }
        }

        list.heading("Cérebro (escolha um)")
        val current = app.models.installed
        val rec = ModelCatalog.recommended(ram)
        val shown = ModelCatalog.ALL + listOfNotNull(ModelCatalog.BUILT_IN.takeIf { Files.ready(this, it) || it == current })
        for (d in shown) {
            val ready = Files.ready(this, d)
            val partial = File(Files.file(this, d).path + ".part").let { if (it.exists()) it.length() else 0L }
            list.card {
                label(d.title + if (d == rec) "  ★ recomendado" else "", 16f, if (d == current) Ui.ACCENT else Ui.TEXT, bold = true)
                label(
                    when (d) {
                        ModelCatalog.SMALL -> "Rápido e leve. Erra mais; bom para comandos simples."
                        ModelCatalog.BUILT_IN -> "Veio dentro do app. É o Leve em versão compacta: um pouco menos preciso."
                        ModelCatalog.MEDIUM -> "Bom equilíbrio para conversa e ferramentas. Precisa de uns 2 GB livres de memória."
                        else -> "Responde melhor, mas é lento em celulares intermediários. Precisa de uns 4 GB livres."
                    },
                    14f, Ui.MUTED,
                )
                if (!ModelCatalog.fits(d, ram)) label("Pouca memória neste celular para este modelo: pode travar ou fechar.", 13f, Ui.WARN)
                when {
                    d == current -> {
                        val st = when (app.models.state) {
                            ModelManager.State.LOADING -> "Carregando…"
                            ModelManager.State.READY -> "✓ Em uso, funcionando offline."
                            ModelManager.State.FAILED -> "Problema ao abrir: ${app.models.problem}"
                            else -> "✓ Em uso (carrega quando você falar comigo)."
                        }
                        label(st, 14f, if (app.models.state == ModelManager.State.FAILED) Ui.DANGER else Ui.OK)
                        button("Apagar do celular", danger = true) { delete(d) }
                    }
                    ready -> buttons(
                        "Usar este" to {
                            app.settings.model = d.fileName
                            app.brain.forgetModel()
                            app.models.reloadSoon()
                            refresh()
                        },
                        "Apagar" to { delete(d) },
                    )
                    else -> button(if (partial > 0) "Continuar download (%.0f%%)".format(partial * 100.0 / d.bytes) else "Baixar", primary = d == rec) { start(d) }
                }
            }
        }
        if (DownloadState.busy) list.button("Cancelar download", danger = true) { DownloadService.cancel(this) }
    }

    private fun start(d: Download) {
        val needGb = d.bytes / 1e9 + 0.2
        if (freeGb() in 0.01..needGb) {
            dialog("Pouco espaço", "Precisa de %.1f GB livres; há %.1f GB.".format(needGb, freeGb()), no = null)
            return
        }
        if (!MainActivity.notificationsAllowed(this) && android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 3)
        }
        DownloadService.start(this, d)
        toast("Baixando ${d.title.substringBefore(" (")}. Pode sair desta tela.")
    }

    private fun delete(d: Download) {
        dialog("Apagar ${d.title.substringBefore(" (")}?", "Libera espaço. Dá para baixar de novo depois.", yes = "Apagar") {
            if (app.models.installed == d) {
                app.models.unload()
                app.brain.forgetModel()
            }
            File(Files.file(this, d).path + ".ok").delete()
            Files.file(this, d).delete()
            File(Files.file(this, d).path + ".part").delete()
            if (app.settings.model == d.fileName) app.settings.model = null
            refresh()
        }
    }
}
