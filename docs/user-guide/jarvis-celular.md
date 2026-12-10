# Jarvis só no celular (Android, sem computador)

> **Quer um app de verdade, com ícone?** Instale o [App Jarvis para Android](jarvis-app.md).

O Jarvis roda **dentro do próprio celular**. Ele fica ouvindo e responde quando
você diz **"Jarvis, ..."**. O cérebro é o Claude, e ele usa o reconhecimento de
voz e a voz em português do próprio Android. Não precisa de computador nem de
cabo.

O que ele faz:

- **Celular:** bateria, notificações (WhatsApp, Instagram, e-mail...), contatos,
  ler SMS, **ligar**, **mandar SMS**, abrir conversa do WhatsApp com a mensagem
  escrita, abrir apps (Spotify, Instagram, YouTube...), rota no mapa, alarme,
  lanterna, volume e localização.
- **Redes sociais:** abre a postagem já escrita no X, no Telegram ou no
  WhatsApp. Para Instagram, Facebook e LinkedIn, abre o menu Compartilhar com o
  texto. Você só toca em publicar.
- **Claude:** perguntas, ideias, textos e contas. Também pesquisa na internet
  (notícias, clima, fatos atuais).

Antes de **ligar, mandar SMS ou preparar uma postagem**, ele pergunta "Posso...?
Diga sim ou não." e só age com o seu "sim".

## Instalação (uma vez, uns 10 minutos)

1. Instale o **F-Droid** (loja de apps livre) em <https://f-droid.org>. O
   Termux da Play Store é antigo e não funciona.
2. No F-Droid, instale os quatro apps:
   - **Termux**
   - **Termux:API**: dá ao Jarvis acesso ao microfone, à voz, ao telefone e às
     notificações
   - **Termux:Boot**: liga o Jarvis sozinho quando o celular reinicia
   - **Termux:Widget**: atalhos na tela inicial

   Abra o Termux:Boot uma vez depois de instalar.
3. Crie a chave do Claude em <https://console.anthropic.com/settings/keys> e
   copie.
4. Abra o **Termux**, cole esta linha e toque Enter:

   ```bash
   curl -fsSL https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/scripts/jarvis-celular/instalar-jarvis-celular.sh | bash
   ```

   Quando ele pedir a chave, segure o dedo na tela, toque em **Colar** e depois
   Enter. A chave não aparece na tela e fica guardada só no seu celular.
5. Rode `jarvis permissoes` e toque em **Permitir** em cada pedido do Android.
   Para ele ler as notificações, vá em: Configurações → Apps → Acesso especial →
   Acesso a notificações → **Termux:API**.
6. Configurações → Bateria: deixe o **Termux** e o **Termux:API** **sem
   restrição** (sem otimização de bateria). Sem isso, o Android desliga o
   Jarvis depois de um tempo.

Pronto: diga **"Jarvis, que horas são?"**.

## Comandos (no Termux)

| Comando | O que faz |
|---|---|
| `jarvis ligar` / `jarvis desligar` | liga ou desliga o modo sempre ouvindo |
| `jarvis status` | mostra se está ligado |
| `jarvis falar` | faz um pedido agora, sem dizer "Jarvis" |
| `jarvis teclado` | conversa digitando (bom para testar) |
| `jarvis log` | mostra o que ele ouviu e respondeu |
| `jarvis chave` | troca a chave do Claude |
| `jarvis atualizar` | baixa a versão nova |
| `jarvis desinstalar` | remove tudo |

Com o **Termux:Widget**, segure o dedo na tela inicial → Widgets → Termux:Widget.
Os atalhos que aparecem são **Falar com Jarvis**, **Ligar Jarvis**,
**Desligar Jarvis** e **Jarvis** (este último abre a conversa digitando).

## Falando com ele

- **"Jarvis, ..."** e o pedido, tudo junto. Ou só **"Jarvis"**: ele responde
  "Pois não?" e espera o pedido.
- Depois de uma resposta, você tem **10 segundos** para continuar sem repetir o
  nome ("e amanhã?").
- **"Obrigado"**, **"valeu"** ou **"pode dormir"**: ele volta a esperar o
  nome.
- **"Jarvis, desligar"**: ele desliga.

Exemplos:

- "Jarvis, tenho mensagem nova?"
- "Jarvis, manda um WhatsApp pra minha mãe dizendo que chego às sete."
- "Jarvis, liga pro João." (ele pergunta antes)
- "Jarvis, posta no X: bom dia, pessoal!" (abre o X com o texto pronto)
- "Jarvis, liga a lanterna."
- "Jarvis, como chego no shopping?"
- "Jarvis, me acorda às seis e meia."

## Opções

Coloque em `~/.jarvis-celular/env` (uma por linha) e rode `jarvis reiniciar`:

| Opção | Padrão | Para quê |
|---|---|---|
| `JARVIS_PALAVRA` | `jarvis` | outro nome para chamar ("sexta-feira") |
| `JARVIS_JANELA` | `10` | segundos para continuar a conversa sem dizer o nome |
| `JARVIS_MODELO` | `claude-opus-5-5` | modelo do Claude |

## Limites (para não ter surpresa)

- O reconhecimento de voz é o do Android. Em alguns celulares ele dá um **bipe**
  cada vez que volta a ouvir. Se incomodar, desligue o modo sempre ouvindo
  (`jarvis desligar`) e use o atalho **Falar com Jarvis**.
- Ouvir o tempo todo gasta mais bateria e usa internet: o reconhecimento de voz
  do Google funciona online.
- **WhatsApp e redes sociais:** o Jarvis abre o app com a mensagem pronta, mas o
  toque final em enviar ou publicar é seu. O Android não deixa um app mandar
  mensagem por outro sozinho. **SMS** sai direto, depois do seu "sim".
- Alguns Androids (Xiaomi, Samsung) só deixam o Termux abrir outros apps se ele
  tiver a permissão **"Sobrepor a outros apps"** (exibir sobre outros apps).
- Cada pergunta usa a sua chave da API do Claude. Para não ter surpresa na
  conta, defina um limite de gasto no Console da Anthropic.

## Problemas comuns

| Sintoma | O que fazer |
|---|---|
| "termux-... não encontrado" | `pkg install termux-api` e instale o app Termux:API pelo F-Droid |
| Fica mudo / não ouve | `jarvis permissoes` e permita microfone; veja `jarvis log` |
| "A chave do Claude não foi aceita" | `jarvis chave` e cole de novo |
| Para sozinho depois de um tempo | tire o Termux e o Termux:API da otimização de bateria |
| Não volta depois de reiniciar o celular | instale o **Termux:Boot** e abra uma vez |
| Notificações vazias | dê "Acesso a notificações" ao Termux:API |
