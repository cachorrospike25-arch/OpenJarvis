# App Jarvis para Android

Um app de inteligência artificial para o celular, como um assistente de verdade:
você toca no ícone **Jarvis**, a esfera acende e ele escuta. Ele responde em voz
alta e por escrito, usando o **Claude** como cérebro, e cuida do celular para
você. Não precisa de computador, Termux nem comandos.

!!! tip "Quer sem pagar e sem internet?"
    O [Jarvis local](jarvis-local.md) roda a IA inteira no celular: grátis,
    privado, com "Ei, Jarvis" com o app fechado. Ele instala por cima deste.

## Instalar

1. No celular, abra este link no Chrome:
   **<https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/android/jarvis-app/Jarvis.apk>**
2. Quando o download terminar, toque em **Abrir**. Se o Android pedir, deixe o
   Chrome **instalar apps desconhecidos** (é só para este app) e toque em
   **Instalar**.
   - Se o Play Protect avisar "app desconhecido", toque em **Mais detalhes →
     Instalar mesmo assim**. O aviso aparece porque o app não veio da Play Store.
   - Em celulares Samsung, se aparecer **Bloqueador automático**, desative em
     Configurações → Segurança e privacidade → Bloqueador automático, instale e
     ative de novo depois.
   - Desde a versão 1.1 o app **não pede para ler SMS nem notificações**. São
     essas permissões que a proteção contra fraude do Android bloqueia em apps de
     fora da Play Store.
3. Abra o **Jarvis**. Ele pede a **chave do Claude**:
   - toque em **Criar chave**, entre (ou crie a conta) no site da Anthropic,
     crie a chave e copie;
   - volte ao Jarvis, cole a chave e toque em **Salvar**.
4. Toque em **Permitir** nos pedidos de microfone, contatos, ligações, agenda e
   localização. Você pode negar o que não quiser usar; só o microfone é
   necessário para falar.

## Mostrar uma mensagem ou um print

O Jarvis não lê suas mensagens sozinho: **você escolhe o que mostrar**.

- **Mensagem:** segure a mensagem (WhatsApp, SMS, e-mail...), toque em
  **Compartilhar** e escolha **Jarvis**. Ou copie e cole na caixa de texto.
- **Print:** tire um print, toque em **Compartilhar** e escolha **Jarvis**.

Ele diz "Recebi. O que você quer que eu faça com isso?". Responda, por exemplo:
"resume", "o que eu respondo?", "isso é golpe?" ou "traduz".

## Usar

- **Toque na esfera e fale.** Ela muda de cor: azul escutando, roxa pensando,
  verde falando.
- Pode falar com ou sem "Jarvis" no começo.
- Depois de cada resposta ele **continua escutando**. Diga **"obrigado"** para
  encerrar.
- Toque na esfera enquanto ele fala para **interromper**. Segure a esfera para
  começar uma **conversa nova**.
- Também dá para **escrever** na caixa de baixo.
- Antes de **ligar ou postar**, ele pergunta. Responda "sim" ou
  toque em **Sim**.

Exemplos:

- (depois de compartilhar uma mensagem) "O que eu respondo?"
- "Manda um WhatsApp pra minha mãe dizendo que chego às sete."
- "Liga pro João."
- "O que tenho na agenda hoje?"
- "Posta no X: bom dia, pessoal!"
- "Me acorda às seis e meia." / "Timer de dez minutos."
- "Liga a lanterna." / "Volume da música no máximo."
- "Como chego no shopping?" / "Onde eu estou?"
- "Qual a previsão do tempo amanhã?" (ele pesquisa na internet)
- Qualquer pergunta, texto ou ideia, como no Claude.

**Atalho de assistente:** em alguns celulares dá para abrir o Jarvis pelo botão
de assistente. Procure em Configurações → Apps → Apps padrão → **App assistente
digital** (ou "Assistente e entrada de voz") e escolha o Jarvis, se ele
aparecer na lista.

## Bom saber

- **WhatsApp, SMS e redes sociais:** o Jarvis abre a mensagem ou a postagem
  pronta, e você toca em enviar ou publicar. **Ligações** ele faz direto,
  depois do seu "sim".
- **A chave** fica guardada só no app, no seu celular, e fica fora do backup na
  nuvem.
- **Custo:** cada pergunta usa a sua chave da API do Claude, que é cobrada à
  parte da assinatura do Claude. Ponha um limite de gasto no site da Anthropic.
- **Menu ⋮:** nova conversa, como mostrar uma mensagem, trocar a chave, permissões, ouvir ao abrir o app,
  continuar ouvindo após responder, falar as respostas escritas.
- **Atualizar:** baixe o link de novo e instale por cima. Se o Android disser
  que o app é incompatível, desinstale o Jarvis antigo e instale o novo.

## Problemas comuns

| Sintoma | O que fazer |
|---|---|
| "A chave do Claude não foi aceita" | ⋮ → Chave do Claude, e cole de novo |
| "Sua conta da API está sem créditos" | adicione créditos no site da Anthropic (Billing) |
| Não escuta | ⋮ → Permissões do celular → Microfone: Permitir |
| "Este celular não tem reconhecimento de voz" | instale ou atualize o app **Google** pela Play Store |
| Fala com sotaque estranho ou em inglês | Configurações → Idioma → Saída de texto para voz → Português (Brasil) |
| "Este app pode pedir acesso a dados sensíveis" e não instala | baixe a versão 1.1 de novo pelo link acima (ela não pede mais SMS nem notificações) |

O código do app está em `android/jarvis-app/` no repositório.
