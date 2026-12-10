#!/data/data/com.termux/files/usr/bin/bash
# Instalador do Jarvis no celular (Android, dentro do Termux).
#
# No Termux, cole:
#   curl -fsSL https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/scripts/jarvis-celular/instalar-jarvis-celular.sh | bash
#
# Faz tudo: instala Python e Termux:API, baixa o Jarvis, guarda a chave do
# Claude (só neste celular), cria o comando `jarvis`, liga o Jarvis em segundo
# plano e deixa ele voltar sozinho quando o celular reinicia (Termux:Boot).
#
#   --sem-iniciar   instala sem ligar agora
#   --desinstalar   remove tudo
set -u

RAW="${JARVIS_RAW:-https://raw.githubusercontent.com/cachorrospike25-arch/OpenJarvis/ccr-7b4c78af-qlmd3a/scripts/jarvis-celular}"
PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
DIR="${JARVIS_HOME:-$HOME/.jarvis-celular}"
BIN="$PREFIX/bin/jarvis"
BOOT="$HOME/.termux/boot/jarvis"
ATALHOS="$HOME/.shortcuts"

passo() { printf '\n\033[1;36m==> %s\033[0m\n' "$1"; }
aviso() { printf '\033[1;33m!  %s\033[0m\n' "$1"; }
falha() { printf '\033[1;31mx  %s\033[0m\n' "$1"; exit 1; }

INICIAR=1
for arg in "$@"; do
  case "$arg" in
    --sem-iniciar) INICIAR=0 ;;
    --desinstalar)
      [ -x "$BIN" ] && "$BIN" parar >/dev/null 2>&1
      rm -rf "$DIR" "$BIN" "$BOOT" "$ATALHOS/Jarvis" "$ATALHOS/tasks/Falar com Jarvis" \
             "$ATALHOS/tasks/Ligar Jarvis" "$ATALHOS/tasks/Desligar Jarvis"
      echo "Jarvis removido."
      exit 0 ;;
    *) falha "Opção desconhecida: $arg" ;;
  esac
done

case "$PREFIX" in
  */com.termux/*) ;;
  *) [ -n "${JARVIS_TESTE:-}" ] || falha "Rode este instalador dentro do app Termux, no Android." ;;
esac

passo "1/5 Instalando Python e Termux:API (pode levar alguns minutos)"
if [ -z "${JARVIS_TESTE:-}" ]; then
  yes | pkg update >/dev/null 2>&1 || aviso "pkg update falhou; seguindo mesmo assim."
  pkg install -y python termux-api curl || falha "Não consegui instalar os pacotes. Confira a internet e rode de novo."
fi

passo "2/5 Baixando o Jarvis"
mkdir -p "$DIR/bin"
AQUI="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" 2>/dev/null && pwd || true)"
if [ -n "$AQUI" ] && [ -f "$AQUI/jarvis_celular.py" ]; then
  cp "$AQUI/jarvis_celular.py" "$DIR/jarvis_celular.py"
else
  curl -fsSL "$RAW/jarvis_celular.py" -o "$DIR/jarvis_celular.py.novo" \
    || falha "Não consegui baixar o Jarvis. Confira a internet e rode de novo."
  mv "$DIR/jarvis_celular.py.novo" "$DIR/jarvis_celular.py"
fi
python3 -m py_compile "$DIR/jarvis_celular.py" 2>/dev/null || falha "O arquivo baixado veio quebrado; rode de novo."

passo "3/5 Conferindo o app Termux:API"
if timeout 15 termux-battery-status >/dev/null 2>&1; then
  echo "Termux:API respondendo."
else
  aviso "O app Termux:API não respondeu. Instale pelo F-Droid (o mesmo lugar do Termux),"
  aviso "abra uma vez e depois rode: jarvis permissoes"
fi

passo "4/5 Chave do Claude"
ENV="$DIR/env"
TEM_CHAVE=0
grep -q '^ANTHROPIC_API_KEY=sk-ant-' "$ENV" 2>/dev/null && TEM_CHAVE=1
pedir_chave() {
  echo "Crie a chave em https://console.anthropic.com/settings/keys"
  echo "Copie, volte aqui, toque e segure na tela > Colar > Enter."
  echo "(A chave não aparece enquanto você cola. Ela fica só neste celular.)"
  local chave=""
  for _ in 1 2 3; do
    printf 'Chave: '
    IFS= read -rs chave </dev/tty || true
    echo
    chave="$(printf '%s' "$chave" | tr -d '[:space:]')"
    case "$chave" in
      sk-ant-*) break ;;
      *) aviso "Isso não parece uma chave do Claude (começa com sk-ant-). Tente de novo."; chave="" ;;
    esac
  done
  [ -n "$chave" ] || return 1
  umask 077
  grep -v '^ANTHROPIC_API_KEY=' "$ENV" 2>/dev/null > "$ENV.novo" || true
  printf 'ANTHROPIC_API_KEY=%s\n' "$chave" >> "$ENV.novo"
  mv "$ENV.novo" "$ENV"
  chmod 600 "$ENV"
  echo "Chave guardada."
}
if [ "$TEM_CHAVE" = 1 ]; then
  echo "Já existe uma chave guardada (para trocar: jarvis chave)."
elif [ -n "${JARVIS_TESTE:-}" ] && [ -z "${JARVIS_CHAVE_TESTE:-}" ]; then
  echo "(teste: pulando a chave)"
else
  if [ -n "${JARVIS_CHAVE_TESTE:-}" ]; then
    umask 077; printf 'ANTHROPIC_API_KEY=%s\n' "$JARVIS_CHAVE_TESTE" > "$ENV"; chmod 600 "$ENV"
  else
    pedir_chave || aviso "Sem chave por enquanto. Depois rode: jarvis chave"
  fi
fi

passo "5/5 Comando 'jarvis', segundo plano e atalhos"

# Watchdog: keeps Jarvis running, restarts it if it crashes, stops on "encerrar".
cat > "$DIR/bin/servico" <<EOF
#!$PREFIX/bin/bash
DIR="$DIR"
export JARVIS_HOME="\$DIR"
LOG="\$DIR/jarvis.log"
falhas=0
while true; do
  if [ -f "\$LOG" ] && [ "\$(wc -c < "\$LOG")" -gt 2000000 ]; then
    mv "\$LOG" "\$LOG.1"
  fi
  inicio=\$(date +%s)
  python3 -u "\$DIR/jarvis_celular.py" >> "\$LOG" 2>&1
  codigo=\$?
  [ "\$codigo" -eq 0 ] && break
  if [ \$((\$(date +%s) - inicio)) -lt 30 ]; then falhas=\$((falhas + 1)); else falhas=0; fi
  if [ "\$falhas" -ge 5 ]; then
    echo "\$(date +%T) Jarvis caiu 5 vezes seguidas; parei. Veja: jarvis log" >> "\$LOG"
    termux-notification --id jarvis --title "Jarvis parou" --content "Abra o Termux e rode: jarvis log" >/dev/null 2>&1
    break
  fi
  sleep 5
done
rm -f "\$DIR/pid"
termux-notification-remove jarvis >/dev/null 2>&1
termux-wake-unlock >/dev/null 2>&1
EOF
chmod 700 "$DIR/bin/servico"

cat > "$BIN" <<EOF
#!$PREFIX/bin/bash
# jarvis: liga, desliga e configura o Jarvis do celular.
DIR="$DIR"
RAW="$RAW"
export JARVIS_HOME="\$DIR"
rodando() { [ -f "\$DIR/pid" ] && kill -0 "\$(cat "\$DIR/pid")" 2>/dev/null; }
parar() {
  if rodando; then kill "\$(cat "\$DIR/pid")" 2>/dev/null; fi
  pkill -f "\$DIR/jarvis_celular.py" 2>/dev/null
  rm -f "\$DIR/pid"
  termux-notification-remove jarvis >/dev/null 2>&1
  termux-wake-unlock >/dev/null 2>&1
}
iniciar() {
  if rodando; then echo "O Jarvis já está ligado."; return; fi
  if ! grep -q '^ANTHROPIC_API_KEY=.' "\$DIR/env" 2>/dev/null; then
    echo "Falta a chave do Claude. Rode: jarvis chave"; return 1
  fi
  termux-wake-lock >/dev/null 2>&1
  nohup "\$DIR/bin/servico" >/dev/null 2>&1 &
  echo \$! > "\$DIR/pid"
  termux-notification --id jarvis --ongoing --title "Jarvis ouvindo" \\
    --content "Diga: Jarvis, ..." --button1 "Desligar" --button1-action "jarvis parar" >/dev/null 2>&1
  echo "Jarvis ligado em segundo plano. Diga: \"Jarvis, que horas são?\""
}
case "\${1:-ajuda}" in
  iniciar|ligar) iniciar ;;
  parar|desligar) parar; echo "Jarvis desligado." ;;
  reiniciar) parar; sleep 1; iniciar ;;
  status) if rodando; then echo "Ligado (pid \$(cat "\$DIR/pid"))."; else echo "Desligado."; fi ;;
  log) tail -n "\${2:-40}" "\$DIR/jarvis.log" 2>/dev/null || echo "Ainda não há log." ;;
  falar)
    # Um microfone só: pausa o modo sempre-ouvindo durante o pedido.
    ligado=0; if rodando; then ligado=1; parar; fi
    python3 -u "\$DIR/jarvis_celular.py" --uma-vez
    if [ "\$ligado" = 1 ]; then iniciar >/dev/null; fi ;;
  teclado|conversar) python3 -u "\$DIR/jarvis_celular.py" --teclado ;;
  chave)
    echo "Cole a chave do Claude (começa com sk-ant-; não aparece na tela) e Enter:"
    IFS= read -rs chave; echo
    chave="\$(printf '%s' "\$chave" | tr -d '[:space:]')"
    case "\$chave" in sk-ant-*) ;; *) echo "Isso não parece uma chave do Claude."; exit 1 ;; esac
    umask 077
    { grep -v '^ANTHROPIC_API_KEY=' "\$DIR/env" 2>/dev/null; printf 'ANTHROPIC_API_KEY=%s\n' "\$chave"; } > "\$DIR/env.novo"
    mv "\$DIR/env.novo" "\$DIR/env"; chmod 600 "\$DIR/env"
    echo "Chave guardada."; if rodando; then parar; iniciar; fi ;;
  permissoes)
    echo "O Android vai pedir as permissões; toque em Permitir em cada uma."
    termux-battery-status >/dev/null
    termux-contact-list >/dev/null
    termux-sms-list -l 1 >/dev/null
    termux-call-log -l 1 >/dev/null
    termux-notification-list >/dev/null
    termux-location -p network -r once >/dev/null
    echo "Agora diga algo para testar o microfone:"
    termux-speech-to-text
    echo "Para ler notificações: Configurações > Apps > Acesso especial > Acesso a notificações > Termux:API." ;;
  atualizar)
    curl -fsSL "\$RAW/jarvis_celular.py" -o "\$DIR/jarvis_celular.py.novo" \\
      && python3 -m py_compile "\$DIR/jarvis_celular.py.novo" \\
      && mv "\$DIR/jarvis_celular.py.novo" "\$DIR/jarvis_celular.py" \\
      && echo "Atualizado." && if rodando; then parar; iniciar; fi ;;
  desinstalar)
    curl -fsSL "\$RAW/instalar-jarvis-celular.sh" | bash -s -- --desinstalar ;;
  *)
    cat <<'AJUDA'
jarvis ligar        liga em segundo plano (fica ouvindo "Jarvis, ...")
jarvis desligar     desliga
jarvis status       mostra se está ligado
jarvis falar        um pedido agora, sem dizer "Jarvis"
jarvis teclado      conversar digitando
jarvis log          últimas linhas do registro
jarvis chave        trocar a chave do Claude
jarvis permissoes   pedir de novo as permissões do Android
jarvis atualizar    baixar a versão nova
jarvis desinstalar  remover tudo
AJUDA
    ;;
esac
EOF
chmod 755 "$BIN"

# Termux:Boot: liga o Jarvis quando o celular reinicia.
mkdir -p "$(dirname "$BOOT")"
cat > "$BOOT" <<EOF
#!$PREFIX/bin/bash
termux-wake-lock
sleep 20
"$BIN" ligar
EOF
chmod 700 "$BOOT"

# Termux:Widget: atalhos na tela inicial.
mkdir -p "$ATALHOS/tasks"
printf '#!%s/bin/bash\n"%s" falar\n' "$PREFIX" "$BIN" > "$ATALHOS/tasks/Falar com Jarvis"
printf '#!%s/bin/bash\n"%s" ligar\n' "$PREFIX" "$BIN" > "$ATALHOS/tasks/Ligar Jarvis"
printf '#!%s/bin/bash\n"%s" desligar\n' "$PREFIX" "$BIN" > "$ATALHOS/tasks/Desligar Jarvis"
printf '#!%s/bin/bash\n"%s" teclado\n' "$PREFIX" "$BIN" > "$ATALHOS/Jarvis"
chmod 700 "$ATALHOS/tasks/"* "$ATALHOS/Jarvis"

if [ "$INICIAR" = 1 ] && grep -q '^ANTHROPIC_API_KEY=.' "$ENV" 2>/dev/null; then
  "$BIN" ligar
fi

cat <<EOF

Pronto! Comandos: digite  jarvis  para ver a lista.
- Para o Jarvis voltar sozinho quando o celular reiniciar: instale o app
  Termux:Boot (F-Droid) e abra ele uma vez.
- Atalhos na tela: instale o Termux:Widget (F-Droid) e arraste o widget.
- Nas configurações do Android, tire o Termux e o Termux:API da
  otimização de bateria, senão o Android desliga o Jarvis.
EOF
