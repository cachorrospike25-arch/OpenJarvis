"""Tests for the wake-word listening mode (``jarvis escutar``)."""

from __future__ import annotations

import io
import math
import struct
import wave

import pytest

from openjarvis.cli.listen_cmd import (
    FAREWELL,
    GREETING,
    SLEEP_REPLY,
    Conversation,
    ListenLoop,
    describe_confirmation,
    is_yes,
    speakable,
)
from openjarvis.speech.voice_io import trim_to_speech
from openjarvis.speech.wake_word import (
    is_exit_command,
    is_sleep_command,
    match_wake_word,
    wake_variants,
)

# --- wake word -----------------------------------------------------------------


@pytest.mark.parametrize(
    ("heard", "command"),
    [
        ("Jarvis, que horas são?", "que horas são?"),
        ("Abre o Spotify, Jarvis.", "Abre o Spotify"),
        ("Ei Jarvis!", ""),
        ("ok jarvis... lê minhas notificações", "lê minhas notificações"),
        ("Olá, Jarbas, liga pra mãe", "liga pra mãe"),
        ("JARVAS toca música", "toca música"),
        ("Hey Jarvis what's the weather", "what's the weather"),
        ("Liga pra mãe, Jarvis, por favor", "Liga pra mãe por favor"),
    ],
)
def test_match_wake_word(heard, command):
    assert match_wake_word(heard) == command


@pytest.mark.parametrize(
    "heard", ["", "Bom dia", "o jarvisão chegou", "Javier, vem cá", "jarra de suco"]
)
def test_no_wake_word(heard):
    assert match_wake_word(heard) is None


def test_custom_wake_word_keeps_accents_in_command():
    assert match_wake_word("Sexta-feira, abre o Instagram", ["sexta-feira"]) == (
        "abre o Instagram"
    )
    assert match_wake_word("Friday, olá", ["Friday"]) == "olá"
    assert "jarbas" in wake_variants(["Jarvis"])


def test_sleep_and_exit_phrases():
    assert is_sleep_command("Obrigado!")
    assert is_sleep_command("pode dormir")
    assert is_exit_command("Pare de escutar.")
    assert not is_exit_command("desliga a lanterna")
    assert not is_sleep_command("obrigado, agora manda mensagem")


# --- loop -----------------------------------------------------------------------


class Script:
    """Feeds utterances to the loop and records everything it says."""

    def __init__(self, utterances, clock_step: float = 1.0):
        self.utterances = list(utterances)
        self.said: list[str] = []
        self.asked: list[str] = []
        self.now = 0.0
        self.clock_step = clock_step

    def hear(self):
        if not self.utterances:
            raise KeyboardInterrupt
        self.now += self.clock_step
        return self.utterances.pop(0)

    def say(self, text):
        self.said.append(text)

    def respond(self, command):
        self.asked.append(command)
        return f"**Resposta** para: {command}"

    def clock(self):
        return self.now

    def loop(self, **kwargs) -> ListenLoop:
        return ListenLoop(
            hear=self.hear,
            say=self.say,
            respond=self.respond,
            clock=self.clock,
            **kwargs,
        )


def test_ignores_speech_without_wake_word():
    s = Script(["bom dia pessoal", None, "que calor"])
    s.loop().run()
    assert s.asked == [] and s.said == []


def test_command_in_same_breath():
    s = Script(["Jarvis, que horas são?"])
    s.loop().run()
    assert s.asked == ["que horas são?"]
    assert s.said == ["Resposta para: que horas são?"]  # markdown stripped


def test_wake_word_alone_greets_then_listens():
    s = Script(["Jarvis", "abre o spotify"])
    s.loop().run()
    assert s.said[0] == GREETING
    assert s.asked == ["abre o spotify"]


def test_wake_word_alone_then_silence_goes_back_to_sleep():
    s = Script(["Jarvis", None, "e amanhã?"])
    s.loop().run()
    assert s.said == [GREETING]
    assert s.asked == []


def test_follow_up_window_needs_no_wake_word():
    s = Script(["Jarvis, previsão do tempo", "e amanhã?"], clock_step=1.0)
    s.loop(follow_up_seconds=8.0).run()
    assert s.asked == ["previsão do tempo", "e amanhã?"]


def test_follow_up_window_expires():
    s = Script(["Jarvis, previsão do tempo", "e amanhã?"], clock_step=20.0)
    s.loop(follow_up_seconds=8.0).run()
    assert s.asked == ["previsão do tempo"]


def test_sleep_ends_follow_up_and_exit_quits():
    s = Script(["Jarvis, oi", "obrigado", "e agora?", "Jarvis, encerrar", "Jarvis, x"])
    s.loop().run()
    assert s.asked == ["oi"]
    assert s.said[-2:] == [SLEEP_REPLY, FAREWELL]
    assert s.utterances == ["Jarvis, x"]  # stopped listening


def test_failed_turn_is_spoken_and_loop_continues():
    s = Script(["Jarvis, quebra", "Jarvis, oi"])

    def respond(command):
        if command == "quebra":
            raise RuntimeError("sem internet")
        return "olá"

    ListenLoop(hear=s.hear, say=s.say, respond=respond, clock=s.clock).run()
    assert s.said == ["Desculpe, algo deu errado: sem internet", "olá"]


def test_external_wake_detector():
    s = Script(["toca música"])
    wakes: list[int] = []
    s.loop(wait_for_wake=lambda: wakes.append(1)).run()
    # Woken once; afterwards the follow-up window listens without the detector.
    assert wakes == [1]
    assert s.said[0] == GREETING
    assert s.asked == ["toca música"]


# --- conversation memory ---------------------------------------------------------


def test_conversation_keeps_recent_turns():
    queries: list[str] = []

    def ask(query):
        queries.append(query)
        return f"r{len(queries)}"

    convo = Conversation(ask, turns=2)
    convo("a")
    convo("b")
    convo("c")
    convo("d")
    assert "Pedido atual: a" in queries[0] and "Conversa recente" not in queries[0]
    last = queries[-1]
    assert "Usuário: c\nJarvis: r3" in last
    assert "Usuário: a" not in last  # rolled out of the 2-turn window
    assert last.endswith("Pedido atual: d")


# --- confirmations ---------------------------------------------------------------


@pytest.mark.parametrize(
    ("answer", "expected"),
    [
        ("Sim", True),
        ("sim, pode ligar", True),
        ("Pode.", True),
        ("Claro!", True),
        ("Não", False),
        ("não, espera", False),
        ("sim não", False),
        ("", False),
        (None, False),
        ("talvez", False),
    ],
)
def test_is_yes(answer, expected):
    assert is_yes(answer) is expected


def test_describe_confirmation_for_phone_and_social():
    prompt = (
        "Allow execution of tool 'phone_act' with args "
        "{'action': 'call', 'number': '+5511999998888'}?"
    )
    assert describe_confirmation(prompt) == (
        "Posso ligar para +5511999998888? Diga sim ou não."
    )
    prompt = (
        "Allow execution of tool 'social_post' with args "
        "{'network': 'x', 'text': 'Bom dia!'}?"
    )
    assert describe_confirmation(prompt) == (
        "Posso publicar no x: Bom dia!? Diga sim ou não."
    )
    prompt = "Allow execution of tool 'shell_exec' with args {'command': 'ls'}?"
    assert "shell_exec" in describe_confirmation(prompt)
    assert describe_confirmation("???") == "Posso executar essa ação?"


def test_speakable_strips_markdown_and_links():
    text = (
        "# Título\n- **um** item\n[site](https://a.b) e https://x.y/z\n```py\nx=1\n```"
    )
    assert speakable(text) == "Título um item site e o link"


# --- silence trimming -------------------------------------------------------------


def _wav(samples: list[int], rate: int = 16000) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(rate)
        wf.writeframes(struct.pack(f"{len(samples)}h", *samples))
    return buf.getvalue()


def test_trim_to_speech():
    silence = [0] * 16000 * 2
    tone = [int(8000 * math.sin(i / 5)) for i in range(16000)]
    assert trim_to_speech(_wav(silence)) is None
    trimmed = trim_to_speech(_wav(silence + tone))
    with wave.open(io.BytesIO(trimmed), "rb") as wf:
        seconds = wf.getnframes() / wf.getframerate()
    assert 1.0 <= seconds < 1.5  # tone plus ~0.3 s lead-in


# --- CLI wiring --------------------------------------------------------------------


def test_cli_registers_escutar_and_listen():
    from openjarvis.cli import cli

    assert "escutar" in cli.commands
    assert cli.commands["listen"] is cli.commands["escutar"]


def test_redirect_output_appends_utf8(tmp_path, monkeypatch):
    import sys

    from openjarvis.cli.listen_cmd import _redirect_output

    monkeypatch.setattr(sys, "stdout", sys.stdout)
    monkeypatch.setattr(sys, "stderr", sys.stderr)
    log = tmp_path / "logs" / "jarvis.log"
    log.parent.mkdir()
    log.write_text("antes\n", encoding="utf-8")
    _redirect_output(str(log))
    print("Você: olá “Jarvis”")
    sys.stderr.write("erro ç\n")
    sys.stdout.flush()
    stream = sys.stdout
    stream.close()
    assert log.read_text(encoding="utf-8") == "antes\nVocê: olá “Jarvis”\nerro ç\n"
