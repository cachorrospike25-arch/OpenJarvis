# Jarvis Livre (o Jarvis que se instala pelo Chrome)

Assistente cuja IA roda **dentro do próprio celular**, no navegador. Não usa o Claude, não usa servidor, não precisa de chave de API e não precisa de APK: instala pelo Chrome (**⋮ › Instalar app**).

## O que ele faz

| Peça | Como funciona no Chrome |
|---|---|
| Conversa | IA no celular (wllama). Na primeira abertura, no Wi-Fi, o cérebro se instala sozinho; nos dados móveis ele pergunta antes. |
| Como ele responde | caixa livre em Ajustes, igual à do app Android |
| Memória | "lembra que …" no chat, ou a caixa em Ajustes |
| Voz | botão de microfone (reconhecimento de voz do Chrome) e respostas faladas (voz do Chrome). Nada para baixar. Opção "mãos livres". |
| Horas e data | na hora, sem a IA |
| Previsão do tempo | Open-Meteo (sem conta). "tempo em Recife" ou "vai chover?" (usa a localização) |
| Pesquisa | Wikipédia em português; a IA resume e mostra as fontes |
| Timer | "me avisa em 10 minutos": aviso, vibração, voz e notificação, com o Jarvis aberto |
| Alarme | o Chrome não cria alarme no relógio: ele abre o app Relógio |
| Lanterna | pela câmera, quando o Chrome do celular permite |
| Abrir apps | "abre o WhatsApp": WhatsApp, Instagram, YouTube, Spotify, Gmail e outros (`APPS` em `ferramentas.js`) |
| Logins | cofre criptografado; "entra no Instagram com meu login" mostra Copiar usuário, Copiar senha e Abrir. A IA nunca vê as senhas. |
| VPN | escolha o app em Ajustes; "liga a VPN" abre ele. O Chrome não liga nem vê a VPN sozinho. |

O que um site não consegue fazer (e o app Android faz): palavra de ativação com a tela apagada, alarme no relógio, volume, ver a bateria, ligar a VPN direto.

- O cérebro é um modelo aberto (Qwen 2.5 ou Llama 3.2) baixado **uma vez** do Hugging Face e guardado no celular. Depois funciona sem internet.
- As conversas, a memória e o texto "Como ele responde" ficam no celular, criptografados com a sua senha (AES-256-GCM, chave tirada da senha com PBKDF2 de 600 mil voltas). Sem a senha ninguém lê, e não tem como recuperar.
- O motor é o [wllama](https://github.com/ngxson/wllama) 4.0.0 (llama.cpp em WebAssembly), copiado sem mudanças em `wllama/`.

## Cérebros

| Opção | Modelo | Tamanho | Para quem |
|---|---|---|---|
| Leve | Qwen 2.5 0,5B Instruct (Q4_K_M) | 400 MB | qualquer celular; respostas simples |
| Padrão | Qwen 2.5 1,5B Instruct (Q4_K_M) | 1 GB | celular com uns 4 GB de RAM |
| Mais esperto | Llama 3.2 3B Instruct (Q4_K_M) | 2 GB | celular com 8 GB de RAM |

São modelos pequenos: bem menos espertos que o Claude, e erram mais em fatos. Em troca, tudo fica no aparelho.

## Como colocar no ar (GitHub Pages, de graça)

Pelo navegador do celular mesmo:

1. Abra `github.com/cachorrospike25-arch/OpenJarvis`, toque em **Settings** (no celular, pode estar no menu "…").
2. No menu da esquerda, **Pages**.
3. Em **Build and deployment → Source**, escolha **Deploy from a branch**.
4. Em **Branch**, escolha `ccr-7b4c78af-qlmd3a` e a pasta `/ (root)`. Toque em **Save**.
5. Se o repositório for um fork, abra a aba **Actions** e toque em **"I understand my workflows, go ahead and enable them"** (é o Actions que monta o site).
6. Espere uns 5 minutos e abra:
   `https://cachorrospike25-arch.github.io/OpenJarvis/web/jarvis-livre/`

Para virar app: no Chrome, menu **⋮ → Adicionar à tela inicial** (ou **Instalar app**).

## Primeiro uso

1. Crie a senha.
2. No Wi-Fi o cérebro começa a baixar sozinho (faixa do alto). Deixe a tela aberta até terminar. Enquanto isso, os atalhos (horas, tempo, pesquisa, timer, apps, logins) já funcionam.
3. Converse escrevendo ou pelo microfone. Escreva "lembra que …" para ele guardar algo sobre você.
4. Em **Ajustes, voz e cérebro**: reescreva como ele responde, edite a memória, ligue a voz, escolha a VPN ou troque o cérebro.

## Arquivos

- `index.html`: a tela.
- `app.js`: conversas, criptografia, memória, o cérebro, voz, logins e instalação.
- `ferramentas.js`: os atalhos (portados do Router do app Android), internet e apps. Testes: `node teste-ferramentas.mjs`.
- `sw.js`: deixa o app abrir sem internet e liga o modo de várias linhas de processamento (mais rápido).
- `manifest.webmanifest`, `icone-*.png`: para instalar como app.
- `wllama/`: o motor (licença MIT, em `wllama/LICENCE`).

Para testar no computador: `python3 -m http.server 8765` dentro desta pasta e abrir `http://localhost:8765/`.
