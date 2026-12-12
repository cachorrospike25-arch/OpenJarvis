#!/usr/bin/env bash
# Baixa o cérebro Leve compacto (Qwen3.5 0.8B Q3_K_S, para o APK ficar abaixo de 500 MB) e a voz em português para dentro do APK.
# Depois: gradle assembleRelease -Pembutir
set -euo pipefail
cd "$(dirname "$0")/.."
dest=embutido/ia
mkdir -p "$dest"

baixar() { # url arquivo sha256
  local url=$1 nome=$2 sha=$3
  if [ -f "$dest/$nome" ] && echo "$sha  $dest/$nome" | sha256sum -c --quiet 2>/dev/null; then
    echo "ok: $nome"; return
  fi
  echo "baixando $nome…"
  curl -fL --retry 4 -o "$dest/$nome.part" "$url"
  echo "$sha  $dest/$nome.part" | sha256sum -c --quiet
  mv "$dest/$nome.part" "$dest/$nome"
}

baixar https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q3_K_S.gguf \
  Qwen3.5-0.8B-Q3_K_S.gguf 4649ee78ff7cbad4e9fe4c0bab3b73a7c70096b51e36ef299469b08989a93c39
baixar https://alphacephei.com/vosk/models/vosk-model-small-pt-0.3.zip \
  vosk-model-small-pt-0.3.zip 6e1ce909032e1afa7a88e68a3d628ecafff302bdf195befab308826c395e93b7
ls -l "$dest"
