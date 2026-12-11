package com.openjarvis.jarvis.ui

import android.app.Activity
import android.os.Bundle
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.service.JarvisService

/** Where every piece of data lives, the activity log, and "erase everything". */
class PrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = JarvisApp.of(this)
        val page = page("Privacidade")
        page.heading("Fica só no celular")
        page.label(
            "• Sua voz: ouvida e transformada em texto aqui mesmo (Vosk), depois descartada. Nunca é gravada nem enviada, nem para o Claude.\n" +
                "• A conversa, no modo \"Só no celular\": processada pela IA no celular (llama.cpp). O chat some quando você fecha o app.\n" +
                "• Memórias, habilidades, tokens dos conectores, a chave do Claude e o registro de atividades: num banco criptografado (AES-256) com a chave no cofre do Android (Keystore).\n" +
                "• Sem anúncios, sem conta, sem estatísticas, sem rastreamento. Nenhuma biblioteca manda dados: a telemetria que vem no ONNX Runtime (Microsoft) foi removida do app.\n" +
                "• O backup na nuvem do Android está desligado para o Jarvis.",
            14f,
        )
        page.heading("Quando o Claude está ligado")
        page.label(
            "Com a sua chave, o texto do pedido (já transcrito), suas memórias, o resultado das ferramentas que ele usar " +
                "(por exemplo, o contato ou o evento da agenda que ele consultou) e as imagens que você me mostrar vão para a Anthropic (api.anthropic.com). " +
                "A Anthropic não usa o que passa pela API para treinar modelos (veja os termos no site dela). " +
                "A conversa com o Claude recomeça depois de 10 minutos parada ou quando você diz \"nova conversa\". " +
                "Para nada disso sair do celular, escolha \"Só no celular\" em Menu › Claude.",
            14f,
        )
        page.button("Abrir Claude") { startActivity(android.content.Intent(this, ClaudeActivity::class.java)) }
        page.heading("Quando eu uso a internet")
        page.label(
            "1. Para baixar os modelos, uma vez (Hugging Face e alphacephei.com), quando você toca em Baixar.\n" +
                "2. Para falar com os conectores que você adicionou, só no endereço que você colou.\n" +
                "3. Links e rotas que eu abro em outros apps (mapa, WhatsApp) usam a internet desses apps.\n" +
                "4. Para falar com o Claude, se você colocou a chave. As pesquisas na web são feitas pela Anthropic, não pelo celular.\n" +
                "A voz do celular (texto para fala) pode usar internet se a voz em português não estiver baixada: veja em Voz.",
            14f,
        )
        page.button("Ver registro de atividades") {
            val entries = app.db.logEntries()
            dialog(
                "Registro de atividades",
                if (entries.isEmpty()) "Nada registrado." else entries.joinToString("\n\n") {
                    java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.forLanguageTag("pt-BR")).format(java.util.Date(it.time)) +
                        " · ${it.source}\n${it.detail} → ${it.result}"
                },
                no = null,
            )
        }
        page.button("Apagar tudo o que o Jarvis sabe", danger = true) {
            dialog(
                "Apagar tudo?",
                "Apaga memórias, habilidades, conectores (e seus tokens), a chave do Claude, o registro e a chave de criptografia. Os modelos baixados continuam.",
                yes = "Apagar tudo",
            ) {
                JarvisService.stop(this)
                app.wipeAll()
                toast("Tudo apagado.")
            }
        }
    }
}

/** How to use it, and the honest list of limits. */
class HelpActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = page("Ajuda")
        page.heading("Como falar comigo")
        page.label(
            "• Com o app aberto: toque no orbe ou no microfone, ou escreva.\n" +
                "• Com o app fechado: ligue \"Ouvir\" em Voz e diga \"Ei, Jarvis\", faça uma pausinha e fale. Ex.: \"Ei, Jarvis… que horas são?\"\n" +
                "• Como assistente do celular: em Voz › Tornar assistente padrão; depois segure o botão Início ou use o gesto de assistente.\n" +
                "• Para eu ler uma mensagem: na conversa, segure a mensagem › Compartilhar › Jarvis (ou copie e cole aqui). Com o Claude, pode ser um print ou uma foto.",
            14f,
        )
        page.heading("O que eu faço")
        page.label(
            "Hora e data, lanterna, volume, alarme, timer, bateria, contatos, agenda, ligações (perguntando antes), WhatsApp/SMS/X com o texto pronto, abrir apps, rotas, " +
                "conversar e responder perguntas gerais, lembrar o que você me conta, criar habilidades e usar os conectores que você adicionar. " +
                "Com o Claude: pedidos mais difíceis e de várias etapas, ler prints e fotos, e notícias, clima e preços pela web.",
            14f,
        )
        page.heading("Limites (sem enrolação)")
        page.label(
            "• A palavra é \"Ei, Jarvis\" / \"Hey, Jarvis\" (modelo openWakeWord). Só \"Jarvis\" sozinho, sem o \"Ei\", geralmente não acorda.\n" +
                "• Eu não sou o \"Ok Google\": o Android só deixa apps do sistema usarem o chip de escuta de baixo consumo. Por isso há o aviso fixo e um gasto pequeno de bateria.\n" +
                "• Depois de reiniciar o celular (Android 11+), aparece \"Toque para ativar o Jarvis\": o Android exige esse toque para religar o microfone.\n" +
                "• Não leio suas notificações nem SMS sozinho: isso exigiria permissões que o Android bloqueia em apps instalados fora da loja. Você me mostra o que quiser pelo Compartilhar.\n" +
                "• Prints e fotos só com o Claude: a IA do celular não lê imagens.\n" +
                "• Não envio mensagens sozinho: abro o app com o texto pronto e você toca em enviar.\n" +
                "• Notícias, clima e cotações só com o Claude e a pesquisa na web ligados (ou com um conector que traga isso).\n" +
                "• O Claude precisa de internet e de créditos na sua conta da API da Anthropic. No modo Automático, sem internet eu respondo com a IA do celular.\n" +
                "• A IA local é bem menor que as da nuvem: erra mais. Confira o que for importante.\n" +
                "• Horários de habilidades podem atrasar alguns minutos (o Android agrupa alarmes para poupar bateria). Gatilhos de evento só funcionam enquanto eu estiver ouvindo em segundo plano.\n" +
                "• Conectores com login OAuth ainda não: use token/chave de API.",
            14f,
        )
        page.heading("Créditos e licenças")
        page.label(
            "Claude: API da Anthropic, pelo SDK oficial em Java (MIT) · llama.cpp (MIT) · Qwen3.5 (Apache 2.0) · Vosk (Apache 2.0) · ONNX Runtime (MIT) · openWakeWord: código Apache 2.0; " +
                "os modelos dele, incluindo o \"hey jarvis\", são CC BY-NC-SA 4.0 (uso pessoal, não comercial).",
            12f, Ui.MUTED,
        )
    }
}

/** Opened from the "Toque para ativar" notice: Android lets a visible screen turn the microphone on. */
class AtivarActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { JarvisService.start(this) }.onFailure { toast("Não consegui ligar: ${it.message}") }
        finish()
    }
}
