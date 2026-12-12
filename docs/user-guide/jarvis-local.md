# Jarvis local: grátis, privado e sem internet (Android)

Um assistente de voz que roda **inteiro no seu celular**. Você diz
**"Ei, Jarvis"**, ele acorda (mesmo com o app fechado e a tela bloqueada),
entende o que você pediu, responde em voz alta e cuida do celular. Não usa
nenhuma API paga, não tem conta, não manda sua voz nem seu texto para lugar
nenhum. Depois de baixar os modelos, funciona **até em modo avião**.

Ele também **aprende com o uso** (guarda o que você conta, e você vê e apaga
tudo), cria **habilidades** que você aprova, e administra os serviços que você
**conectar** (MCP ou REST), sempre perguntando antes de mudar qualquer coisa.

## Antes de instalar

- Android 8 ou mais novo, processador de 64 bits (quase todo celular de 2017
  para cá).
- Espaço: de 0,6 a 3 GB, conforme o modelo de IA que você escolher.
- Wi-Fi para o primeiro download.

| Memória do celular | Modelo recomendado | Tamanho |
|---|---|---|
| até 4 GB | Leve (Qwen3.5 0.8B) | 507 MB |
| 6 a 8 GB | Equilibrado (Qwen3.5 2B) | 1,2 GB |
| 12 GB ou mais | Mais esperto (Qwen3.5 4B) | 2,6 GB |

O app já marca o recomendado para o seu celular com ★.

## Instalar

1. No celular, abra um destes links no Chrome:
   - **Com a IA já instalada** (`Jarvis-com-IA.apk`, uns 480 MB, não
     precisa baixar nada depois): esse arquivo é grande demais para o
     GitHub e é entregue à parte. Precisa de uns 1,1 GB livres: na primeira
     abertura o app copia a IA para dentro dele (alguns segundos, aparece
     "preparando a IA…"). Com ela, o passo **Baixar a IA** e o da voz abaixo
     já vêm feitos.
   - **Pequeno** (28 MB, baixa a IA pelo próprio app):
     **<https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/android/jarvis-local/Jarvis.apk>**
2. Quando o download terminar, toque em **Abrir** e depois em **Instalar**.
   - Se o Android pedir, deixe o Chrome **instalar apps desconhecidos** (só
     para este app).
   - Se o Play Protect avisar "app desconhecido", toque em **Mais detalhes ›
     Instalar mesmo assim**. O aviso aparece porque o app não veio da Play
     Store.
   - O app **não pede** para ler SMS, notificações nem acessibilidade, que são
     as permissões que a proteção contra fraude do Android bloqueia. Por isso
     ele instala sem o bloqueio de "dados sensíveis".
   - Se você tinha o **Jarvis 1.1** (o que usava o Claude), este instala por
     cima e o substitui. Se o Android disser que **o pacote conflita**,
     desinstale o antigo primeiro.
3. Abra o **Jarvis** e siga o cartão **"Para começar"**:
   1. **Baixar a IA:** toque em **Abrir Modelo de IA** e em **Baixar** no
      modelo com ★. Deixe o celular no Wi-Fi e na tomada. Se a conexão cair,
      toque de novo e ele continua de onde parou. No fim ele confere o arquivo
      (tamanho e assinatura SHA-256).
   2. **Baixar o reconhecimento de voz** (32 MB), na mesma tela.
   3. **Ligar o "Ei, Jarvis":** toque em **Abrir Voz** e ligue **Ouvir "Ei,
      Jarvis" em segundo plano**. Permita o microfone e as notificações.
4. Na tela **Voz**, em **Para funcionar sempre**, toque em:
   - **Tirar o Jarvis da economia de bateria** (senão o Android o fecha);
   - **Tornar o Jarvis o assistente padrão** (ele passa a abrir com o gesto de
     assistente ou segurando o botão Início, e consegue abrir apps mesmo em
     segundo plano);
   - se preferir não trocar o assistente, **Permitir abrir apps sozinho
     (sobrepor)**.
   - **Vozes do celular:** instale a voz em **português (Brasil)** para ele
     falar sem internet.

Depois disso pode ligar o **modo avião**: tudo continua funcionando.

## Falar com ele

- **Com o app fechado ou a tela bloqueada:** diga **"Ei, Jarvis"**, faça uma
  **pausinha curta** e fale o pedido: "Ei, Jarvis… que horas são?". Ele faz um
  bip quando acorda.
  - Diga o **"Ei"** (ou "Hey"). Só "Jarvis", sem o "Ei", quase nunca acorda.
  - Se ele acordar sem querer, baixe a **Sensibilidade** em Voz. Se custar a
    acordar, aumente. A barra mostra a nota de cada tentativa ao vivo.
- **Com o app aberto:** toque no orbe (ou no microfone) e fale, ou escreva na
  caixa.
- Quando a resposta termina com uma pergunta, ele continua escutando para você
  responder.
- O orbe muda de cor: escutando, pensando, falando.
- Na barra de notificações fica o aviso **"Jarvis ouvindo"**, com
  **Pausar** e **Desligar**. O Android exige esse aviso enquanto o microfone
  está ligado.

Exemplos:

- "Ei, Jarvis… que horas são?" / "que dia é hoje?"
- "liga a lanterna" / "desliga a lanterna"
- "me acorda às seis e meia" / "timer de cinco minutos"
- "volume no máximo" / "como está a bateria?"
- "liga pra Ana" (ele pergunta antes)
- "manda um WhatsApp pra minha mãe dizendo que chego às sete" (ele abre o
  WhatsApp com o texto pronto; você toca em enviar)
- "o que tenho na agenda amanhã?"
- "como chego na rodoviária?" / "onde eu estou?"
- "abre o Spotify"
- "nova conversa" (esquece o assunto atual)

## Mostrar uma mensagem

Ele **não lê suas mensagens sozinho**: você escolhe o que mostrar. Segure a
mensagem (WhatsApp, SMS, e-mail...), toque em **Compartilhar** e escolha
**Jarvis**. Ele pergunta o que fazer: **Resumir**, **Sugerir resposta**,
**Lembrar disto** ou **Outra coisa**.

Prints ainda **não** são lidos nesta versão (o leitor de imagem offline que
existe para Android manda dados ao Google). Ele avisa isso e pede o texto:
copie e cole, ou compartilhe o texto.

## Regras: o jeito dele responder (Menu › Regras)

É um texto que você reescreve como quiser: nome, tom, tamanho das respostas,
gírias, assuntos. Toque em **Salvar** e a próxima resposta já segue as regras
novas. **Voltar às regras padrão** desfaz tudo. A parte técnica (como ele usa
as ferramentas) entra sozinha, para o app continuar funcionando.

## Internet e VPN (Menu › Internet e VPN)

Com a internet ligada (dá para desligar nessa tela), ele:

- pesquisa: "pesquisa quem ganhou o jogo do Flamengo ontem" (DuckDuckGo, ou a Wikipédia de reserva). A IA resume os resultados e diz o site;
- lê um site: "lê o site https://...";
- vê o tempo: "vai chover amanhã em Recife?", "como está o tempo?" (Open-Meteo; sem cidade, usa a localização).

Nada disso precisa de conta ou chave.

**VPN:** no alto da tela aparece **VPN ●** (ligada) ou **VPN ○** (desligada).
Escolha o seu app de VPN nessa tela; depois "liga a VPN" ou "desliga a VPN" abre
ele direto, e "a VPN está ligada?" responde na hora. O Android não deixa um app
ligar a VPN de outro sozinho. Para ela ficar **sempre** ligada: Configurações do
Android › Rede e internet › VPN › engrenagem do seu app › **VPN sempre ativa**.
Com a VPN ligada, as pesquisas do Jarvis passam por ela. Sem VPN: Proton VPN e
1.1.1.1 (WARP) são grátis, e a tela tem os links.

## Logins (Menu › Logins)

Guarde o usuário e a senha dos apps que você quiser (toque em **Escolher entre
os apps instalados** para o Jarvis saber qual abrir). A tela pede o bloqueio do
celular (digital, PIN ou padrão) e não deixa tirar print.

Depois é só falar: "entra no Instagram com meu login", "faz login no Nubank".
Ele abre o app e deixa uma notificação com **Copiar usuário** e **Copiar
senha**: toque, segure o campo do app e cole. A área de transferência se limpa
sozinha em 1 minuto, e copiar só funciona com o celular desbloqueado. A IA
nunca vê nem fala as senhas. Tudo fica só no celular, criptografado.

## O que ele sabe sobre você (Menu › Memórias)

Quando você conta algo ("eu moro em Recife", "meu filho se chama Pedro"), ele
guarda. Quando não tem certeza de algo importante, faz **uma** pergunta curta.
Em **Memórias** você vê tudo o que ele sabe, edita ou apaga cada item. Também
dá para pedir por voz: "esquece onde eu moro".

Tudo fica num banco **criptografado** no celular, com a chave no cofre do
Android. Em **Privacidade › Apagar tudo o que o Jarvis sabe**, some tudo de
uma vez.

## Habilidades (Menu › Habilidades)

Uma habilidade é uma rotina que ele monta para você:

- "todo dia útil às 7, me diga a agenda"
- "quando eu disser modo cinema, abaixa o volume"
- "quando eu ligar o carregador, me diga a bateria"

Peça por voz ou toque em **Nova habilidade** e comece de um modelo. Ele
mostra a receita **explicada em português**, passo a passo, e ela **só passa
a valer depois que você toca em Aprovar**. Cada mudança vira uma versão nova,
com **histórico** e **desfazer**. Você pode pausar ou apagar.

Uma habilidade só usa o que o Jarvis já sabe fazer: ele **nunca** baixa nem
executa código novo. Passos que agem (ligar, conectores) sempre perguntam
antes.

## Conectores (Menu › Conectores)

Para ele administrar um serviço seu (casa inteligente, agenda de trabalho,
loja, planilha...):

- **Servidor MCP:** cole o endereço (`https://...`) e, se o serviço pedir, o
  token. Ele lista as ferramentas do servidor.
- **API REST:** cole o endereço base, o token e as ações, uma por linha:
  `GET /api/states/sensor.sala | temperatura da sala`.

Para cada conector você escolhe:

- **Só ler:** ele consulta, nunca muda nada.
- **Ler e agir:** ele pode mudar coisas, **sempre perguntando antes** ("Posso
  desligar a luz da sala no Minha casa?"), por voz ou botão.
- Quais ferramentas ele vê (menos ferramentas = respostas mais rápidas).
- Um interruptor para **desligar o conector** na hora.

O **Registro de atividades** mostra tudo o que ele consultou, fez, cancelou ou
foi bloqueado. O token fica criptografado. Login com OAuth ainda não é
suportado: use token ou chave de API.

## Privacidade

- Sua voz vira texto no celular e é descartada. Nada é gravado.
- A IA roda no celular. Sem anúncios, sem conta, sem estatísticas.
- A internet só é usada para baixar os modelos (Hugging Face e
  alphacephei.com, quando você toca em Baixar) e para falar com os conectores
  que você adicionou.
- O backup na nuvem do Android está desligado para o Jarvis.

## Limites (sem enrolação)

- **"Ei, Jarvis" + pausinha.** O modelo de ativação aberto é o "hey jarvis";
  "Jarvis, que horas são?" dito de uma vez só não acorda.
- **Não é o "Ok Google".** O chip de escuta de baixo consumo só é liberado
  para apps do sistema. Por isso o aviso fixo e um pouco de bateria.
- **Depois de reiniciar** o celular, aparece **"Toque para ativar o Jarvis"**:
  o Android exige um toque para religar o microfone.
- **Abrir apps com o app fechado** só funciona direto se ele for o assistente
  padrão ou puder sobrepor. Senão, aparece **"Toque para concluir"**.
- **Não envia mensagens sozinho:** abre o app com o texto pronto.
- **Sem internet não sabe notícias, clima nem cotações**, a não ser que um
  conector traga isso.
- **A IA local é pequena:** erra mais que as da nuvem. Confira o que for
  importante. Hora, data, lanterna, volume, alarme, timer e bateria não passam
  pela IA e respondem na hora.
- **Habilidades com horário** podem atrasar alguns minutos (o Android agrupa
  alarmes). Gatilhos de evento só funcionam enquanto ele está ouvindo em
  segundo plano.
- Os modelos de ativação (openWakeWord) são **CC BY-NC-SA 4.0**: uso pessoal,
  não comercial.

## Problemas comuns

| O que acontece | O que fazer |
|---|---|
| Não acorda com "Ei, Jarvis" | Fale o "Ei" e faça uma pausa; aumente a Sensibilidade; confira em Voz se "Ouvir" está ligado e se o aviso "Jarvis ouvindo" está na barra |
| Para de ouvir depois de um tempo | Voz › Tirar o Jarvis da economia de bateria; em Xiaomi/Samsung, permita também "Início automático" / "Sem restrições" nas configurações do app |
| Fala sem voz ou com voz robótica | Voz › Vozes do celular: instale a voz Português (Brasil) |
| "Pouca memória neste celular" | Use o modelo Leve |
| Resposta lenta | Use um modelo menor; em Conectores, deixe menos ferramentas visíveis |
| Download parou | Toque em **Continuar download**: ele retoma de onde parou |

Detalhes técnicos e como compilar: [`android/jarvis-local/README.md`](https://github.com/cachorrospike25-arch/OpenJarvis/blob/ccr-7b4c78af-qlmd3a/android/jarvis-local/README.md).
