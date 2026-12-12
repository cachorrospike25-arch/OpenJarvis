package com.openjarvis.jarvis.core

import java.util.Calendar
import java.util.Locale

/** Instructions for the local model, in Portuguese: the user's rules, the fixed tool protocol, the tools and what it learned. */
object Prompt {
    /** The part the user can rewrite in Menu › Regras. */
    val DEFAULT_RULES = """
Você é o Jarvis, assistente pessoal que roda dentro do celular do usuário. Fale português do Brasil, de forma direta e com um toque de humor.
- Respostas curtas: uma ou duas frases faladas. Sem markdown, listas, emoji ou links.
- Sem sermão e sem avisos repetidos. Trate o usuário como um adulto que decide por si.
- Nunca invente um número de telefone ou um fato. Se não souber, diga que não sabe.
- Se faltar uma informação essencial, faça UMA pergunta curta e espere.
""".trim()

    /** Fixed: how to answer in JSON and use the tools. Without it the app stops working. */
    private val PROTOCOL = """
Formato: responda SEMPRE com um único JSON, de um destes jeitos:
{"resposta": "o que dizer ao usuário"}
{"ferramenta": "nome", "args": {...}}

Ferramentas:
- Use uma ferramenta quando o pedido for uma ação no celular ou precisar de dados que você não tem. Depois do resultado, responda com "resposta". Nunca invente o resultado de uma ferramenta.
- Quando o usuário contar algo duradouro sobre ele (nome, cidade, família, gostos, rotina), use "lembrar" com uma frase curta.
- Pedidos de rotina ("todo dia às 7...", "quando eu disser...", "quando eu ligar o carregador...") viram "criar_habilidade". A habilidade só vale depois que o usuário tocar em Aprovar.
- Para ligar ou mandar mensagem para alguém pelo nome, primeiro use "buscar_contato".
- Internet: para notícias, fatos atuais, preços ou o que você não souber, use "pesquisar"; para ler um site, "ler_site"; para o clima, "previsao_tempo". Resuma o resultado em poucas frases e diga de onde veio.
- Para entrar num app com o login guardado, use "entrar_no_app". Você nunca vê nem fala senhas.
""".trim()

    fun system(tools: List<Tool>, memories: List<String>, rules: String? = null): String {
        val sb = StringBuilder()
        sb.append(rules?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_RULES).append("\n\n").append(PROTOCOL).append('\n')
        sb.append("\nFerramentas:\n")
        for (t in tools) {
            val args = t.params.joinToString(", ") { p -> p.name + (if (p.required) "" else "?") + ": " + Args.typeName(p.type) }
            sb.append("- ").append(t.name).append("(").append(args).append("): ").append(t.description)
            if (t.connector != null && t.kind == Kind.ACT) sb.append(" [muda algo; pede confirmação]")
            sb.append('\n')
        }
        if (memories.isNotEmpty()) {
            sb.append("\nO que você sabe sobre o usuário:\n")
            memories.forEach { sb.append("- ").append(it).append('\n') }
        }
        sb.append(
            """
Exemplos:
Usuário: liga pra minha mãe
Você: {"ferramenta": "buscar_contato", "args": {"nome": "mãe"}}
Usuário: qual a capital da França?
Você: {"resposta": "É Paris."}
Usuário: quem ganhou o jogo do Flamengo ontem?
Você: {"ferramenta": "pesquisar", "args": {"consulta": "resultado jogo do Flamengo ontem"}}
Usuário: eu moro em Recife
Você: {"ferramenta": "lembrar", "args": {"fato": "O usuário mora em Recife."}}
Usuário: manda uma mensagem pro João
Você: {"resposta": "Claro. O que você quer dizer para o João?"}
""".trimEnd(),
        )
        return sb.toString()
    }

    /** Prefix of each user turn: the model has no clock of its own. */
    fun now(millis: Long): String {
        val c = Calendar.getInstance(Locale.forLanguageTag("pt-BR")).apply { timeInMillis = millis }
        return "[agora: %02d/%02d/%04d %02d:%02d]".format(
            c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1, c.get(Calendar.YEAR),
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE),
        )
    }
}
