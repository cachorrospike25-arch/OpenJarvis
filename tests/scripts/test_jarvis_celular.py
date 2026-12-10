"""Tests for the phone-only Jarvis (scripts/jarvis-celular/jarvis_celular.py)."""

from __future__ import annotations

import importlib.util
import json
from pathlib import Path

import pytest

_PATH = (
    Path(__file__).resolve().parents[2]
    / "scripts"
    / "jarvis-celular"
    / "jarvis_celular.py"
)
_spec = importlib.util.spec_from_file_location("jarvis_celular", _PATH)
jc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(jc)


# --------------------------------------------------------------------- text


@pytest.mark.parametrize(
    ("heard", "command"),
    [
        ("Jarvis, que horas são?", "que horas são?"),
        ("ei Jarbas liga pra mãe", "liga pra mãe"),
        ("Olá, Jarvis!", ""),
        ("que horas são, Jarvis?", "que horas são"),
        ("JÁRVIS abre o spotify", "abre o spotify"),
    ],
)
def test_wake_word_matches(heard, command):
    assert jc.match_wake_word(heard, jc.wake_pattern("jarvis")) == command


@pytest.mark.parametrize(
    "heard", ["", "que horas são", "jarvisson tocando", "o jardim"]
)
def test_wake_word_ignores(heard):
    assert jc.match_wake_word(heard, jc.wake_pattern("jarvis")) is None


def test_custom_wake_word():
    pattern = jc.wake_pattern("Sexta-feira")
    assert (
        jc.match_wake_word("sexta-feira, liga a lanterna", pattern) == "liga a lanterna"
    )


@pytest.mark.parametrize("answer", ["sim", "Sim, pode", "pode mandar", "claro", "ok"])
def test_yes(answer):
    assert jc.is_yes(answer)


@pytest.mark.parametrize("answer", [None, "", "não", "sim, não, espera", "talvez"])
def test_not_yes(answer):
    assert not jc.is_yes(answer)


def test_speakable_strips_markdown_and_links():
    out = jc.speakable("**Pronto!** Veja [aqui](https://x.com) e https://a.b/c `x`")
    assert out == "Pronto! Veja aqui e o link x"


@pytest.mark.parametrize(
    ("raw", "norm"),
    [("+55 (11) 99999-8888", "+5511999998888"), ("11 99999 8888", "11999998888")],
)
def test_normalize_number(raw, norm):
    assert jc.normalize_number(raw) == norm


@pytest.mark.parametrize("raw", ["", "abc", "11; rm -rf /", "12"])
def test_normalize_number_rejects(raw):
    with pytest.raises(jc.ToolError):
        jc.normalize_number(raw)


# -------------------------------------------------------------------- tools


@pytest.fixture
def termux_calls(monkeypatch):
    """Replace termux() with a recorder; outputs come from `responses`."""
    calls: list[tuple] = []
    responses: dict[str, str] = {}

    def fake(*args, timeout=30, stdin=None):
        calls.append((args, stdin))
        return responses.get(args[0], "")

    monkeypatch.setattr(jc, "termux", fake)
    fake.calls = calls
    fake.responses = responses
    return fake


def test_status(termux_calls):
    termux_calls.responses["termux-battery-status"] = json.dumps(
        {"percentage": 81, "plugged": "PLUGGED_USB", "temperature": 30.1}
    )
    assert jc._status({}) == "bateria 81%, carregando, temperatura 30.1°C"


def test_notifications_skip_system(termux_calls):
    termux_calls.responses["termux-notification-list"] = json.dumps(
        [
            {"packageName": "com.whatsapp", "title": "Ana", "content": "Oi!"},
            {"packageName": "com.termux", "title": "Termux", "content": "1 session"},
            {"packageName": "com.android.systemui", "title": "USB", "content": "x"},
        ]
    )
    assert jc._notifications({}) == "[com.whatsapp] Ana: Oi!"


def test_contacts_accent_insensitive(termux_calls):
    termux_calls.responses["termux-contact-list"] = json.dumps(
        [
            {"name": "Mãe", "number": "+55 11 99999-8888"},
            {"name": "João", "number": "1"},
        ]
    )
    assert jc._contacts({"nome": "mae"}) == "Mãe: +55 11 99999-8888"
    assert jc._contacts({"nome": "zé"}) == "Nenhum contato encontrado."


def test_call_and_sms_pass_arguments_not_shell(termux_calls):
    jc._call({"numero": "+55 11 99999-8888"})
    jc._send_sms({"numero": "11999998888", "texto": "chego às 8; tá?"})
    assert termux_calls.calls[0][0] == ("termux-telephony-call", "+5511999998888")
    assert termux_calls.calls[1][0] == (
        "termux-sms-send",
        "-n",
        "11999998888",
        "chego às 8; tá?",
    )


def test_whatsapp_link(termux_calls):
    jc._whatsapp({"numero": "+55 11 99999-8888", "texto": "Oi mãe & pai"})
    assert termux_calls.calls[0][0] == (
        "termux-open-url",
        "https://wa.me/5511999998888?text=Oi%20m%C3%A3e%20%26%20pai",
    )


def test_post_x_and_share_sheet(termux_calls):
    jc._post({"rede": "Twitter", "texto": "Bom dia!"})
    jc._post({"rede": "instagram", "texto": "Bom dia!"})
    assert termux_calls.calls[0][0] == (
        "termux-open-url",
        "https://x.com/intent/post?text=Bom%20dia%21",
    )
    assert termux_calls.calls[1] == (
        ("termux-share", "-a", "send", "-c", "text/plain"),
        "Bom dia!",
    )


def test_open_app_link_or_search(termux_calls):
    jc._open({"app_ou_link": "Spotify"})
    jc._open({"app_ou_link": "https://exemplo.com"})
    jc._open({"app_ou_link": "padaria perto"})
    urls = [c[0][1] for c in termux_calls.calls]
    assert urls == [
        "spotify:",
        "https://exemplo.com",
        "https://www.google.com/search?q=padaria%20perto",
    ]


def test_volume_and_alarm_validate(termux_calls):
    with pytest.raises(jc.ToolError):
        jc._volume({"tipo": "tudo", "nivel": 3})
    with pytest.raises(jc.ToolError):
        jc._alarm({"hora": 25})
    assert jc._volume({"nivel": 99}) == "Volume de music em 15."
    assert "07:30" in jc._alarm({"hora": 7, "minuto": 30})


def test_tool_definitions_are_valid():
    defs = jc.tool_definitions()
    names = [d["name"] for d in defs]
    assert len(names) == len(set(names))
    for d in defs[:-1]:
        assert d["input_schema"]["type"] == "object"
        assert set(d["input_schema"]["required"]) <= set(
            d["input_schema"]["properties"]
        )
    assert defs[-1]["type"].startswith("web_search_")


# ------------------------------------------------------------------- Claude


def _reply(stop, *blocks):
    return {"stop_reason": stop, "content": list(blocks)}


def _text(t):
    return {"type": "text", "text": t}


def _use(i, name, **inp):
    return {"type": "tool_use", "id": i, "name": name, "input": inp}


class FakeClaude:
    def __init__(self, *replies):
        self.replies = list(replies)
        self.seen: list[list[dict]] = []

    def __call__(self, messages, key):
        self.seen.append(json.loads(json.dumps(messages)))
        return self.replies.pop(0)


def test_brain_runs_tools_and_returns_text(termux_calls):
    termux_calls.responses["termux-battery-status"] = json.dumps(
        {"percentage": 50, "plugged": "UNPLUGGED", "temperature": 28}
    )
    claude = FakeClaude(
        _reply("tool_use", {"type": "thinking", "thinking": "", "signature": "s"},
               _use("t1", "status_celular"), _use("t2", "nao_existe")),
        _reply("end_turn", _text("Você está com **50%** de bateria.")),
    )  # fmt: skip
    brain = jc.Brain("k", confirm=lambda q: True, caller=claude)
    assert brain.ask("quanto de bateria?") == "Você está com 50% de bateria."
    second = claude.seen[1]
    # Thinking block echoed back unchanged; both results in one user message.
    assert second[1]["content"][0]["type"] == "thinking"
    results = second[2]["content"]
    assert [r["tool_use_id"] for r in results] == ["t1", "t2"]
    assert "is_error" not in results[0] and results[1]["is_error"] is True


def test_brain_asks_before_calling(termux_calls):
    questions = []
    claude = FakeClaude(
        _reply("tool_use", _use("t1", "ligar", numero="+5511999998888")),
        _reply("end_turn", _text("Tudo bem, não liguei.")),
    )
    brain = jc.Brain("k", confirm=lambda q: questions.append(q) or False, caller=claude)
    brain.ask("liga pra mãe")
    assert questions == ["Posso ligar para +5511999998888?"]
    assert termux_calls.calls == []
    assert claude.seen[1][-1]["content"][0]["is_error"] is True


def test_brain_drops_blocks_before_fallback(termux_calls):
    claude = FakeClaude(
        _reply(
            "tool_use",
            {"type": "thinking", "thinking": "", "signature": "a"},
            _use("old", "ligar", numero="+5511999998888"),
            {"type": "fallback", "model": "x"},
            _use("new", "lanterna", ligar=True),
        ),
        _reply("end_turn", _text("Lanterna ligada.")),
    )
    brain = jc.Brain(
        "k", confirm=lambda q: pytest.fail("no confirmation expected"), caller=claude
    )
    assert brain.ask("liga a lanterna") == "Lanterna ligada."
    assert [c[0] for c in termux_calls.calls] == [("termux-torch", "on")]
    echoed = claude.seen[1][1]["content"]
    assert [b["type"] for b in echoed] == ["fallback", "tool_use"]


def test_brain_refusal_resets():
    brain = jc.Brain("k", confirm=lambda q: True, caller=FakeClaude(_reply("refusal")))
    assert "não posso" in brain.ask("algo")
    assert brain.messages == []


def test_brain_history_is_append_only_until_reset():
    claude = FakeClaude(
        _reply("end_turn", _text("Oi.")), _reply("end_turn", _text("Tchau."))
    )
    brain = jc.Brain("k", confirm=lambda q: True, caller=claude)
    brain.ask("oi")
    brain.ask("tchau")
    assert claude.seen[1][:2] == claude.seen[0] + [
        {"role": "assistant", "content": [_text("Oi.")]}
    ]


def test_request_body(monkeypatch):
    captured = {}

    class Resp:
        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

        def read(self):
            return b'{"stop_reason": "end_turn", "content": []}'

    def fake_urlopen(req, timeout):
        captured["headers"] = {k.lower(): v for k, v in req.header_items()}
        captured["body"] = json.loads(req.data)
        return Resp()

    monkeypatch.setattr(jc.urllib.request, "urlopen", fake_urlopen)
    jc.call_claude([{"role": "user", "content": "oi"}], "sk-ant-x")
    body, headers = captured["body"], captured["headers"]
    assert body["model"] == jc.MODEL
    assert body["fallbacks"] == "default"
    assert body["output_config"] == {"effort": "low"}
    assert not {"temperature", "top_p", "top_k"} & body.keys()
    assert headers["x-api-key"] == "sk-ant-x"
    assert headers["anthropic-version"] == "2026-10-21"
    assert headers["anthropic-beta"] == "server-side-fallback-2026-07-01"


# --------------------------------------------------------------- main loop


class ScriptedVoice:
    def __init__(self, *heard):
        self.heard = list(heard)
        self.said: list[str] = []

    def hear(self):
        if not self.heard:
            raise EOFError
        return self.heard.pop(0)

    def say(self, text):
        self.said.append(text)


class FakeBrain:
    def __init__(self, confirm):
        self.asked: list[str] = []
        self.resets = 0

    def ask(self, text):
        self.asked.append(text)
        return f"resposta: {text}"

    def reset(self):
        self.resets += 1


def _jarvis(voice, clock):
    j = jc.Jarvis(voice, FakeBrain, clock=lambda: clock[0])
    return j, j.brain


def test_loop_wake_follow_up_and_sleep():
    clock = [0.0]
    voice = ScriptedVoice("conversa qualquer", "Jarvis, que horas são", "e amanhã?")
    j, brain = _jarvis(voice, clock)
    j.run()
    assert brain.asked == ["que horas são", "e amanhã?"]
    # After the window closes, speech without the name is ignored again.
    clock[0] = 100
    voice.heard = ["e depois?", "obrigado"]
    j.run()
    assert brain.asked == ["que horas são", "e amanhã?"]


def test_loop_name_only_then_command_and_exit():
    voice = ScriptedVoice("Jarvis", "liga a lanterna", "Jarvis, desligar")
    j, brain = _jarvis(voice, [0.0])
    j.run()
    assert brain.asked == ["liga a lanterna"]
    assert voice.said[0] == "Pois não?"
    assert voice.said[-1].startswith("Até mais")


def test_loop_confirm_by_voice():
    voice = ScriptedVoice("sim")
    j, _ = _jarvis(voice, [0.0])
    assert j.confirm("Posso ligar para Ana?") is True
    assert voice.said == ["Posso ligar para Ana? Diga sim ou não.", "Certo."]


def test_loop_speaks_claude_errors():
    voice = ScriptedVoice("Jarvis, oi")

    class Broken(FakeBrain):
        def ask(self, text):
            raise jc.ClaudeError("Estou sem internet agora.")

    j = jc.Jarvis(voice, Broken, clock=lambda: 0.0)
    j.run()
    assert voice.said == ["Estou sem internet agora."]


def test_run_once_listens_without_wake_word():
    clock = [0.0]
    voice = ScriptedVoice("abre o spotify", None)
    j, brain = _jarvis(voice, clock)
    clock_values = iter([0.0, 1.0, 2.0, 50.0, 50.0])
    j.clock = lambda: next(clock_values)
    j.run_once()
    assert brain.asked == ["abre o spotify"]
