#!/usr/bin/env bash
# Instalador do Jarvis Pessoal (Linux e Mac).
#
# Um arquivo só: instala tudo, guarda a chave do Claude com segurança e deixa
# o Jarvis ouvindo em segundo plano, ligando sozinho junto com o computador.
#
#   bash instalar-jarvis.sh                 instala e liga
#   bash instalar-jarvis.sh --sem-servico   instala sem ligar em segundo plano
#   bash instalar-jarvis.sh --desinstalar   desliga e remove o segundo plano
#
# Depois, para controlar:  jarvis-pessoal parar | iniciar | status | log | chave
set -euo pipefail

REPO_URL="https://github.com/cachorrospike25-arch/OpenJarvis.git"
REPO_BRANCH="ccr-7b4c78af-qlmd3a"
SERVICE="jarvis-pessoal"
MAC_LABEL="com.openjarvis.jarvis-pessoal"

OJ_HOME="${OPENJARVIS_HOME:-$HOME/.openjarvis}"
ENV_FILE="$OJ_HOME/jarvis.env"
BIN_DIR="$OJ_HOME/bin"
LOG_DIR="$OJ_HOME/logs"
RUNNER="$BIN_DIR/jarvis-servico"
CONTROL="$HOME/.local/bin/jarvis-pessoal"
SYSTEMD_UNIT="$HOME/.config/systemd/user/$SERVICE.service"
MAC_PLIST="$HOME/Library/LaunchAgents/$MAC_LABEL.plist"

ok()   { printf '\033[32m✔\033[0m %s\n' "$*"; }
info() { printf '\033[36m→\033[0m %s\n' "$*"; }
warn() { printf '\033[33m!\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[31m✖ %s\033[0m\n' "$*" >&2; exit 1; }

case "$(uname -s)" in
  Linux)  OS=linux ;;
  Darwin) OS=mac ;;
  *) die "Sistema não suportado por este arquivo. No Windows, use instalar-jarvis.bat." ;;
esac

MODE=instalar
for arg in "$@"; do
  case "$arg" in
    --sem-servico) MODE=sem-servico ;;
    --desinstalar) MODE=desinstalar ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) die "Opção desconhecida: $arg" ;;
  esac
done

# --------------------------------------------------------------------------
# Segundo plano: systemd (Linux) ou launchd (Mac)
# --------------------------------------------------------------------------

stop_background() {
  if [ "$OS" = linux ]; then
    systemctl --user disable --now "$SERVICE" >/dev/null 2>&1 || true
  else
    launchctl bootout "gui/$(id -u)/$MAC_LABEL" >/dev/null 2>&1 || true
  fi
}

if [ "$MODE" = desinstalar ]; then
  stop_background
  rm -f "$SYSTEMD_UNIT" "$MAC_PLIST" "$RUNNER" "$CONTROL"
  [ "$OS" = linux ] && systemctl --user daemon-reload >/dev/null 2>&1 || true
  ok "Jarvis removido do segundo plano."
  info "A chave continua em $ENV_FILE e a configuração em $OJ_HOME (apague se quiser)."
  exit 0
fi

# --------------------------------------------------------------------------
# 1. Programas do sistema: voz em português, microfone, celular
# --------------------------------------------------------------------------

info "Conferindo programas do sistema (espeak-ng, PortAudio, adb, git)…"
if [ "$OS" = linux ]; then
  missing=()
  command -v espeak-ng >/dev/null || missing+=(espeak-ng)
  command -v adb >/dev/null || missing+=(adb)
  command -v git >/dev/null || missing+=(git)
  command -v curl >/dev/null || missing+=(curl)
  { ldconfig -p 2>/dev/null || /sbin/ldconfig -p 2>/dev/null; } | grep -q libportaudio \
    || missing+=(libportaudio2)
  if [ "${#missing[@]}" -gt 0 ]; then
    if command -v apt-get >/dev/null; then
      info "Instalando ${missing[*]} (pode pedir a sua senha)…"
      { sudo apt-get update -qq && sudo apt-get install -y "${missing[@]}"; } \
        || warn "Não consegui instalar ${missing[*]}; instale depois com o apt."
    elif command -v dnf >/dev/null; then
      missing=("${missing[@]/libportaudio2/portaudio}")
      missing=("${missing[@]/adb/android-tools}")
      sudo dnf install -y "${missing[@]}" || warn "Instale depois: ${missing[*]}"
    elif command -v pacman >/dev/null; then
      missing=("${missing[@]/libportaudio2/portaudio}")
      missing=("${missing[@]/adb/android-tools}")
      sudo pacman -S --needed --noconfirm "${missing[@]}" \
        || warn "Instale depois: ${missing[*]}"
    else
      warn "Instale manualmente: ${missing[*]}"
    fi
  fi
else
  if command -v brew >/dev/null; then
    command -v espeak-ng >/dev/null || brew install espeak-ng || warn "Falhou: espeak-ng"
    command -v adb >/dev/null || brew install --cask android-platform-tools \
      || warn "Falhou: android-platform-tools"
  else
    warn "Sem Homebrew (https://brew.sh): instale espeak-ng e android-platform-tools depois."
  fi
  command -v git >/dev/null || die "Instale o git: xcode-select --install"
fi
command -v git >/dev/null || die "O git é necessário. Instale e rode de novo."
ok "Programas do sistema prontos."

# --------------------------------------------------------------------------
# 2. uv (gerenciador do Python)
# --------------------------------------------------------------------------

UV="$(command -v uv || true)"
if [ -z "$UV" ]; then
  [ -x "$HOME/.local/bin/uv" ] && UV="$HOME/.local/bin/uv"
fi
if [ -z "$UV" ]; then
  info "Instalando o uv…"
  curl -LsSf https://astral.sh/uv/install.sh | sh
  UV="$HOME/.local/bin/uv"
  [ -x "$UV" ] || UV="$HOME/.cargo/bin/uv"
fi
[ -x "$UV" ] || die "Não achei o uv depois de instalar. Abra outro terminal e rode de novo."
ok "uv: $UV"

# --------------------------------------------------------------------------
# 3. Código do Jarvis
# --------------------------------------------------------------------------

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" 2>/dev/null && pwd || true)"
if [ -n "${JARVIS_DIR:-}" ]; then
  REPO="$JARVIS_DIR"
elif [ -n "$SCRIPT_DIR" ] && [ -f "$SCRIPT_DIR/../../pyproject.toml" ] \
     && grep -qi '^name = "openjarvis"' "$SCRIPT_DIR/../../pyproject.toml"; then
  REPO="$(cd "$SCRIPT_DIR/../.." && pwd)"
else
  REPO="$HOME/OpenJarvis"
fi

if [ -d "$REPO/.git" ]; then
  info "Usando o código em $REPO"
else
  info "Baixando o Jarvis em $REPO…"
  git clone --depth 1 -b "$REPO_BRANCH" "$REPO_URL" "$REPO"
fi

info "Instalando ouvido, voz e Claude (a primeira vez demora alguns minutos)…"
(cd "$REPO" && "$UV" sync --extra speech --extra voice --extra inference-cloud)
ok "Jarvis instalado."

JARVIS=("$UV" run --project "$REPO" jarvis)

# --------------------------------------------------------------------------
# 4. Configuração do Jarvis Pessoal
# --------------------------------------------------------------------------

mkdir -p "$OJ_HOME" "$BIN_DIR" "$LOG_DIR"
CONFIG="$OJ_HOME/config.toml"
if [ -f "$CONFIG" ] && grep -q "Você é o Jarvis" "$CONFIG"; then
  ok "Configuração do Jarvis Pessoal já existe (mantida)."
else
  if [ -f "$CONFIG" ]; then
    backup="$CONFIG.antes-do-jarvis-$(date +%Y%m%d-%H%M%S)"
    cp "$CONFIG" "$backup"
    info "Sua configuração anterior foi guardada em $backup"
  fi
  OPENJARVIS_HOME="$OJ_HOME" "${JARVIS[@]}" init --preset jarvis-pessoal --force \
    --no-download --no-scan >/dev/null
  ok "Configuração do Jarvis Pessoal instalada."
fi

# --------------------------------------------------------------------------
# 5. Chave do Claude (fica só no seu computador, legível só por você)
# --------------------------------------------------------------------------

key_saved() { [ -f "$ENV_FILE" ] && grep -q '^ANTHROPIC_API_KEY=sk-ant-' "$ENV_FILE"; }

save_key() {
  local key="$1"
  umask 077
  touch "$ENV_FILE"
  chmod 600 "$ENV_FILE"
  grep -v '^ANTHROPIC_API_KEY=' "$ENV_FILE" > "$ENV_FILE.tmp" || true
  printf 'ANTHROPIC_API_KEY=%s\n' "$key" >> "$ENV_FILE.tmp"
  mv "$ENV_FILE.tmp" "$ENV_FILE"
  chmod 600 "$ENV_FILE"
}

if key_saved; then
  ok "Chave do Claude já guardada."
elif [[ "${ANTHROPIC_API_KEY:-}" == sk-ant-* ]]; then
  save_key "$ANTHROPIC_API_KEY"
  ok "Chave do Claude guardada a partir do ambiente."
else
  echo
  echo "Cole a sua chave do Claude (começa com sk-ant-; gere em"
  echo "https://console.anthropic.com/settings/keys). Ela não aparece na tela."
  while true; do
    read -rsp "Chave: " key </dev/tty; echo
    key="$(printf '%s' "$key" | tr -d '[:space:]')"
    [[ "$key" == sk-ant-* ]] && break
    warn "Isso não parece uma chave do Claude (deve começar com sk-ant-). Tente de novo."
  done
  save_key "$key"
  unset key
  ok "Chave guardada em $ENV_FILE (só o seu usuário lê)."
fi

# --------------------------------------------------------------------------
# 6. O que roda em segundo plano
# --------------------------------------------------------------------------

cat > "$RUNNER" <<EOF
#!/usr/bin/env bash
# Gerado por instalar-jarvis.sh: liga o Jarvis ouvindo, com a chave e o log.
LOG="$LOG_DIR/jarvis-pessoal.log"
mkdir -p "$LOG_DIR"
# Log com no máximo ~5 MB: guarda o anterior e começa outro.
if [ -f "\$LOG" ] && [ "\$(wc -c < "\$LOG")" -gt 5000000 ]; then mv "\$LOG" "\$LOG.1"; fi
exec >>"\$LOG" 2>&1
echo "=== Jarvis ligado em \$(date) ==="
set -a; . "$ENV_FILE"; set +a
export OPENJARVIS_HOME="$OJ_HOME" PYTHONUNBUFFERED=1 COLUMNS=120
export PATH="$(dirname "$UV"):/usr/local/bin:/opt/homebrew/bin:/usr/bin:/bin:\$PATH"
exec "$UV" run --project "$REPO" jarvis escutar
EOF
chmod 700 "$RUNNER"

mkdir -p "$(dirname "$CONTROL")"
cat > "$CONTROL" <<EOF
#!/usr/bin/env bash
# Controle do Jarvis em segundo plano. Gerado por instalar-jarvis.sh.
OS="$OS"
LOG="$LOG_DIR/jarvis-pessoal.log"
case "\${1:-status}" in
  iniciar|start)
    if [ "\$OS" = linux ]; then systemctl --user restart $SERVICE
    else launchctl bootout "gui/\$(id -u)/$MAC_LABEL" 2>/dev/null
         launchctl bootstrap "gui/\$(id -u)" "$MAC_PLIST"; fi
    echo "Jarvis ligado. Diga: Jarvis, …" ;;
  parar|stop)
    if [ "\$OS" = linux ]; then systemctl --user stop $SERVICE
    else launchctl bootout "gui/\$(id -u)/$MAC_LABEL" 2>/dev/null; fi
    echo "Jarvis desligado até você rodar 'jarvis-pessoal iniciar' ou reiniciar o computador." ;;
  reiniciar|restart) "\$0" parar; "\$0" iniciar ;;
  status)
    if [ "\$OS" = linux ]; then systemctl --user --no-pager status $SERVICE | head -5
    else launchctl print "gui/\$(id -u)/$MAC_LABEL" 2>/dev/null | grep -E "state|pid" || echo "desligado"; fi ;;
  log|logs) tail -n 40 -f "\$LOG" ;;
  chave)
    read -rsp "Nova chave do Claude: " k </dev/tty; echo
    case "\$k" in sk-ant-*) ;; *) echo "Chave inválida."; exit 1 ;; esac
    umask 077; grep -v '^ANTHROPIC_API_KEY=' "$ENV_FILE" > "$ENV_FILE.tmp" || true
    printf 'ANTHROPIC_API_KEY=%s\n' "\$k" >> "$ENV_FILE.tmp"; mv "$ENV_FILE.tmp" "$ENV_FILE"
    chmod 600 "$ENV_FILE"; "\$0" reiniciar ;;
  conversar|teclado)
    set -a; . "$ENV_FILE"; set +a
    OPENJARVIS_HOME="$OJ_HOME" exec "$UV" run --project "$REPO" jarvis escutar --teclado --mudo ;;
  desinstalar) bash "$REPO/scripts/jarvis-pessoal/instalar-jarvis.sh" --desinstalar ;;
  *) echo "Uso: jarvis-pessoal iniciar | parar | reiniciar | status | log | chave | conversar | desinstalar" ;;
esac
EOF
chmod 755 "$CONTROL"
ok "Comando 'jarvis-pessoal' criado em $CONTROL"

if [ "$MODE" = sem-servico ]; then
  ok "Instalado. Para ligar agora sem segundo plano: $RUNNER (ou jarvis-pessoal conversar)"
  exit 0
fi

if [ "$OS" = linux ]; then
  command -v systemctl >/dev/null || die "Sem systemd: rode '$RUNNER &' no início da sessão."
  mkdir -p "$(dirname "$SYSTEMD_UNIT")"
  cat > "$SYSTEMD_UNIT" <<EOF
[Unit]
Description=Jarvis Pessoal (assistente de voz)
After=pipewire.service pipewire-pulse.service pulseaudio.service sound.target
StartLimitIntervalSec=300
StartLimitBurst=5

[Service]
Type=simple
ExecStart=$RUNNER
# "Jarvis, encerrar" sai normalmente e não religa; se travar, religa sozinho.
Restart=on-failure
RestartSec=10

[Install]
WantedBy=default.target
EOF
  systemctl --user daemon-reload
  systemctl --user enable --now "$SERVICE" >/dev/null
else
  mkdir -p "$(dirname "$MAC_PLIST")"
  cat > "$MAC_PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$MAC_LABEL</string>
  <key>ProgramArguments</key><array><string>$RUNNER</string></array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><dict><key>SuccessfulExit</key><false/></dict>
  <key>ThrottleInterval</key><integer>10</integer>
  <key>ProcessType</key><string>Interactive</string>
</dict>
</plist>
EOF
  launchctl bootout "gui/$(id -u)/$MAC_LABEL" >/dev/null 2>&1 || true
  launchctl bootstrap "gui/$(id -u)" "$MAC_PLIST"
  warn "No Mac, na primeira vez aceite o pedido de acesso ao Microfone."
fi

case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *)
  warn "Abra um terminal novo (ou rode: export PATH=\"\$HOME/.local/bin:\$PATH\") para usar 'jarvis-pessoal'." ;;
esac

cat <<EOF

$(ok "Pronto! O Jarvis está ouvindo em segundo plano e liga junto com o computador.")

  Fale:     "Jarvis, que horas são?"   ·   "Jarvis, lê minhas notificações"
            "Jarvis, liga pra mãe"     ·   "Jarvis, abre o Spotify"
  Desligar: "Jarvis, encerrar"  ou  jarvis-pessoal parar
  Ver o que ele ouviu e respondeu:  jarvis-pessoal log

  A primeira resposta demora ~1 minuto (ele baixa os modelos de voz).
  O celular: ative a depuração USB e conecte o cabo (guia: docs/user-guide/jarvis-pessoal.md).
EOF
