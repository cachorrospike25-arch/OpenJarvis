# Jarvis Livre

Assistente por mensagens cuja IA roda **dentro do próprio celular**, no navegador. Não usa o Claude, não usa servidor e não precisa de chave de API.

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
5. Espere 1 ou 2 minutos e abra:
   `https://cachorrospike25-arch.github.io/OpenJarvis/web/jarvis-livre/`

Para virar app: no Chrome, menu **⋮ → Adicionar à tela inicial** (ou **Instalar app**).

## Primeiro uso

1. Crie a senha.
2. Toque em **Baixar** na faixa do alto (use Wi-Fi). Deixe a tela aberta até terminar.
3. Converse. Escreva "lembra que …" para ele guardar algo sobre você.
4. Em **Ajustes, memória e cérebro**: reescreva como ele responde, edite a memória ou troque o cérebro.

## Arquivos

- `index.html`: a tela.
- `app.js`: conversas, criptografia, memória e o cérebro.
- `sw.js`: deixa o app abrir sem internet e liga o modo de várias linhas de processamento (mais rápido).
- `manifest.webmanifest`, `icone-*.png`: para instalar como app.
- `wllama/`: o motor (licença MIT, em `wllama/LICENCE`).

Para testar no computador: `python3 -m http.server 8765` dentro desta pasta e abrir `http://localhost:8765/`.
