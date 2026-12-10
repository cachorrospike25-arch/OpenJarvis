#!/usr/bin/env bash
# Gera as falas usadas pelo WakeWordTest (app/src/test/resources/audio/).
# Usa as vozes abertas do Piper (rhasspy/piper-voices). Os arquivos gerados
# ficam fora do git (.gitignore): rode este script antes de "gradle test" se
# quiser o teste com fala de verdade; sem eles, essa parte do teste é pulada.
set -euo pipefail

AQUI="$(cd "$(dirname "$0")/.." && pwd)"
TMP="${TMPDIR:-/tmp}/jarvis-audios-teste"
SAIDA="$AQUI/app/src/test/resources/audio"
mkdir -p "$TMP/vozes" "$SAIDA"

BASE="https://huggingface.co/rhasspy/piper-voices/resolve/main"
VOZES=(
  "pt/pt_BR/faber/medium/pt_BR-faber-medium.onnx"
  "en/en_US/lessac/medium/en_US-lessac-medium.onnx"
)
for v in "${VOZES[@]}"; do
  f="$(basename "$v")"
  for ext in "" ".json"; do
    [ -s "$TMP/vozes/$f$ext" ] || curl -fL --retry 3 -o "$TMP/vozes/$f$ext" "$BASE/$v$ext"
  done
done

if [ ! -x "$TMP/venv/bin/python" ]; then
  python3 -m venv "$TMP/venv"
  "$TMP/venv/bin/pip" install -q piper-tts numpy scipy
fi

cat > "$TMP/gerar.py" <<'PY'
import sys, wave
import numpy as np
from scipy.signal import resample_poly
from piper import PiperVoice

vozes, saida = sys.argv[1], sys.argv[2]
pt = PiperVoice.load(f"{vozes}/pt_BR-faber-medium.onnx")
en = PiperVoice.load(f"{vozes}/en_US-lessac-medium.onnx")

def falar(voz, texto, nome):
    partes = list(voz.synthesize(texto))
    audio = np.concatenate([p.audio_int16_array for p in partes]).astype(np.float32)
    a16 = resample_poly(audio, 16000, partes[0].sample_rate).astype(np.int16)
    folga = np.zeros(16000, dtype=np.int16)  # 1 s antes e depois
    a16 = np.concatenate([folga, a16, folga])
    with wave.open(f"{saida}/{nome}.wav", "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000)
        w.writeframes(a16.tobytes())
    print(nome, round(len(a16) / 16000, 2), "s")

falar(en, "Hey Jarvis!", "hey_jarvis_en")
falar(pt, "Ei, Jarvis!", "ei_jarvis_pt")
falar(pt, "Que horas são?", "que_horas")
falar(pt, "Liga a lanterna, por favor.", "lanterna")
falar(pt, "Bom dia, hoje vai chover na cidade?", "neutro")
falar(pt, "Sim, pode ligar.", "sim")
falar(pt, "Jarvis, que horas são?", "jarvis_que_horas")
falar(pt, "Ei Jarvis, que horas são?", "ei_jarvis_que_horas")
falar(pt, "O jardim do vizinho está bonito, e o Jair saiu cedo para trabalhar no centro.", "neutro2")
PY

"$TMP/venv/bin/python" -I "$TMP/gerar.py" "$TMP/vozes" "$SAIDA"
echo "Pronto: $SAIDA"
