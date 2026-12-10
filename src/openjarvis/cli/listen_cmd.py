"""``jarvis escutar`` -- always-listening voice mode with a wake word.

Say "Jarvis" (optionally followed by the request in the same breath) and the
assistant answers out loud. After each answer it keeps listening for a few
seconds so follow-ups need no wake word. Tools that change things (phone
actions, social posts, shell...) are confirmed by voice: "sim" / "não".

The loop itself (:class:`ListenLoop`) only sees four callables -- hear, say,
respond, and an optional blocking wake detector -- so it is tested without a
microphone, a speaker or a model.
"""

from __future__ import annotations

import ast
import re
import threading
import time
from collections import deque
from typing import Any, Callable, Deque, Optional

import click
from rich.console import Console

from openjarvis.speech.wake_word import (
    DEFAULT_WAKE_WORDS,
    fold,
    is_exit_command,
    is_sleep_command,
    match_wake_word,
)

GREETING = "Pois não?"
FAREWELL = "Até mais. Estarei por aqui."
SLEEP_REPLY = "Às ordens."
_YES = (
    "sim",
    "pode",
    "confirmo",
    "confirma",
    "claro",
    "manda",
    "isso",
    "ok",
    "beleza",
    "yes",
    "yeah",
    "sure",
)
_NO = ("nao", "no", "cancela", "cancelar", "nem", "negativo", "espera")
_HISTORY_TURNS = 6

_VOICE_HINT = (
    "[Modo voz: a resposta vai ser falada em voz alta. Responda em 1 a 3 "
    "frases curtas, sem markdown, sem listas e sem links, no idioma do pedido.]"
)


# ---------------------------------------------------------------------------
# Text helpers
# ---------------------------------------------------------------------------


def speakable(text: str) -> str:
    """Strip markdown so the TTS doesn't read asterisks, hashes or URLs."""
    text = re.sub(r"```.*?```", " ", text, flags=re.DOTALL)
    text = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", text)
    text = re.sub(r"https?://\S+", "o link", text)
    text = re.sub(r"[*_`#>|]+", "", text)
    text = re.sub(r"^\s*[-•]\s+", "", text, flags=re.MULTILINE)
    return re.sub(r"\s+", " ", text).strip()


def is_yes(answer: Optional[str]) -> bool:
    """Interpret a spoken confirmation; anything unclear counts as no."""
    words = re.findall(r"[a-z]+", fold(answer or ""))
    if not words or any(w in _NO for w in words):
        return False
    return words[0] in _YES or (len(words) > 1 and words[1] in _YES)


_PHONE_ACTIONS = {
    "call": lambda a: f"ligar para {a.get('number', '?')}",
    "sms": lambda a: (
        f"escrever um SMS para {a.get('number', '?')}: {a.get('text', '')}"
    ),
    "whatsapp": lambda a: (
        f"abrir o WhatsApp de {a.get('number', '?')} com: {a.get('text', '')}"
    ),
    "open_app": lambda a: f"abrir o {a.get('app', 'app')}",
    "open_url": lambda a: "abrir um link no celular",
    "navigate": lambda a: f"iniciar a rota até {a.get('destination', '?')}",
    "alarm": lambda a: (
        f"pôr um alarme para {a.get('hour', '?')}:{int(a.get('minute', 0) or 0):02d}"
    ),
    "key": lambda a: f"apertar {a.get('key', '?')} no celular",
    "type_text": lambda a: f"digitar no celular: {a.get('text', '')}",
}


def describe_confirmation(prompt: str) -> str:
    """Turn the executor's confirmation prompt into a short spoken question."""
    match = re.search(r"tool '([^']+)' with args (\{.*\})\?\s*$", prompt, re.DOTALL)
    if not match:
        return "Posso executar essa ação?"
    tool, raw_args = match.group(1), match.group(2)
    try:
        args = ast.literal_eval(raw_args)
    except (ValueError, SyntaxError):
        args = {}
    if not isinstance(args, dict):
        args = {}
    if tool == "phone_act":
        describe = _PHONE_ACTIONS.get(str(args.get("action", "")))
        action = describe(args) if describe else "fazer uma ação no celular"
    elif tool == "social_post":
        action = f"publicar no {args.get('network', '?')}: {args.get('text', '')}"
    else:
        action = f"usar a ferramenta {tool}"
    return f"Posso {action}? Diga sim ou não."


# ---------------------------------------------------------------------------
# The loop
# ---------------------------------------------------------------------------


class ListenLoop:
    """Wake word -> request -> spoken answer, with a follow-up window."""

    def __init__(
        self,
        *,
        hear: Callable[[], Optional[str]],
        say: Callable[[str], None],
        respond: Callable[[str], str],
        wake_words: tuple[str, ...] = DEFAULT_WAKE_WORDS,
        follow_up_seconds: float = 8.0,
        wait_for_wake: Optional[Callable[[], None]] = None,
        clock: Callable[[], float] = time.monotonic,
        on_status: Optional[Callable[[str], None]] = None,
    ) -> None:
        self._hear = hear
        self._say = say
        self._respond = respond
        self._wake_words = wake_words
        self._follow_up = follow_up_seconds
        self._wait_for_wake = wait_for_wake
        self._clock = clock
        self._status = on_status or (lambda _msg: None)
        self._awake_until = 0.0

    @property
    def awake(self) -> bool:
        return self._clock() < self._awake_until

    def _next_command(self) -> Optional[str]:
        """Block until there is something addressed to Jarvis."""
        if self._wait_for_wake is not None and not self.awake:
            self._status("dormindo")
            self._wait_for_wake()
            return ""
        heard = self._hear()
        if not heard:
            return None
        command = match_wake_word(heard, self._wake_words)
        if command is None and self.awake:
            return heard
        return command

    def step(self) -> bool:
        """Handle one utterance. Returns False when the user asked to quit."""
        command = self._next_command()
        if command is None:
            return True
        if command == "":
            self._say(GREETING)
            heard = self._hear()
            if not heard:
                self._awake_until = 0.0
                return True
            again = match_wake_word(heard, self._wake_words)
            command = heard if again is None else again
            if not command:
                return True
        if is_exit_command(command):
            self._say(FAREWELL)
            return False
        if is_sleep_command(command):
            self._say(SLEEP_REPLY)
            self._awake_until = 0.0
            return True
        self._status("pensando")
        try:
            reply = self._respond(command)
        except Exception as exc:  # keep listening after a failed turn
            reply = f"Desculpe, algo deu errado: {exc}"
        reply = speakable(reply) or "Pronto."
        self._say(reply)
        self._awake_until = self._clock() + self._follow_up
        return True

    def run(self) -> None:
        try:
            while self.step():
                pass
        except (KeyboardInterrupt, EOFError):
            return


class Conversation:
    """Short rolling memory so follow-ups ("e amanhã?") make sense."""

    def __init__(self, ask: Callable[[str], str], turns: int = _HISTORY_TURNS):
        self._ask = ask
        self._history: Deque[tuple[str, str]] = deque(maxlen=turns)

    def build_query(self, command: str) -> str:
        parts = [_VOICE_HINT]
        if self._history:
            parts.append("Conversa recente:")
            for user, assistant in self._history:
                parts.append(f"Usuário: {user}\nJarvis: {assistant}")
        parts.append(f"Pedido atual: {command}")
        return "\n\n".join(parts)

    def __call__(self, command: str) -> str:
        reply = self._ask(self.build_query(command))
        self._history.append((command, reply))
        return reply


# ---------------------------------------------------------------------------
# Microphone / speaker wiring
# ---------------------------------------------------------------------------


class _MicHearing:
    """Record one utterance, skip pure silence, transcribe locally."""

    def __init__(self, session: Any, wake_words: tuple[str, ...], console: Console):
        self._session = session
        self._hotwords = " ".join(w.capitalize() for w in wake_words)
        self._console = console

    def __call__(self, wait_seconds: float = 30.0) -> Optional[str]:
        from openjarvis.speech.voice_io import record_until_silence, trim_to_speech

        backend = self._session.get_stt_backend()
        if backend is None:
            raise click.ClickException(
                "Nenhum reconhecimento de voz disponível. Instale com: "
                "uv sync --extra speech --extra voice --extra inference-cloud"
            )
        audio = record_until_silence(
            startup_silence_seconds=wait_seconds, max_seconds=wait_seconds + 30.0
        )
        audio = trim_to_speech(audio)
        if audio is None:
            return None
        kwargs: dict[str, Any] = {
            "format": "wav",
            "language": self._session.get_stt_language(),
        }
        if getattr(backend, "supports_hotwords", False):
            kwargs["hotwords"] = self._hotwords
        try:
            text = backend.transcribe(audio, **kwargs).text.strip()
        except Exception as exc:
            self._console.print(f"[red]Erro ao transcrever: {exc}[/red]")
            return None
        if text:
            self._console.print(f"[bold]Você:[/bold] {text}")
        return text or None


def _redirect_output(path: str) -> None:
    """Send stdout/stderr to ``path`` (append, UTF-8, line-buffered).

    Used when running hidden in the background, where there is no console and
    shell redirection would use the platform's legacy encoding (Windows).
    """
    import os
    import sys

    folder = os.path.dirname(os.path.abspath(path))
    os.makedirs(folder, exist_ok=True)
    stream = open(path, "a", encoding="utf-8", buffering=1, errors="replace")
    sys.stdout = stream
    sys.stderr = stream


@click.command("escutar")
@click.option(
    "-w",
    "--palavra",
    "wake_words",
    multiple=True,
    help="Palavra de ativação (padrão: jarvis). Pode repetir.",
)
@click.option(
    "--detector",
    type=click.Choice(["transcricao", "openwakeword"]),
    default="transcricao",
    show_default=True,
    help="transcricao: sem dependências extras; openwakeword: diga 'hey Jarvis', "
    "gasta menos CPU (pip install openwakeword).",
)
@click.option("-a", "--agente", "agent_name", default=None, help="Agente.")
@click.option("--ferramentas", "tools", default=None, help="Ferramentas, por vírgula.")
@click.option("-m", "--modelo", "model", default=None, help="Modelo (ex.: Claude).")
@click.option("-e", "--engine", "engine_key", default=None, help="Engine.")
@click.option(
    "--janela",
    "follow_up",
    type=float,
    default=8.0,
    show_default=True,
    help="Segundos em que segue ouvindo sem precisar dizer 'Jarvis'.",
)
@click.option("--teclado", is_flag=True, help="Digitar em vez de falar (para testar).")
@click.option("--mudo", is_flag=True, help="Só escrever a resposta, sem voz.")
@click.option(
    "--log",
    "log_path",
    type=click.Path(dir_okay=False),
    default=None,
    help="Anota tudo num arquivo (UTF-8) em vez da tela; para o modo segundo plano.",
)
def escutar(
    wake_words: tuple[str, ...],
    detector: str,
    agent_name: Optional[str],
    tools: Optional[str],
    model: Optional[str],
    engine_key: Optional[str],
    follow_up: float,
    teclado: bool,
    mudo: bool,
    log_path: Optional[str],
) -> None:
    """Fica ouvindo e responde quando você chama "Jarvis"."""
    if log_path:
        _redirect_output(log_path)
    from openjarvis.cli._tool_names import resolve_tool_names
    from openjarvis.cli._voice_chat import VoiceSession, speak
    from openjarvis.core.config import load_config
    from openjarvis.sdk import Jarvis

    console = Console()
    config = load_config()
    words = tuple(w.strip() for w in wake_words if w.strip()) or DEFAULT_WAKE_WORDS
    session = VoiceSession(config)
    mic_lock = threading.Lock()

    # -- hearing ----------------------------------------------------------
    if teclado:

        def hear(wait_seconds: float = 30.0) -> Optional[str]:
            text = input("Você> ").strip()
            return text or None

    else:
        hear = _MicHearing(session, words, console)
        session.warm_up()

    # -- speaking ---------------------------------------------------------
    def say(text: str) -> None:
        console.print(f"[bold cyan]Jarvis:[/bold cyan] {text}")
        if not mudo:
            speak(text, console, session)

    # -- confirming sensitive tools by voice --------------------------------
    def confirm(prompt: str) -> bool:
        with mic_lock:
            say(describe_confirmation(prompt))
            answer = hear(8.0) if not teclado else hear()
            approved = is_yes(answer)
            say("Certo." if approved else "Cancelado.")
            return approved

    # -- thinking -----------------------------------------------------------
    agent = agent_name or config.agent.default_agent or "orchestrator"
    if agent in ("", "none"):
        agent = "simple"
    tool_names = resolve_tool_names(
        tools,
        getattr(config.tools, "enabled", None),
        getattr(config.agent, "tools", None),
    )
    jarvis = Jarvis(
        config=config,
        engine_key=engine_key,
        model=model,
        confirm_callback=confirm,
    )

    def ask(query: str) -> str:
        return jarvis.ask(query, agent=agent, tools=tool_names)

    wait_for_wake = None
    if detector == "openwakeword" and not teclado:
        from openjarvis.speech.wake_word import OpenWakeWordDetector

        try:
            wait_for_wake = OpenWakeWordDetector().wait
        except RuntimeError as exc:
            raise click.ClickException(str(exc)) from exc

    def status(state: str) -> None:
        console.print(f"[dim]… {state}[/dim]")

    loop = ListenLoop(
        hear=hear,
        say=say,
        respond=Conversation(ask),
        wake_words=words,
        follow_up_seconds=follow_up,
        wait_for_wake=wait_for_wake,
        on_status=status,
    )
    chamada = "hey Jarvis" if wait_for_wake else words[0].capitalize()
    console.print(
        f"[bold green]Jarvis ouvindo.[/bold green] Diga [bold]“{chamada}”[/bold] "
        "e o seu pedido. Para sair: “Jarvis, encerrar” ou Ctrl+C.\n"
        f"[dim]agente={agent} ferramentas={','.join(tool_names) or '-'}[/dim]"
    )
    try:
        loop.run()
    finally:
        jarvis.close()


__all__ = [
    "Conversation",
    "ListenLoop",
    "describe_confirmation",
    "escutar",
    "is_yes",
    "speakable",
]
