# Jarvis local (Android): grátis, privado e sem internet

Assistente de voz em português do Brasil que roda **inteiro no celular**:
reconhecimento de voz, IA, memória e fala. Não usa API paga, não tem conta nem
telemetria. A internet só é usada para baixar os modelos uma vez e para falar
com os conectores que você adicionar de propósito.

- Guia de instalação e uso: [`docs/user-guide/jarvis-local.md`](../../docs/user-guide/jarvis-local.md)
- APK pronto: [`Jarvis.apk`](Jarvis.apk) (28 MB, baixa a IA na primeira vez; arm64, Android 8 ou mais novo)
- APK com a IA já instalada (`Jarvis-com-IA.apk`, uns 480 MB): grande demais para o repositório (o GitHub limita a 100 MB por arquivo e não aceita LFS neste fork). É gerado com os comandos abaixo e entregue à parte.

## Novidades da 4.1

- **IA já instalada**: o `Jarvis-com-IA.apk` traz o Qwen3.5 0.8B (Leve, na versão compacta Q3_K_S, para o APK ficar abaixo de 500 MB) e o reconhecimento de voz em português dentro do app. Na primeira abertura ele copia a IA para a memória do app (alguns segundos, o chip mostra "preparando a IA…") e já funciona sem internet. Os cérebros maiores continuam em Menu › Modelo de IA.
- Para gerar: `scripts/baixar-ia-embutida.sh` e depois `gradle assembleRelease -Pembutir`.

## Novidades da 4.0

- **Regras editáveis** (Menu › Regras): o jeito do Jarvis responder é um texto que você reescreve; vale para a IA do celular e para o Claude. A parte técnica (formato JSON e ferramentas) entra sozinha.
- **Internet sem conta nem chave** (Menu › Internet e VPN): `pesquisar` (DuckDuckGo, com a Wikipédia de reserva), `ler_site` e `previsao_tempo` (Open-Meteo). "pesquisa ..." já vai direto para a busca e a IA resume os resultados. Dá para desligar.
- **VPN**: o Jarvis vê se a VPN do celular está ligada (indicador no alto da tela) e abre o seu app de VPN quando você diz "liga a VPN". O Android não deixa um app ligar a VPN de outro; para ela ficar sempre ligada, use "VPN sempre ativa" nas configurações do Android (a tela explica).
- **Logins** (Menu › Logins): usuário e senha dos apps que você escolher, criptografados com a chave do Keystore e atrás do bloqueio de tela do celular. "entra no Instagram com meu login" abre o app e deixa uma notificação com Copiar usuário e Copiar senha (só com o celular desbloqueado; a área de transferência se limpa em 1 minuto). A IA nunca vê as senhas.
- O Claude continua opcional (Menu › Claude). Sem chave, tudo roda com a IA do celular.

## O que tem dentro

| Parte | Como funciona | Licença |
|---|---|---|
| Palavra de ativação | openWakeWord ("hey jarvis"), ONNX Runtime no celular, sensibilidade ajustável | código Apache 2.0, modelos **CC BY-NC-SA 4.0** |
| Voz para texto | Vosk, modelo pequeno em português (32 MB), sem internet | Apache 2.0 |
| IA | llama.cpp (JNI) com Qwen3.5 em GGUF Q4_0: 0.8B, 2B ou 4B, escolhido pela RAM | MIT / Apache 2.0 |
| Ferramentas | gramática GBNF força JSON válido nas chamadas de ferramenta | |
| Texto para voz | o TTS do próprio Android, em pt-BR (de preferência a voz offline) | |
| Memória | SQLite com cada campo cifrado em AES-256-GCM; a chave fica no Android Keystore | |
| Conectores | cliente MCP (Streamable HTTP, protocolo 2025-06-18) e REST | |

Sem Google Play Services, sem Firebase, sem ML Kit, sem SDK de anúncio ou de
estatística. Backup na nuvem desligado (`allowBackup=false` e regras que
excluem tudo).

**Telemetria do ONNX Runtime desligada.** A biblioteca `onnxruntime-android`
traz um envio de dados de uso para a Microsoft (`mobile.events.data.microsoft.com`),
iniciado por um `ContentProvider` (`ai.onnxruntime.TelemetryInitializer`) ao
abrir o app. O manifesto remove esse provider (`tools:node="remove"`), e o
`WakeWord.kt` ainda chama `setTelemetry(false)`. (Desde a 4.0 o app pede
`ACCESS_NETWORK_STATE`, mas só para ver se a VPN está ligada.) Sem o provider, o cliente HTTP
que faria o envio nunca é criado. Para conferir no APK:
`aapt2 dump xmltree --file AndroidManifest.xml Jarvis.apk | grep -i telemetry`
não deve mostrar nada.

## Regras que o código garante

- **Nada age sem confirmação.** Toda ação de conector passa pelo `Gate`
  (`core/Gate.kt`), que pergunta "Posso …?" por voz ou por botão, mostra o que
  vai acontecer e registra no log. Um conector em "só ler" não deixa passar
  nenhuma ferramenta de ação; um conector desligado não aparece para a IA.
  Ligar para alguém também pede confirmação.
- **Habilidades não executam código.** Uma habilidade é uma receita em JSON
  (gatilho + passos que usam ferramentas que já existem). O `Skills.check`
  recusa ferramenta desconhecida, argumento errado, link inseguro, passo de
  ação com `confirmar: false` e habilidade que cria habilidade. Ela só vale
  depois que você toca em **Aprovar**, e cada versão fica no histórico com
  desfazer.
- **Permissões que o Android bloqueia em apps de fora da loja não são
  pedidas:** nada de `READ_SMS`, `RECEIVE_SMS`, leitor de notificações ou
  serviço de acessibilidade. Mensagens chegam pelo **Compartilhar › Jarvis**.

## Limites (honestos)

- **A palavra é "Ei, Jarvis" com uma pausinha**, depois o pedido: "Ei,
  Jarvis… que horas são?". O modelo aberto que existe é o "hey jarvis" em
  inglês. Nos testes com fala sintética, "Ei, Jarvis!" deu 0,86 e "Hey Jarvis"
  0,99 (limite padrão 0,5), mas "Jarvis, que horas são?" dito de uma vez só deu
  0,0002: só "Jarvis" sem o "Ei" quase nunca acorda.
- **Não é o "Ok Google".** O chip de escuta de baixo consumo (hotword DSP) só
  é liberado para apps do sistema. O Jarvis escuta com um serviço em primeiro
  plano: aviso fixo "Jarvis ouvindo" e um pouco de bateria.
- **Depois de reiniciar** (Android 11+), o Android não deixa ligar o microfone
  sozinho: aparece "Toque para ativar o Jarvis" e um toque religa.
- **Com o app fechado**, abrir outro app (WhatsApp, mapa, discador) só
  funciona direto se o Jarvis for o assistente padrão ou tiver a permissão
  "sobrepor a outros apps". Sem isso, aparece uma notificação "Toque para
  concluir".
- **Prints e imagens não são lidos ainda.** O OCR offline que existe para
  Android (ML Kit) manda métricas ao Google, então não foi usado. O app diz isso
  na tela e pede o texto.
- **OAuth não é suportado nos conectores** nesta versão: use URL + token/chave.
- **A IA local é pequena.** Erra mais que as da nuvem, ainda mais o modelo
  leve. Hora, data, lanterna, volume, alarme, timer, bateria e "nova conversa"
  não passam pela IA (respondem na hora).
- **Habilidades com horário** podem atrasar alguns minutos (o Android agrupa
  alarmes). Gatilhos de evento (carregador, fone, ao ligar) só funcionam
  enquanto o Jarvis está ouvindo em segundo plano.
- **Só arm64-v8a** (praticamente todo celular de 2017 para cá).
- **Uso pessoal:** os modelos do openWakeWord (os três `.onnx` em
  `assets/wakeword/`) são CC BY-NC-SA 4.0, não comercial. Para uso comercial,
  troque por modelos próprios.

## Compilar

Precisa do Android SDK (plataforma 36), NDK 29.0.14206865, CMake 3.31.6 e JDK 17+.

```bash
./scripts/baixar-llama-cpp.sh          # baixa o llama.cpp fixado (hash conferido) em third_party/
gradle testReleaseUnitTest             # 38 testes
gradle assembleRelease                 # app/build/outputs/apk/release/app-release.apk
```

Durante o build, o CMake do llama.cpp baixa o KleidiAI (otimizações da Arm,
Apache 2.0) do GitHub, conferido por hash.

O APK de release é assinado com a chave de debug, para instalar direto. Para
distribuir, troque o `signingConfig` em `app/build.gradle.kts` por uma chave
sua.

### Testes

| Teste | O que cobre |
|---|---|
| `WakeWordTest` | o modelo real "hey jarvis" via ONNX Runtime: acorda com "Ei, Jarvis" e "Hey Jarvis", não acorda com fala comum, ruído, tom ou silêncio; sensibilidade e cooldown |
| `TextAndRouterTest` | sim/não em português ("pode", "claro que sim", "cancela", "pode não"…), números por extenso, respostas rápidas sem IA |
| `SkillsTest` | validação das receitas, aprovação, rejeição, histórico e desfazer |
| `GateAndBrainTest` | confirmação antes de agir, "só ler" bloqueia ações, conector desligado some, cancelar não executa |
| `ConnectorsTest` | MCP (JSON e SSE, sessão, paginação, erro) e REST contra um servidor HTTP de teste |
| `MemoryAndGrammarTest` | memória sem duplicatas, gramática GBNF das ferramentas |

A parte do `WakeWordTest` com fala de verdade precisa dos áudios gerados por
`scripts/gerar-audios-teste.sh` (vozes Piper); sem eles, ela é pulada.
