#!/usr/bin/env python3
"""Jarvis no celular: assistente de voz que roda dentro do Android (Termux).

Fica ouvindo; quando você diz "Jarvis", responde em voz alta usando o Claude
e cuida do celular pelo Termux:API (ligações, SMS, WhatsApp, notificações,
contatos, apps, lanterna, volume, localização) e das redes sociais (abre a
postagem pronta no X, Telegram ou no menu Compartilhar).

Só usa a biblioteca padrão do Python: no Termux, o SDK oficial da Anthropic
depende de pacotes compilados (pydantic-core) que não têm versão pronta para
Android, então este arquivo fala direto com a API de mensagens por HTTPS.

Uso:
    python jarvis_celular.py            ouvir e falar (o normal)
    python jarvis_celular.py --uma-vez  ouvir um pedido já (atalho na tela)
    python jarvis_celular.py --teclado  digitar e ler (teste sem microfone)

Configuração em ~/.jarvis-celular/env (ANTHROPIC_API_KEY=...), criada pelo
instalador. Opcional: JARVIS_MODELO, JARVIS_PALAVRA, JARVIS_JANELA.
"""

# ruff: noqa: E501  (the TOOLS table reads better one tool per line)
from __future__ import annotations

import datetime as _dt
import json
import os
import re
import subprocess
import sys
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Callable, Optional

HOME = Path(os.environ.get("JARVIS_HOME", Path.home() / ".jarvis-celular"))
API_URL = os.environ.get("JARVIS_API_URL", "https://api.anthropic.com/v1/messages")
API_VERSION = "2026-10-21"
FALLBACK_BETA = "server-side-fallback-2026-07-01"
MODEL = os.environ.get("JARVIS_MODELO", "claude-opus-5-5")
FOLLOW_UP_SECONDS = float(os.environ.get("JARVIS_JANELA", "10"))
MAX_TOOL_ROUNDS = 8
MAX_SESSION_MESSAGES = 40
WEEKDAYS = ("segunda", "terça", "quarta", "quinta", "sexta", "sábado", "domingo")

SYSTEM_PROMPT = """\
Você é o Jarvis, o assistente pessoal do usuário, rodando no celular Android \
dele e movido pelo Claude da Anthropic. Fale português do Brasil, com educação, \
calma e um toque de bom humor. Suas respostas são faladas em voz alta: use de \
uma a três frases curtas, sem markdown, sem listas, sem emojis e sem links.

Você controla o celular com as ferramentas. Para falar com alguém pelo nome, \
procure o número com buscar_contato antes. Números brasileiros levam +55 e DDD. \
Antes de ligar, mandar SMS ou publicar, o sistema pede a confirmação do usuário; \
se ele recusar, não insista. Para notícias, clima e fatos atuais use a busca na \
web. Nunca invente o resultado de uma ferramenta. Se algo falhar, diga em uma \
frase o que aconteceu e como resolver."""

# Friendly app names -> a link that opens the app (works without root or adb).
APP_LINKS: dict[str, str] = {
    "whatsapp": "https://wa.me/",
    "instagram": "https://www.instagram.com/",
    "facebook": "https://www.facebook.com/",
    "tiktok": "https://www.tiktok.com/",
    "x": "https://x.com/",
    "twitter": "https://x.com/",
    "youtube": "https://www.youtube.com/",
    "spotify": "spotify:",
    "telegram": "tg://",
    "maps": "geo:0,0",
    "mapa": "geo:0,0",
    "gmail": "mailto:",
    "email": "mailto:",
    "linkedin": "https://www.linkedin.com/",
    "netflix": "https://www.netflix.com/",
    "uber": "https://m.uber.com/",
    "ifood": "https://www.ifood.com.br/",
    "chrome": "https://www.google.com/",
    "navegador": "https://www.google.com/",
    "claude": "https://claude.ai/",
}

# ---------------------------------------------------------------------------
# Small text helpers
# ---------------------------------------------------------------------------


def fold(text: str) -> str:
    """Lowercase and strip accents."""
    decomposed = unicodedata.normalize("NFKD", text)
    return "".join(c for c in decomposed if not unicodedata.combining(c)).lower()


_WAKE_SPELLINGS = (
    "jarvis",
    "jarbas",
    "jarvas",
    "jarves",
    "jarviz",
    "jervis",
    "djarvis",
)
_GREETINGS = r"(?:(?:ei|ey|hey|ok|okay|oi|ola|fala|alo)[\s,]+)?"
_EDGE = " \t\n,.;:!?¡¿-–—…\"'"


def wake_pattern(word: str) -> re.Pattern[str]:
    names = {fold(word)}
    if fold(word) == "jarvis":
        names.update(_WAKE_SPELLINGS)
    alternatives = "|".join(re.escape(n) for n in sorted(names, key=len, reverse=True))
    return re.compile(rf"(?<!\w){_GREETINGS}(?:{alternatives})(?!\w)")


def match_wake_word(text: str, pattern: re.Pattern[str]) -> Optional[str]:
    """Command said with the wake word ("" if only the name), else None."""
    if not text:
        return None
    folded_chars: list[str] = []
    origin: list[int] = []
    for index, char in enumerate(text):
        for folded_char in fold(char):
            folded_chars.append(folded_char)
            origin.append(index)
    match = pattern.search("".join(folded_chars))
    if match is None:
        return None
    start, end = origin[match.start()], origin[match.end() - 1] + 1
    before = text[:start].rstrip(_EDGE).strip()
    after = text[end:].lstrip(_EDGE).rstrip()
    return f"{before} {after}".strip() if before and after else before or after


def _bare(text: str) -> str:
    return re.sub(r"\s+", " ", fold(text).strip(_EDGE))


SLEEP_PHRASES = {"obrigado", "obrigada", "valeu", "pode dormir", "nada", "esquece"}
EXIT_PHRASES = {"encerrar", "encerra", "desligar", "desliga", "pare de escutar"}
_YES = {"sim", "pode", "confirmo", "confirma", "claro", "manda", "isso", "ok", "beleza"}
_NO = {"nao", "cancela", "cancelar", "negativo", "espera", "nem"}


def is_yes(answer: Optional[str]) -> bool:
    words = re.findall(r"[a-z]+", fold(answer or ""))
    if not words or any(w in _NO for w in words):
        return False
    return words[0] in _YES or (len(words) > 1 and words[1] in _YES)


def speakable(text: str) -> str:
    text = re.sub(r"```.*?```", " ", text, flags=re.DOTALL)
    text = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", text)
    text = re.sub(r"https?://\S+", "o link", text)
    text = re.sub(r"[*_`#>|]+", "", text)
    return re.sub(r"\s+", " ", text).strip()


def normalize_number(value: Any) -> str:
    raw = str(value or "").strip()
    if not re.fullmatch(r"\+?[0-9][0-9 ().-]{2,24}", raw):
        raise ToolError(f"Número inválido: {raw!r}")
    digits = re.sub(r"\D", "", raw)
    return ("+" if raw.startswith("+") else "") + digits


class ToolError(RuntimeError):
    """A tool failed with a message fit to send back to the model."""


# ---------------------------------------------------------------------------
# Termux:API
# ---------------------------------------------------------------------------


def termux(*args: str, timeout: float = 30, stdin: Optional[str] = None) -> str:
    """Run a termux-* command (argument list, never a shell)."""
    try:
        proc = subprocess.run(
            list(args),
            input=stdin,
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
    except FileNotFoundError as exc:
        raise ToolError(
            f"{args[0]} não encontrado: rode 'pkg install termux-api' e instale "
            "o app Termux:API (F-Droid)."
        ) from exc
    except subprocess.TimeoutExpired as exc:
        raise ToolError(
            f"{args[0]} não respondeu. O app Termux:API está instalado e com permissão?"
        ) from exc
    if proc.returncode != 0:
        raise ToolError((proc.stderr or proc.stdout or f"{args[0]} falhou").strip())
    return proc.stdout


def termux_json(*args: str, timeout: float = 30) -> Any:
    out = termux(*args, timeout=timeout).strip()
    if not out:
        return []
    try:
        return json.loads(out)
    except json.JSONDecodeError as exc:
        raise ToolError(out[:300]) from exc


def open_url(url: str) -> None:
    termux("termux-open-url", url)


# ---------------------------------------------------------------------------
# Tools (Claude chooses; functions marked `confirm` ask the user first)
# ---------------------------------------------------------------------------


def _status(_: dict) -> str:
    bat = termux_json("termux-battery-status")
    charging = bat.get("plugged") not in (None, "UNPLUGGED")
    return (
        f"bateria {bat.get('percentage')}%, "
        f"{'carregando' if charging else 'na bateria'}, "
        f"temperatura {bat.get('temperature')}°C"
    )


def _notifications(args: dict) -> str:
    items = termux_json("termux-notification-list", timeout=20)
    limit = max(1, min(int(args.get("limite") or 15), 40))
    lines = []
    for item in items:
        pkg = item.get("packageName", "")
        if pkg in ("android", "com.android.systemui", "com.termux", "com.termux.api"):
            continue
        title = (item.get("title") or "").strip()
        content = (item.get("content") or "").strip()
        if title or content:
            lines.append(f"[{pkg}] {title}: {content}".rstrip(": "))
    return "\n".join(lines[:limit]) or "Nenhuma notificação."


def _contacts(args: dict) -> str:
    query = fold(str(args.get("nome", "")).strip())
    found = [
        c
        for c in termux_json("termux-contact-list", timeout=30)
        if query and query in fold(c.get("name", ""))
    ][:10]
    if not found:
        return "Nenhum contato encontrado."
    return "\n".join(f"{c.get('name')}: {c.get('number')}" for c in found)


def _read_sms(args: dict) -> str:
    limit = max(1, min(int(args.get("limite") or 5), 20))
    msgs = termux_json("termux-sms-list", "-l", str(limit), "-t", "inbox")
    if not msgs:
        return "Nenhum SMS."
    return "\n".join(
        f"{m.get('received', '')} de {m.get('number', '?')}: {m.get('body', '')}"
        for m in msgs
    )


def _call(args: dict) -> str:
    number = normalize_number(args.get("numero"))
    termux("termux-telephony-call", number)
    return f"Ligando para {number}."


def _send_sms(args: dict) -> str:
    number = normalize_number(args.get("numero"))
    text = str(args.get("texto", "")).strip()
    if not text:
        raise ToolError("Mensagem vazia.")
    termux("termux-sms-send", "-n", number, text)
    return f"SMS enviado para {number}."


def _whatsapp(args: dict) -> str:
    number = normalize_number(args.get("numero")).lstrip("+")
    text = str(args.get("texto", ""))
    url = f"https://wa.me/{number}"
    if text:
        url += "?text=" + urllib.parse.quote(text, safe="")
    open_url(url)
    return "Conversa do WhatsApp aberta com a mensagem; falta tocar em enviar."


def _post(args: dict) -> str:
    network = fold(str(args.get("rede", "")).strip())
    text = str(args.get("texto", "")).strip()
    if not text:
        raise ToolError("Texto vazio.")
    quoted = urllib.parse.quote(text, safe="")
    if network in ("x", "twitter"):
        open_url(f"https://x.com/intent/post?text={quoted}")
    elif network == "telegram":
        open_url(f"tg://msg?text={quoted}")
    elif network == "whatsapp":
        open_url(f"https://wa.me/?text={quoted}")
    else:
        # Instagram, Facebook, LinkedIn, TikTok...: Android's share menu.
        termux("termux-share", "-a", "send", "-c", "text/plain", stdin=text)
        return "Abri o menu Compartilhar com o texto; escolha a rede e publique."
    return f"Postagem aberta no {network} com o texto; falta tocar em publicar."


def _open(args: dict) -> str:
    target = str(args.get("app_ou_link", "")).strip()
    link = APP_LINKS.get(fold(target))
    if link is None:
        if re.match(r"^https?://\S+$", target):
            link = target
        else:
            link = "https://www.google.com/search?q=" + urllib.parse.quote(target)
    open_url(link)
    return f"Abri {target}."


def _navigate(args: dict) -> str:
    destination = str(args.get("destino", "")).strip()
    if not destination:
        raise ToolError("Falta o destino.")
    open_url("google.navigation:q=" + urllib.parse.quote(destination, safe=""))
    return f"Rota para {destination} aberta."


def _torch(args: dict) -> str:
    on = bool(args.get("ligar", True))
    termux("termux-torch", "on" if on else "off")
    return "Lanterna ligada." if on else "Lanterna desligada."


def _volume(args: dict) -> str:
    stream = str(args.get("tipo") or "music")
    if stream not in ("music", "ring", "alarm", "notification", "call", "system"):
        raise ToolError("Tipo de volume inválido.")
    level = max(0, min(int(args.get("nivel", 7)), 15))
    termux("termux-volume", stream, str(level))
    return f"Volume de {stream} em {level}."


def _alarm(args: dict) -> str:
    hour, minute = int(args.get("hora", -1)), int(args.get("minuto", 0) or 0)
    if not (0 <= hour <= 23 and 0 <= minute <= 59):
        raise ToolError("Horário inválido.")
    label = str(args.get("nome") or "Jarvis")
    try:
        termux(
            "am", "start", "-a", "android.intent.action.SET_ALARM",
            "--ei", "android.intent.extra.alarm.HOUR", str(hour),
            "--ei", "android.intent.extra.alarm.MINUTES", str(minute),
            "--es", "android.intent.extra.alarm.MESSAGE", label,
        )  # fmt: skip
    except ToolError as exc:
        raise ToolError(f"Não consegui abrir o relógio ({exc}).") from exc
    return f"Relógio aberto com alarme às {hour:02d}:{minute:02d}; confirme na tela."


def _location(_: dict) -> str:
    loc = termux_json("termux-location", "-p", "network", "-r", "once", timeout=40)
    if not loc:
        return "Localização indisponível (ative a localização)."
    return f"latitude {loc.get('latitude')}, longitude {loc.get('longitude')}"


def _schema(props: dict, required: list[str] | None = None) -> dict:
    return {"type": "object", "properties": props, "required": required or []}


_S = {"type": "string"}
_I = {"type": "integer"}

# name -> (function, needs confirmation, description, input schema)
TOOLS: dict[str, tuple[Callable[[dict], str], bool, str, dict]] = {
    "status_celular": (_status, False, "Bateria e carga do celular.", _schema({})),
    "ler_notificacoes": (
        _notifications, False,
        "Lê as notificações recentes (WhatsApp, Instagram, e-mail...).",
        _schema({"limite": _I}),
    ),
    "buscar_contato": (
        _contacts, False, "Procura um contato pelo nome e devolve o número.",
        _schema({"nome": _S}, ["nome"]),
    ),
    "ler_sms": (_read_sms, False, "Lê os SMS recebidos.", _schema({"limite": _I})),
    "ligar": (_call, True, "Faz uma ligação.", _schema({"numero": _S}, ["numero"])),
    "enviar_sms": (
        _send_sms, True, "Envia um SMS de verdade.",
        _schema({"numero": _S, "texto": _S}, ["numero", "texto"]),
    ),
    "mensagem_whatsapp": (
        _whatsapp, False,
        "Abre o WhatsApp na conversa com o número, com a mensagem escrita "
        "(o usuário toca em enviar).",
        _schema({"numero": _S, "texto": _S}, ["numero"]),
    ),
    "postar": (
        _post, True,
        "Abre a postagem pronta: rede 'x', 'telegram', 'whatsapp' ou outra "
        "(Instagram, Facebook, LinkedIn: abre o menu Compartilhar).",
        _schema({"rede": _S, "texto": _S}, ["rede", "texto"]),
    ),
    "abrir": (
        _open, False, "Abre um app pelo nome (instagram, spotify...) ou um link.",
        _schema({"app_ou_link": _S}, ["app_ou_link"]),
    ),
    "rota": (_navigate, False, "Abre a rota no mapa.", _schema({"destino": _S}, ["destino"])),
    "lanterna": (_torch, False, "Liga ou desliga a lanterna.", _schema({"ligar": {"type": "boolean"}})),
    "volume": (
        _volume, False, "Ajusta o volume (0 a 15). tipo: music, ring, alarm, notification.",
        _schema({"tipo": _S, "nivel": _I}, ["nivel"]),
    ),
    "alarme": (
        _alarm, False, "Abre o relógio com um alarme pronto.",
        _schema({"hora": _I, "minuto": _I, "nome": _S}, ["hora"]),
    ),
    "localizacao": (_location, False, "Localização aproximada do celular.", _schema({})),
}  # fmt: skip

WEB_SEARCH = {"type": "web_search_20260318", "name": "web_search", "max_uses": 3}


def tool_definitions() -> list[dict]:
    defs = [
        {"name": name, "description": desc, "input_schema": schema}
        for name, (_, _, desc, schema) in TOOLS.items()
    ]
    return defs + [WEB_SEARCH]


def describe_action(name: str, args: dict) -> str:
    if name == "ligar":
        return f"ligar para {args.get('numero')}"
    if name == "enviar_sms":
        return f"mandar um SMS para {args.get('numero')} dizendo: {args.get('texto')}"
    if name == "postar":
        return f"preparar a postagem no {args.get('rede')}: {args.get('texto')}"
    return f"usar {name}"


# ---------------------------------------------------------------------------
# Claude (Messages API over HTTPS, standard library only)
# ---------------------------------------------------------------------------


class ClaudeError(RuntimeError):
    pass


def call_claude(messages: list[dict], api_key: str) -> dict:
    body = {
        "model": MODEL,
        "max_tokens": 16000,
        # Cache point after the fixed part (tools + system prompt).
        "system": [
            {
                "type": "text",
                "text": SYSTEM_PROMPT,
                "cache_control": {"type": "ephemeral"},
            }
        ],
        "messages": messages,
        "tools": tool_definitions(),
        # Short spoken answers: low effort keeps the reply fast.
        "output_config": {"effort": "low"},
        # If the model declines on a safety classifier, the API retries the
        # same request on a suitable fallback model inside this call.
        "fallbacks": "default",
    }
    data = json.dumps(body).encode()
    request = urllib.request.Request(
        API_URL,
        data=data,
        method="POST",
        headers={
            "content-type": "application/json",
            "x-api-key": api_key,
            "anthropic-version": API_VERSION,
            "anthropic-beta": FALLBACK_BETA,
        },
    )
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=90) as resp:
                return json.loads(resp.read().decode())
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode(errors="replace")[:300]
            if exc.code in (429, 500, 502, 503, 529) and attempt < 2:
                time.sleep(2 * (attempt + 1))
                continue
            if exc.code == 401:
                raise ClaudeError(
                    "A chave do Claude não foi aceita. Rode: jarvis chave"
                ) from exc
            raise ClaudeError(f"Erro {exc.code} do Claude: {detail}") from exc
        except (urllib.error.URLError, TimeoutError) as exc:
            if attempt < 2:
                time.sleep(2)
                continue
            raise ClaudeError("Estou sem internet agora.") from exc
    raise ClaudeError("O Claude não respondeu.")


def echo_content(content: list[dict]) -> list[dict]:
    """Assistant content to send back, per the fallback echo rule.

    Thinking and tool_use blocks before the last ``fallback`` block belong to
    the model that declined and are dropped; the ``fallback`` block stays.
    """
    last = max(
        (i for i, b in enumerate(content) if b.get("type") == "fallback"), default=-1
    )
    drop = {"thinking", "redacted_thinking", "tool_use"}
    return [b for i, b in enumerate(content) if i >= last or b.get("type") not in drop]


class Brain:
    """One conversation with Claude, append-only while Jarvis is awake."""

    def __init__(
        self,
        api_key: str,
        confirm: Callable[[str], bool],
        caller: Callable[[list[dict], str], dict] = call_claude,
    ) -> None:
        self.api_key = api_key
        self.confirm = confirm
        self.caller = caller
        self.messages: list[dict] = []

    def reset(self) -> None:
        self.messages = []

    def run_tool(self, name: str, args: dict) -> tuple[str, bool]:
        entry = TOOLS.get(name)
        if entry is None:
            return f"Ferramenta desconhecida: {name}", True
        func, needs_ok, _, _ = entry
        if needs_ok and not self.confirm(f"Posso {describe_action(name, args)}?"):
            return "O usuário não autorizou.", True
        try:
            return func(args), False
        except ToolError as exc:
            return str(exc), True
        except (ValueError, TypeError) as exc:
            return f"Parâmetro inválido: {exc}", True

    def ask(self, text: str) -> str:
        if len(self.messages) > MAX_SESSION_MESSAGES:
            self.reset()  # start over instead of editing the history
        moment = _dt.datetime.now()
        now = f"{WEEKDAYS[moment.weekday()]}, {moment:%d/%m/%Y %H:%M}"
        self.messages.append({"role": "user", "content": f"[{now}] {text}"})
        for _ in range(MAX_TOOL_ROUNDS):
            reply = self.caller(self.messages, self.api_key)
            # After a fallback only the blocks of the final model count, both in
            # the history we send back and in the tools we run.
            content = echo_content(reply.get("content", []))
            stop = reply.get("stop_reason")
            self.messages.append({"role": "assistant", "content": content})
            if stop == "refusal":
                self.reset()
                return "Desculpe, nisso eu não posso ajudar."
            if stop == "pause_turn":
                continue
            if stop == "tool_use":
                results = []
                for block in content:
                    if block.get("type") != "tool_use":
                        continue
                    output, failed = self.run_tool(
                        block["name"], block.get("input") or {}
                    )
                    result = {
                        "type": "tool_result",
                        "tool_use_id": block["id"],
                        "content": output,
                    }
                    if failed:
                        result["is_error"] = True
                    results.append(result)
                self.messages.append({"role": "user", "content": results})
                continue
            text_out = " ".join(
                b.get("text", "") for b in content if b.get("type") == "text"
            )
            return speakable(text_out) or "Pronto."
        self.reset()
        return "Isso ficou complicado demais. Pode pedir de outro jeito?"


# ---------------------------------------------------------------------------
# Ears and mouth
# ---------------------------------------------------------------------------


class AndroidVoice:
    def hear(self) -> Optional[str]:
        try:
            out = termux("termux-speech-to-text", timeout=60)
        except ToolError as exc:
            log(f"ouvido: {exc}")
            time.sleep(3)
            return None
        lines = [ln.strip() for ln in out.splitlines() if ln.strip()]
        text = lines[-1] if lines else ""
        if text:
            log(f"Você: {text}")
        return text or None

    def say(self, text: str) -> None:
        log(f"Jarvis: {text}")
        try:
            termux("termux-tts-speak", "-l", "pt", "-n", "BR", text, timeout=120)
        except ToolError as exc:
            log(f"voz: {exc}")


class KeyboardVoice:
    def hear(self) -> Optional[str]:
        text = input("Você> ").strip()
        return text or None

    def say(self, text: str) -> None:
        print(f"Jarvis: {text}", flush=True)


def log(message: str) -> None:
    print(f"{time.strftime('%H:%M:%S')} {message}", flush=True)


# ---------------------------------------------------------------------------
# Main loop
# ---------------------------------------------------------------------------


class Jarvis:
    def __init__(
        self,
        voice: Any,
        brain_factory: Callable[[Callable[[str], bool]], Brain],
        wake_word: str = "jarvis",
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.voice = voice
        self.brain = brain_factory(self.confirm)
        self.pattern = wake_pattern(wake_word)
        self.clock = clock
        self.awake_until = 0.0

    def confirm(self, question: str) -> bool:
        self.voice.say(f"{question} Diga sim ou não.")
        ok = is_yes(self.voice.hear())
        self.voice.say("Certo." if ok else "Cancelado.")
        return ok

    def sleep(self) -> None:
        self.awake_until = 0.0
        self.brain.reset()

    def step(self) -> bool:
        heard = self.voice.hear()
        if not heard:
            if self.awake_until and self.clock() >= self.awake_until:
                self.sleep()
            return True
        command = match_wake_word(heard, self.pattern)
        if command is None:
            if self.clock() < self.awake_until:
                command = heard
            else:
                self.sleep()
                return True
        if command == "":
            self.voice.say("Pois não?")
            heard = self.voice.hear()
            if not heard:
                self.sleep()
                return True
            again = match_wake_word(heard, self.pattern)
            command = heard if again is None else again
            if not command:
                return True
        bare = _bare(command)
        if bare in EXIT_PHRASES:
            self.voice.say("Até mais. É só me abrir de novo quando precisar.")
            return False
        if bare in SLEEP_PHRASES:
            self.voice.say("Às ordens.")
            self.sleep()
            return True
        try:
            answer = self.brain.ask(command)
        except ClaudeError as exc:
            answer = str(exc)
            self.brain.reset()
        self.voice.say(answer)
        self.awake_until = self.clock() + FOLLOW_UP_SECONDS
        return True

    def run(self) -> None:
        try:
            while self.step():
                pass
        except (KeyboardInterrupt, EOFError):
            pass

    def run_once(self) -> None:
        """Widget mode: listen now (no wake word), then follow-ups, then exit."""
        self.awake_until = self.clock() + FOLLOW_UP_SECONDS
        try:
            while self.awake_until and self.step():
                pass
        except (KeyboardInterrupt, EOFError):
            pass


def load_key() -> str:
    env_file = HOME / "env"
    if env_file.exists():
        for line in env_file.read_text().splitlines():
            key, _, value = line.partition("=")
            if key.strip() and value.strip() and key.strip() not in os.environ:
                os.environ[key.strip()] = value.strip()
    key = os.environ.get("ANTHROPIC_API_KEY", "")
    if not key:
        sys.exit("Sem chave do Claude. Rode: jarvis chave")
    return key


def main(argv: list[str]) -> int:
    keyboard = "--teclado" in argv
    once = "--uma-vez" in argv
    api_key = load_key()
    voice = KeyboardVoice() if keyboard else AndroidVoice()
    wake = os.environ.get("JARVIS_PALAVRA", "jarvis")
    jarvis = Jarvis(voice, lambda confirm: Brain(api_key, confirm), wake_word=wake)
    if once:
        voice.say("Pois não?")
        jarvis.run_once()
        return 0
    log(f"Jarvis ouvindo (modelo {MODEL}). Diga: {wake.capitalize()}, ...")
    jarvis.run()
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
