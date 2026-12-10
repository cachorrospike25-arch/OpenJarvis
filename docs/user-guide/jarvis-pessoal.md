# Jarvis Pessoal (português)

> **Quer um app de verdade, com ícone?** Instale o [App Jarvis para Android](jarvis-app.md).

Um assistente de voz que fica ouvindo e responde quando você diz **"Jarvis"**.
O cérebro é o **Claude**. Ele cuida do seu **celular Android** (ligações,
WhatsApp, SMS, notificações, apps, alarmes, rotas, música) e publica nas suas
**redes sociais** (X, Mastodon, Reddit, Telegram, Discord). Toda ação que
mexe no celular ou fala em seu nome é confirmada antes com um "sim".

```text
Você:   Jarvis, tenho mensagem nova?
Jarvis: Sua mãe mandou no WhatsApp: "Chega que horas?"
Você:   Responde que chego às sete.
Jarvis: Posso abrir o WhatsApp de +5511999998888 com: Chego às sete? Diga sim ou não.
Você:   Sim.
Jarvis: Certo. A conversa está aberta com a mensagem, é só tocar em enviar.
```

> **Só tem celular?** Use o [Jarvis só no celular](jarvis-celular.md): roda
> dentro do Android, sem computador.

## Jeito mais fácil: um arquivo, sempre ligado

Um instalador faz tudo de uma vez: instala os programas, pede a chave do Claude
(sem mostrar na tela), configura e deixa o Jarvis **ouvindo em segundo plano,
ligando sozinho junto com o computador**.

| Sistema | O que fazer |
|---|---|
| **Windows** | baixe [`instalar-jarvis.bat`](https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/scripts/jarvis-pessoal/instalar-jarvis.bat) (botão direito → Salvar link como) e dê **dois cliques** |
| **Mac / Linux** | no Terminal: `curl -fsSL https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/scripts/jarvis-pessoal/instalar-jarvis.sh \| bash` |

Depois, controle com o comando `jarvis-pessoal` (num terminal novo):

| Comando | O que faz |
|---|---|
| `jarvis-pessoal status` | diz se está ligado |
| `jarvis-pessoal parar` / `iniciar` / `reiniciar` | desliga, liga, religa |
| `jarvis-pessoal log` | mostra o que ele ouviu e respondeu, ao vivo |
| `jarvis-pessoal chave` | troca a chave do Claude |
| `jarvis-pessoal conversar` | conversa digitando (para testar sem microfone) |
| `jarvis-pessoal desinstalar` | tira do segundo plano |

Como funciona por baixo: no Linux é um serviço do systemd do seu usuário, no
Mac um LaunchAgent e no Windows um atalho escondido na pasta Inicializar. Se
travar, ele religa sozinho; "Jarvis, encerrar" desliga até o próximo login.
A chave fica em `~/.openjarvis/jarvis.env`, legível só pelo seu usuário.

**Privacidade:** ligado o tempo todo, ele ouve o ambiente, mas a transcrição é
feita no seu computador e só o que vem depois de "Jarvis" vai para o Claude.

O passo a passo manual, abaixo, é para quem prefere fazer cada etapa.

## 1. Instalar

No **seu computador** (o Jarvis precisa do microfone, dos alto-falantes e do
cabo do celular):

```bash
git clone -b ccr-7b4c78af-qlmd3a https://github.com/cachorrospike25-arch/OpenJarvis.git
cd OpenJarvis
uv sync --extra speech --extra voice --extra inference-cloud
uv run jarvis init --preset jarvis-pessoal --force
```

As três partes: `speech` é o ouvido (Whisper), `voice` é a voz (Kokoro) e
`inference-cloud` é a ligação com o Claude. Sem `uv`, instale antes com
`curl -LsSf https://astral.sh/uv/install.sh | sh` (Mac/Linux) ou
`powershell -c "irm https://astral.sh/uv/install.ps1 | iex"` (Windows).

A voz em português usa o **espeak-ng**, e o microfone usa o **PortAudio**:

| Sistema | Comando |
|---|---|
| Ubuntu/Debian | `sudo apt install espeak-ng libportaudio2 adb` |
| Mac | `brew install espeak-ng android-platform-tools` |
| Windows | instalador `.msi` do espeak-ng em github.com/espeak-ng/espeak-ng/releases |

Na primeira vez, o Whisper e o Kokoro baixam os modelos (algumas centenas de
MB); depois funciona sem internet, menos o Claude.

## 2. Ligar o Claude

Gere uma chave em <https://console.anthropic.com/settings/keys> e deixe-a só
no ambiente, nunca em arquivo do projeto:

```bash
export ANTHROPIC_API_KEY="sk-ant-..."     # Mac/Linux: ponha no ~/.bashrc ou ~/.zshrc
```

```powershell
setx ANTHROPIC_API_KEY "sk-ant-..."       # Windows: depois feche e abra o terminal
```

Troque `sk-ant-...` pela sua chave inteira. Não cole a chave em chats nem em
arquivos do projeto.

Quer trocar o modelo? Em `~/.openjarvis/config.toml`, `[intelligence]`:
`claude-sonnet-5-5` (padrão), `claude-opus-5-5` (mais inteligente) ou
`claude-haiku-5-5` (mais rápido e barato). Também dá na hora:
`jarvis escutar -m claude-opus-5-5`.

## 3. Conectar o celular (Android)

1. Instale o **adb**: `sudo apt install adb` (Linux), `brew install
   android-platform-tools` (Mac) ou o [platform-tools](https://developer.android.com/tools/releases/platform-tools) (Windows).
2. No celular: **Configurações → Sobre o telefone →** toque 7 vezes em
   **Número da versão**. Depois **Opções do desenvolvedor → Depuração USB**.
3. Ligue o cabo, desbloqueie o celular e aceite **"Permitir depuração USB"**.
4. Confira: `adb devices` deve listar o aparelho como `device`.

Sem cabo (mesma rede Wi-Fi, Android 11+): **Opções do desenvolvedor →
Depuração por Wi-Fi → Parear dispositivo com código** e então
`adb pair IP:PORTA` e `adb connect IP:PORTA`.

Com mais de um aparelho conectado, escolha um com `export ANDROID_SERIAL=<serial>`.

**O que ele faz no celular**

| Só olha (`phone_read`, sem perguntar) | Age (`phone_act`, sempre pergunta) |
|---|---|
| bateria e modelo | ligar para um número ou contato |
| notificações (WhatsApp, Instagram...) | abrir WhatsApp com a mensagem pronta |
| procurar contatos | abrir SMS com a mensagem pronta |
| apps instalados | abrir apps (Instagram, Spotify, Uber...) |
| ler o texto da tela | abrir links, iniciar rota no Maps |
| tirar print (salvo em `~/.openjarvis/phone/`) | alarme, play/pausa, volume, voltar, início |

O Android não deixa um computador enviar SMS ou WhatsApp sozinho: o Jarvis
abre a conversa com o texto escrito e você toca em enviar. Ligações saem
direto, depois do seu "sim".

!!! note "iPhone"
    O iOS não permite controle pelo computador como o Android. No iPhone,
    use o Jarvis pelo Telegram (seção 6) e os Atalhos do iOS.

## 4. Conectar as redes sociais (opcional)

Cada rede usa as credenciais de desenvolvedor dela, sempre em variáveis de
ambiente. Configure só as que for usar:

| Rede | Variáveis | Onde gerar |
|---|---|---|
| X / Twitter | `TWITTER_API_KEY`, `TWITTER_API_SECRET`, `TWITTER_ACCESS_TOKEN`, `TWITTER_ACCESS_SECRET` | developer.x.com (app com permissão de escrita) |
| Mastodon | `MASTODON_API_BASE_URL`, `MASTODON_ACCESS_TOKEN` | Preferências → Desenvolvimento → Novo aplicativo |
| Reddit | `REDDIT_CLIENT_ID`, `REDDIT_CLIENT_SECRET`, `REDDIT_USERNAME`, `REDDIT_PASSWORD` | reddit.com/prefs/apps (tipo *script*; precisa de `pip install praw`) |
| Telegram | `TELEGRAM_BOT_TOKEN` | @BotFather |
| Discord | `DISCORD_BOT_TOKEN` | discord.com/developers |

Instagram, Facebook e TikTok não têm API aberta para postar por conta
pessoal; para elas o Jarvis abre o app no celular (`abre o Instagram`).

Exemplo: *"Jarvis, posta no X: bom dia, segunda-feira produtiva!"* → ele lê o
texto de volta e só publica depois do "sim".

## 5. Usar por voz

```bash
uv run jarvis escutar --teclado --mudo   # 1º teste: digitando, confere o Claude
uv run jarvis escutar                    # para valer: fale "Jarvis, ..."
```

- **"Jarvis, que horas são em Tóquio?"**: pedido junto com o nome.
- **"Jarvis"** → *"Pois não?"* → faça o pedido.
- Depois de responder, ele segue ouvindo por 8 segundos sem precisar do nome
  (`--janela 15` para mais tempo).
- **"Obrigado"** ou **"pode dormir"** encerra a conversa; **"Jarvis,
  encerrar"** fecha o programa (ou Ctrl+C).
- Ele também entende "Jarbas", "Jarvas" e afins, que é como o reconhecimento
  de voz às vezes escreve "Jarvis".

Opções úteis:

| Opção | Para quê |
|---|---|
| `--teclado` | testar digitando, sem microfone |
| `--mudo` | resposta só escrita |
| `-w sexta-feira` | trocar a palavra de ativação (pode repetir `-w`) |
| `--detector openwakeword` | ouvir "hey Jarvis" com um modelo leve, gasta menos CPU o dia todo (`pip install openwakeword`) |
| `-m claude-opus-5-5` | trocar o modelo só nesta sessão |

A voz e o reconhecimento rodam no seu computador, de graça (Whisper +
Kokoro, voz `pm_alex` em português). Para uma voz mais natural, use
ElevenLabs em `[speech]` (`tts_backend = "elevenlabs"` e
`ELEVENLABS_API_KEY`).

## 6. Falar com o Jarvis pelo celular (Telegram)

1. Crie um bot com o **@BotFather** e exporte `TELEGRAM_BOT_TOKEN`.
2. Mande uma mensagem ao bot e descubra seu chat id (por exemplo com o
   @userinfobot).
3. Em `~/.openjarvis/config.toml`: `[channel] enabled = true` e
   `[channel.telegram] allowed_chat_ids = "<seu chat id>"` (assim só você usa
   o bot).
4. Rode `jarvis serve` no computador.

Pelo Telegram ele conversa, pesquisa e lê o celular, mas **não
liga, não manda mensagem e não posta**: essas ações precisam do seu "sim" por
voz no `jarvis escutar`.

## Segurança

- Chaves só em variáveis de ambiente; nada de chave no `config.toml` nem em
  commit.
- `phone_act` e `social_post` exigem confirmação a cada uso. Sem alguém para
  confirmar (Telegram, servidor), elas são recusadas.
- A depuração USB dá controle total do celular a quem estiver no computador:
  desative quando não usar e só aceite computadores seus.
- Tudo que vai para o celular é validado e escapado (número, app, link), e a
  busca de contatos é filtrada no computador, sem mandar seu texto ao aparelho.

## Problemas comuns

| Mensagem | O que fazer |
|---|---|
| `adb not found` | instale o adb (seção 3) ou aponte `OPENJARVIS_ADB=/caminho/adb` |
| `No phone connected` | cabo/Wi-Fi, `adb devices`, desbloqueie o celular |
| `has not authorized this computer` | aceite o aviso de depuração USB no celular |
| `No inference engine available` | exporte `ANTHROPIC_API_KEY` |
| `Nenhum reconhecimento de voz disponível` | `uv sync --extra speech --extra voice --extra inference-cloud` |
| `No TTS backend available` / erro do Kokoro | `uv sync --extra voice` e instale o espeak-ng |
| `PortAudio library not found` | `sudo apt install libportaudio2` (Linux) |
| `jarvis: command not found` | use `uv run jarvis ...` de dentro da pasta OpenJarvis |
| `x is not connected; set ...` | exporte as variáveis da rede (seção 4) |
| Ele não acorda | fale mais perto; teste `--teclado`; troque `model = "small"` por `"medium"` em `[speech]` |
