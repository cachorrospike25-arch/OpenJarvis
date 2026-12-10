"""Tests for the ADB-backed Android phone tools."""

from __future__ import annotations

import shlex
import subprocess

import pytest

from openjarvis.core.registry import ToolRegistry
from openjarvis.core.types import ToolCall
from openjarvis.security.capabilities import DEFAULT_TOOL_CAPABILITIES
from openjarvis.tools._stubs import ToolExecutor
from openjarvis.tools.android_phone import (
    AdbClient,
    PhoneActTool,
    PhoneError,
    PhoneReadTool,
    normalize_phone_number,
    parse_battery,
    parse_contacts,
    parse_notifications,
    parse_ui_text,
    resolve_package,
)


class FakeAdb:
    """Records adb invocations and answers by matching the remote command."""

    def __init__(self, replies: dict[str, object] | None = None, **err: object):
        self.calls: list[list[str]] = []
        self.replies = replies or {}
        self.returncode = int(err.get("returncode", 0))
        self.stderr = err.get("stderr", "")

    def __call__(self, cmd, **kwargs):
        self.calls.append(cmd)
        joined = " ".join(cmd)
        stdout: object = b""
        for needle, reply in self.replies.items():
            if needle in joined:
                stdout = reply
                break
        if isinstance(stdout, str):
            stdout = stdout.encode()
        return subprocess.CompletedProcess(
            cmd, self.returncode, stdout=stdout, stderr=self.stderr
        )

    def remote(self, index: int = -1) -> list[str]:
        """The command the phone's shell would run, split back into argv."""
        cmd = self.calls[index]
        assert cmd[1] == "shell"
        return shlex.split(cmd[2])


def _client(fake: FakeAdb, serial: str | None = None) -> AdbClient:
    return AdbClient(adb_path="/usr/bin/adb", serial=serial, runner=fake)


# --- pure helpers -----------------------------------------------------------


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("+55 (11) 99999-8888", "+5511999998888"),
        ("11 99999.8888", "11999998888"),
        ("190", "190"),
    ],
)
def test_normalize_phone_number(raw, expected):
    assert normalize_phone_number(raw) == expected


@pytest.mark.parametrize("raw", ["", "abc", "12; reboot", "+55$(id)", "1"])
def test_normalize_phone_number_rejects(raw):
    with pytest.raises(PhoneError):
        normalize_phone_number(raw)


def test_resolve_package_friendly_names_and_ids():
    assert resolve_package("Instagram") == "com.instagram.android"
    assert resolve_package("calendário") == "com.google.android.calendar"
    assert resolve_package("com.example.app") == "com.example.app"
    with pytest.raises(PhoneError):
        resolve_package("rm -rf /")


NOTIFICATION_DUMP = """\
Current Notification Manager state:
  NotificationRecord(0x0a1: pkg=com.whatsapp user=UserHandle{0} id=1 importance=4)
      extras={
        android.title=String (Mãe)
        android.text=String (Chega que horas?)
      }
  NotificationRecord(0x0a2: pkg=com.android.systemui user=UserHandle{0} id=2)
        android.title=String (USB debugging connected)
  NotificationRecord(0x0a3: pkg=com.instagram.android user=UserHandle{0} id=3)
        android.title=String (instagram)
        android.text=SpannableString (ana curtiu sua foto)
        android.bigText=null
  NotificationRecord(0x0a4: pkg=com.whatsapp user=UserHandle{0} id=4)
        android.title=String (Mãe)
        android.text=String (Chega que horas?)
"""


def test_parse_notifications_skips_system_and_duplicates():
    items = parse_notifications(NOTIFICATION_DUMP)
    assert items == [
        {"app": "com.whatsapp", "title": "Mãe", "text": "Chega que horas?"},
        {
            "app": "com.instagram.android",
            "title": "instagram",
            "text": "ana curtiu sua foto",
        },
    ]


def test_parse_contacts():
    out = (
        "Row: 0 display_name=Mãe, data1=+55 11 99999-8888\n"
        "Row: 1 display_name=João Silva, data1=(21) 98888-7777\n"
        "Row: 2 display_name=Mãe, data1=+55 11 99999-8888\n"
    )
    assert parse_contacts(out) == [
        {"name": "Mãe", "number": "+55 11 99999-8888"},
        {"name": "João Silva", "number": "(21) 98888-7777"},
    ]


def test_parse_ui_text():
    xml = (
        "UI hierchary dumped to: /sdcard/x.xml"
        '<?xml version="1.0" encoding="UTF-8"?><hierarchy rotation="0">'
        '<node text="Conversas" content-desc="">'
        '<node text="" content-desc="Pesquisar"/>'
        '<node text="Mãe" content-desc=""/></node></hierarchy>'
    )
    assert parse_ui_text(xml) == ["Conversas", "Pesquisar", "Mãe"]
    assert parse_ui_text("garbage") == []


def test_parse_battery():
    dump = (
        "Current Battery Service state:\n  AC powered: false\n"
        "  USB powered: true\n  level: 87\n  temperature: 312\n"
    )
    assert parse_battery(dump) == {
        "charging": True,
        "battery_percent": 87,
        "temperature_c": 31.2,
    }


# --- AdbClient ----------------------------------------------------------------


def test_shell_quotes_every_argument():
    fake = FakeAdb()
    _client(fake, serial="R58M12ABC").shell("am", "start", "-d", "x; reboot")
    cmd = fake.calls[0]
    assert cmd[:4] == ["/usr/bin/adb", "-s", "R58M12ABC", "shell"]
    assert shlex.split(cmd[4]) == ["am", "start", "-d", "x; reboot"]


def test_invalid_serial_rejected():
    with pytest.raises(PhoneError):
        AdbClient(adb_path="adb", serial="x; rm")


def test_missing_adb_binary(monkeypatch):
    monkeypatch.delenv("OPENJARVIS_ADB", raising=False)
    monkeypatch.setattr("shutil.which", lambda _name: None)
    result = PhoneReadTool(AdbClient(runner=FakeAdb())).execute(action="status")
    assert result.success is False
    assert "adb not found" in result.content


@pytest.mark.parametrize(
    ("stderr", "message"),
    [
        ("error: no devices/emulators found", "No phone connected"),
        ("error: device unauthorized.", "not authorized"),
    ],
)
def test_adb_errors_are_friendly(stderr, message):
    fake = FakeAdb(returncode=1, stderr=stderr)
    result = PhoneReadTool(_client(fake)).execute(action="status")
    assert result.success is False
    assert message in result.content


# --- phone_read ---------------------------------------------------------------


def test_read_status():
    fake = FakeAdb(
        {
            "ro.product.model": "Pixel 8\n",
            "ro.build.version.release": "15\n",
            "dumpsys battery": "  level: 42\n  AC powered: false\n",
        }
    )
    result = PhoneReadTool(_client(fake)).execute(action="status")
    assert result.success
    assert result.metadata["model"] == "Pixel 8"
    assert result.metadata["battery_percent"] == 42
    assert result.metadata["charging"] is False


def test_read_notifications():
    fake = FakeAdb({"dumpsys notification": NOTIFICATION_DUMP})
    result = PhoneReadTool(_client(fake)).execute(action="notifications", limit=1)
    assert result.success
    assert result.content == "- [com.whatsapp] Mãe: Chega que horas?"


def test_read_contacts_filters_locally_without_sending_query():
    fake = FakeAdb(
        {
            "content query": "Row: 0 display_name=Mãe, data1=+5511999998888\n"
            "Row: 1 display_name=Pedro, data1=+5511888887777\n"
        }
    )
    result = PhoneReadTool(_client(fake)).execute(action="contacts", query="mae")
    assert result.metadata["contacts"] == [{"name": "Mãe", "number": "+5511999998888"}]
    assert "mae" not in " ".join(fake.calls[0])


def test_read_apps():
    fake = FakeAdb({"pm list packages": "package:com.whatsapp\npackage:com.a.b\n"})
    result = PhoneReadTool(_client(fake)).execute(action="apps")
    assert result.metadata["packages"] == ["com.a.b", "com.whatsapp"]


def test_read_screen_text_cleans_up_dump():
    xml = (
        '<?xml version="1.0"?><hierarchy><node text="Olá" content-desc=""/></hierarchy>'
    )
    fake = FakeAdb({"cat": xml})
    result = PhoneReadTool(_client(fake)).execute(action="screen_text")
    assert result.content == "Olá"
    assert fake.remote(-1)[:2] == ["rm", "-f"]


def test_read_screenshot(tmp_path, monkeypatch):
    monkeypatch.setattr(
        "openjarvis.tools.android_phone._screenshot_dir", lambda: tmp_path
    )
    fake = FakeAdb({"screencap": b"\x89PNGdata"})
    result = PhoneReadTool(_client(fake)).execute(action="screenshot")
    assert result.success
    saved = list(tmp_path.glob("screenshot-*.png"))
    assert len(saved) == 1 and saved[0].read_bytes() == b"\x89PNGdata"


def test_read_unknown_action():
    assert PhoneReadTool(_client(FakeAdb())).execute(action="nope").success is False


# --- phone_act ----------------------------------------------------------------


def test_act_requires_confirmation_and_read_does_not():
    assert PhoneActTool().spec.requires_confirmation is True
    assert PhoneReadTool().spec.requires_confirmation is False


def test_act_call():
    fake = FakeAdb()
    result = PhoneActTool(_client(fake)).execute(
        action="call", number="+55 11 99999-8888"
    )
    assert result.success
    assert fake.remote() == [
        "am",
        "start",
        "-a",
        "android.intent.action.CALL",
        "-d",
        "tel:+5511999998888",
    ]


def test_act_call_rejects_injection():
    fake = FakeAdb()
    result = PhoneActTool(_client(fake)).execute(action="call", number="1; reboot")
    assert result.success is False
    assert fake.calls == []


def test_act_sms_keeps_text_as_one_argument():
    fake = FakeAdb()
    text = "Chego às 19h; beijos $(rm -rf /)"
    PhoneActTool(_client(fake)).execute(action="sms", number="11999998888", text=text)
    argv = fake.remote()
    assert argv[argv.index("sms_body") + 1] == text


def test_act_whatsapp_url_encodes_message():
    fake = FakeAdb()
    PhoneActTool(_client(fake)).execute(
        action="whatsapp", number="+55 11 99999-8888", text="Oi mãe & tudo?"
    )
    uri = fake.remote()[-1]
    assert uri == (
        "https://api.whatsapp.com/send?phone=5511999998888"
        "&text=Oi%20m%C3%A3e%20%26%20tudo%3F"
    )


def test_act_open_app():
    fake = FakeAdb({"monkey": "Events injected: 1"})
    result = PhoneActTool(_client(fake)).execute(action="open_app", app="Spotify")
    assert result.success
    assert fake.remote()[:3] == ["monkey", "-p", "com.spotify.music"]


def test_act_open_app_not_installed():
    fake = FakeAdb({"monkey": "** No activities found to run, monkey aborted."})
    result = PhoneActTool(_client(fake)).execute(action="open_app", app="netflix")
    assert result.success is False


def test_act_open_url_only_http():
    fake = FakeAdb()
    bad = PhoneActTool(_client(fake)).execute(action="open_url", url="file:///sdcard")
    assert bad.success is False and fake.calls == []
    ok = PhoneActTool(_client(fake)).execute(action="open_url", url="https://x.com")
    assert ok.success


def test_act_alarm_validates_range():
    fake = FakeAdb()
    tool = PhoneActTool(_client(fake))
    assert tool.execute(action="alarm", hour=25).success is False
    result = tool.execute(action="alarm", hour=6, minute=30, label="Academia")
    assert result.content == "Alarm set for 06:30 (Academia)."
    assert "Academia" in fake.remote()


def test_act_key_and_type_text():
    fake = FakeAdb()
    tool = PhoneActTool(_client(fake))
    assert tool.execute(action="key", key="play_pause").success
    assert fake.remote() == ["input", "keyevent", "KEYCODE_MEDIA_PLAY_PAUSE"]
    assert tool.execute(action="key", key="reboot").success is False
    assert tool.execute(action="type_text", text="ola mundo").success
    assert fake.remote() == ["input", "text", "ola%smundo"]
    assert tool.execute(action="type_text", text="olá").success is False


# --- integration with the executor and registry -------------------------------


def test_tools_registered_with_capabilities():
    import importlib

    import openjarvis.tools as tools_pkg
    import openjarvis.tools.android_phone as phone_module

    assert "android_phone" in tools_pkg._BUILTIN_TOOL_MODULES
    importlib.reload(phone_module)
    assert ToolRegistry.contains("phone_read")
    assert ToolRegistry.contains("phone_act")
    assert DEFAULT_TOOL_CAPABILITIES["phone_read"]
    assert DEFAULT_TOOL_CAPABILITIES["phone_act"]


def test_executor_asks_before_acting():
    fake = FakeAdb()
    prompts: list[str] = []

    def deny(prompt: str) -> bool:
        prompts.append(prompt)
        return False

    executor = ToolExecutor(
        [PhoneActTool(_client(fake))], interactive=True, confirm_callback=deny
    )
    result = executor.execute(
        ToolCall(id="1", name="phone_act", arguments='{"action":"call","number":"190"}')
    )
    assert result.success is False
    assert len(prompts) == 1 and "phone_act" in prompts[0]
    assert fake.calls == []


def test_executor_without_confirmation_refuses():
    fake = FakeAdb()
    executor = ToolExecutor([PhoneActTool(_client(fake))])
    result = executor.execute(
        ToolCall(id="1", name="phone_act", arguments='{"action":"key","key":"home"}')
    )
    assert result.success is False
    assert fake.calls == []
