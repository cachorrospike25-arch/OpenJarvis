"""Android phone control over ADB (USB or Wi-Fi).

Two tools, split by risk so the agent can look freely but must ask before
acting:

* ``phone_read`` -- read-only: device status, notifications, contacts,
  installed apps, the text on screen and screenshots.
* ``phone_act`` -- changes the phone or reaches other people: calls, SMS and
  WhatsApp drafts, opening apps and links, media/volume keys, alarms and
  navigation. Declared with ``requires_confirmation=True``, so the tool
  executor asks the user before every call.

Every value that reaches the device shell is validated and quoted with
:func:`shlex.quote`; ``adb shell`` joins its arguments into one remote shell
command line, so unquoted model output there would be shell injection on the
phone.

Setup: install Android platform-tools (``adb``), enable USB debugging on the
phone and accept the computer's key once. ``ANDROID_SERIAL`` picks a device
when several are connected; ``OPENJARVIS_ADB`` overrides the adb binary.
"""

from __future__ import annotations

import os
import re
import shlex
import shutil
import subprocess
import time
import unicodedata
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any, Callable, Optional
from urllib.parse import quote as url_quote

from openjarvis.core.registry import ToolRegistry
from openjarvis.core.types import ToolResult
from openjarvis.tools._stubs import BaseTool, ToolSpec

_ADB_TIMEOUT = 20.0
_MAX_ITEMS = 50
_MAX_OUTPUT_CHARS = 6000
_UI_DUMP_PATH = "/sdcard/openjarvis_ui.xml"

_PHONE_NUMBER = re.compile(r"^\+?[0-9][0-9 ().-]{2,24}$")
_PACKAGE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$")
_SERIAL = re.compile(r"^[A-Za-z0-9._:-]+$")

# Friendly app names (as people say them) -> Android package.
APP_PACKAGES: dict[str, str] = {
    "whatsapp": "com.whatsapp",
    "whatsapp business": "com.whatsapp.w4b",
    "instagram": "com.instagram.android",
    "facebook": "com.facebook.katana",
    "messenger": "com.facebook.orca",
    "tiktok": "com.zhiliaoapp.musically",
    "x": "com.twitter.android",
    "twitter": "com.twitter.android",
    "threads": "com.instagram.barcelona",
    "telegram": "org.telegram.messenger",
    "youtube": "com.google.android.youtube",
    "spotify": "com.spotify.music",
    "linkedin": "com.linkedin.android",
    "discord": "com.discord",
    "reddit": "com.reddit.frontpage",
    "gmail": "com.google.android.gm",
    "chrome": "com.android.chrome",
    "maps": "com.google.android.apps.maps",
    "google maps": "com.google.android.apps.maps",
    "agenda": "com.google.android.calendar",
    "calendario": "com.google.android.calendar",
    "calendar": "com.google.android.calendar",
    "fotos": "com.google.android.apps.photos",
    "photos": "com.google.android.apps.photos",
    "uber": "com.ubercab",
    "ifood": "br.com.brainweb.ifood",
    "nubank": "com.nu.production",
    "netflix": "com.netflix.mediaclient",
    "claude": "com.anthropic.claude",
}

_KEYCODES: dict[str, str] = {
    "home": "KEYCODE_HOME",
    "back": "KEYCODE_BACK",
    "recents": "KEYCODE_APP_SWITCH",
    "power": "KEYCODE_POWER",
    "enter": "KEYCODE_ENTER",
    "play_pause": "KEYCODE_MEDIA_PLAY_PAUSE",
    "next": "KEYCODE_MEDIA_NEXT",
    "previous": "KEYCODE_MEDIA_PREVIOUS",
    "volume_up": "KEYCODE_VOLUME_UP",
    "volume_down": "KEYCODE_VOLUME_DOWN",
    "mute": "KEYCODE_VOLUME_MUTE",
    "end_call": "KEYCODE_ENDCALL",
}


class PhoneError(RuntimeError):
    """A phone action failed with a message fit to show the user."""


def _fold(text: str) -> str:
    """Lowercase and strip accents, for forgiving name matching."""
    decomposed = unicodedata.normalize("NFKD", text)
    return "".join(c for c in decomposed if not unicodedata.combining(c)).lower()


def _clip(text: str, limit: int = _MAX_OUTPUT_CHARS) -> str:
    return text if len(text) <= limit else text[:limit] + "\n…(truncated)"


def normalize_phone_number(value: Any) -> str:
    """Return ``+5511999998888`` style digits, or raise :class:`PhoneError`."""
    raw = str(value or "").strip()
    if not _PHONE_NUMBER.match(raw):
        raise PhoneError(f"Invalid phone number: {raw!r}")
    digits = re.sub(r"[^0-9]", "", raw)
    if len(digits) < 3:
        raise PhoneError(f"Invalid phone number: {raw!r}")
    return ("+" if raw.startswith("+") else "") + digits


def resolve_package(app: Any) -> str:
    """Map a friendly app name or a package id to a validated package id."""
    name = str(app or "").strip()
    if not name:
        raise PhoneError("Missing 'app'.")
    known = APP_PACKAGES.get(_fold(name))
    if known:
        return known
    if _PACKAGE.match(name):
        return name
    raise PhoneError(
        f"Unknown app {name!r}. Use phone_read action='apps' to list package ids."
    )


class AdbClient:
    """Thin, injection-safe wrapper around the ``adb`` binary."""

    def __init__(
        self,
        *,
        adb_path: Optional[str] = None,
        serial: Optional[str] = None,
        timeout: float = _ADB_TIMEOUT,
        runner: Optional[Callable[..., subprocess.CompletedProcess]] = None,
    ) -> None:
        self._adb_path = adb_path or os.environ.get("OPENJARVIS_ADB") or None
        self._serial = serial or None
        if self._serial and not _SERIAL.match(self._serial):
            raise PhoneError(f"Invalid device serial: {self._serial!r}")
        self._timeout = timeout
        self._run = runner or subprocess.run

    def _binary(self) -> str:
        path = self._adb_path or shutil.which("adb")
        if not path:
            raise PhoneError(
                "adb not found. Install Android platform-tools and enable "
                "USB debugging on the phone (see docs/user-guide/jarvis-pessoal.md)."
            )
        return path

    def _base(self) -> list[str]:
        cmd = [self._binary()]
        if self._serial:
            cmd += ["-s", self._serial]
        return cmd

    def run(self, *args: str, binary_output: bool = False) -> Any:
        """Run ``adb <args>`` locally (no shell) and return stdout."""
        try:
            proc = self._run(
                self._base() + list(args),
                capture_output=True,
                timeout=self._timeout,
                check=False,
            )
        except subprocess.TimeoutExpired as exc:
            raise PhoneError("The phone did not answer in time.") from exc
        except OSError as exc:
            raise PhoneError(f"Could not run adb: {exc}") from exc
        if proc.returncode != 0:
            err = proc.stderr
            if isinstance(err, bytes):
                err = err.decode("utf-8", "replace")
            err = (err or "").strip()
            if "no devices" in err or "device offline" in err or "not found" in err:
                raise PhoneError(
                    "No phone connected. Plug it in (or `adb connect <ip>:5555`) "
                    "and accept the USB debugging prompt."
                )
            if "unauthorized" in err:
                raise PhoneError(
                    "The phone has not authorized this computer yet: unlock it "
                    "and accept the USB debugging prompt."
                )
            raise PhoneError(f"adb failed: {err or 'exit ' + str(proc.returncode)}")
        out = proc.stdout
        if binary_output:
            return out if isinstance(out, bytes) else str(out).encode()
        if isinstance(out, bytes):
            out = out.decode("utf-8", "replace")
        return out or ""

    def shell(self, *parts: str) -> str:
        """Run one command on the phone, each part quoted for the remote shell."""
        command = " ".join(shlex.quote(str(p)) for p in parts)
        return self.run("shell", command)


# ---------------------------------------------------------------------------
# Parsers (pure functions, unit-tested)
# ---------------------------------------------------------------------------

_EXTRA_VALUE = re.compile(r"^\s*android\.(title|text|bigText)=(.*)$")
_TYPED_VALUE = re.compile(r"^[A-Za-z]+ \((.*)\)$")
_PKG = re.compile(r"\bpkg=([A-Za-z0-9_.]+)")

# System packages whose notifications are noise for a personal assistant.
_NOISY_PACKAGES = frozenset({"android", "com.android.systemui"})


def _extra_value(raw: str) -> str:
    raw = raw.strip()
    match = _TYPED_VALUE.match(raw)
    value = match.group(1) if match else raw
    return "" if value == "null" else value.strip()


def parse_notifications(dump: str, limit: int = _MAX_ITEMS) -> list[dict[str, str]]:
    """Extract ``{app, title, text}`` from ``dumpsys notification --noredact``."""
    items: list[dict[str, str]] = []
    seen: set[tuple[str, str, str]] = set()
    current: dict[str, str] | None = None

    def flush() -> None:
        if not current:
            return
        title = current.get("title", "")
        text = current.get("bigText") or current.get("text", "")
        app = current.get("app", "")
        key = (app, title, text)
        if (title or text) and app not in _NOISY_PACKAGES and key not in seen:
            seen.add(key)
            items.append({"app": app, "title": title, "text": text})

    for line in dump.splitlines():
        if "NotificationRecord(" in line:
            flush()
            pkg = _PKG.search(line)
            current = {"app": pkg.group(1) if pkg else ""}
            continue
        if current is None:
            continue
        match = _EXTRA_VALUE.match(line)
        if match and match.group(1) not in current:
            current[match.group(1)] = _extra_value(match.group(2))
    flush()
    return items[:limit]


_ROW_FIELD = re.compile(r"(display_name|data1)=(.*?)(?=, (?:display_name|data1)=|$)")


def parse_contacts(output: str) -> list[dict[str, str]]:
    """Parse ``content query`` rows into ``{name, number}``."""
    contacts: list[dict[str, str]] = []
    seen: set[tuple[str, str]] = set()
    for line in output.splitlines():
        if not line.startswith("Row:"):
            continue
        fields = dict(_ROW_FIELD.findall(line))
        name = fields.get("display_name", "").strip()
        number = fields.get("data1", "").strip()
        if name and number and (name, number) not in seen:
            seen.add((name, number))
            contacts.append({"name": name, "number": number})
    return contacts


def parse_ui_text(xml_text: str, limit: int = 120) -> list[str]:
    """Visible texts and content descriptions from a ``uiautomator dump``."""
    start = xml_text.find("<?xml")
    if start == -1:
        start = xml_text.find("<hierarchy")
    if start == -1:
        return []
    try:
        root = ET.fromstring(xml_text[start:].strip())
    except ET.ParseError:
        return []
    lines: list[str] = []
    for node in root.iter("node"):
        for attr in ("text", "content-desc"):
            value = (node.get(attr) or "").strip()
            if value and (not lines or lines[-1] != value):
                lines.append(value)
    return lines[:limit]


def parse_battery(dump: str) -> dict[str, Any]:
    """Pick the useful fields out of ``dumpsys battery``."""
    info: dict[str, Any] = {}
    for line in dump.splitlines():
        key, sep, value = line.strip().partition(":")
        if not sep:
            continue
        value = value.strip()
        if key == "level" and value.isdigit():
            info["battery_percent"] = int(value)
        elif key in ("AC powered", "USB powered", "Wireless powered"):
            if value == "true":
                info["charging"] = True
        elif key == "temperature" and value.lstrip("-").isdigit():
            info["temperature_c"] = int(value) / 10
    info.setdefault("charging", False)
    return info


# ---------------------------------------------------------------------------
# Tools
# ---------------------------------------------------------------------------


def _result(name: str, content: str, success: bool = True, **meta: Any) -> ToolResult:
    return ToolResult(tool_name=name, content=content, success=success, metadata=meta)


def _screenshot_dir() -> Path:
    try:
        from openjarvis.core.config import get_config_dir

        base = Path(get_config_dir())
    except Exception:
        base = Path.home() / ".openjarvis"
    return base / "phone"


@ToolRegistry.register("phone_read")
class PhoneReadTool(BaseTool):
    """Look at the Android phone without changing anything."""

    tool_id = "phone_read"
    is_local = True

    def __init__(self, client: Optional[AdbClient] = None) -> None:
        self._client = client

    @property
    def client(self) -> AdbClient:
        if self._client is None:
            self._client = AdbClient(serial=os.environ.get("ANDROID_SERIAL"))
        return self._client

    @property
    def spec(self) -> ToolSpec:
        return ToolSpec(
            name="phone_read",
            description=(
                "Read the user's Android phone (read-only). Actions: "
                "'status' (model, battery, charging), 'notifications' (recent "
                "notifications: app, title, text), 'contacts' (search by "
                "'query', returns names and numbers), 'apps' (installed apps), "
                "'screen_text' (text currently on screen), 'screenshot' (saves "
                "a PNG and returns its path)."
            ),
            parameters={
                "type": "object",
                "properties": {
                    "action": {
                        "type": "string",
                        "enum": [
                            "status",
                            "notifications",
                            "contacts",
                            "apps",
                            "screen_text",
                            "screenshot",
                        ],
                    },
                    "query": {
                        "type": "string",
                        "description": "Contact name to search (action=contacts).",
                    },
                    "limit": {
                        "type": "integer",
                        "description": "Maximum items to return (default 20).",
                    },
                },
                "required": ["action"],
            },
            category="phone",
            timeout_seconds=_ADB_TIMEOUT + 10,
        )

    def execute(self, **params: Any) -> ToolResult:
        action = str(params.get("action", "")).strip()
        limit = params.get("limit") or 20
        try:
            limit = max(1, min(int(limit), _MAX_ITEMS))
        except (TypeError, ValueError):
            limit = 20
        handler = {
            "status": self._status,
            "notifications": self._notifications,
            "contacts": self._contacts,
            "apps": self._apps,
            "screen_text": self._screen_text,
            "screenshot": self._screenshot,
        }.get(action)
        if handler is None:
            return _result("phone_read", f"Unknown action {action!r}.", False)
        try:
            return handler(params, limit)
        except PhoneError as exc:
            return _result("phone_read", str(exc), False)

    def _status(self, params: dict[str, Any], limit: int) -> ToolResult:
        c = self.client
        model = c.shell("getprop", "ro.product.model").strip()
        version = c.shell("getprop", "ro.build.version.release").strip()
        info = {"model": model, "android": version}
        info.update(parse_battery(c.shell("dumpsys", "battery")))
        text = ", ".join(f"{k}={v}" for k, v in info.items())
        return _result("phone_read", text, **info)

    def _notifications(self, params: dict[str, Any], limit: int) -> ToolResult:
        dump = self.client.shell("dumpsys", "notification", "--noredact")
        items = parse_notifications(dump, limit)
        if not items:
            return _result("phone_read", "No notifications.", items=[])
        lines = [
            f"- [{i['app']}] {i['title']}: {i['text']}".rstrip(": ") for i in items
        ]
        return _result("phone_read", _clip("\n".join(lines)), items=items)

    def _contacts(self, params: dict[str, Any], limit: int) -> ToolResult:
        query = _fold(str(params.get("query", "")).strip())
        out = self.client.shell(
            "content",
            "query",
            "--uri",
            "content://com.android.contacts/data/phones",
            "--projection",
            "display_name:data1",
        )
        found = [c for c in parse_contacts(out) if query in _fold(c["name"])][:limit]
        if not found:
            return _result("phone_read", "No matching contacts.", contacts=[])
        text = "\n".join(f"- {c['name']}: {c['number']}" for c in found)
        return _result("phone_read", text, contacts=found)

    def _apps(self, params: dict[str, Any], limit: int) -> ToolResult:
        out = self.client.shell("pm", "list", "packages", "-3")
        packages = sorted(
            line.split(":", 1)[1].strip()
            for line in out.splitlines()
            if line.startswith("package:")
        )
        return _result("phone_read", _clip("\n".join(packages)), packages=packages)

    def _screen_text(self, params: dict[str, Any], limit: int) -> ToolResult:
        c = self.client
        c.shell("uiautomator", "dump", _UI_DUMP_PATH)
        try:
            xml_text = c.shell("cat", _UI_DUMP_PATH)
        finally:
            try:
                c.shell("rm", "-f", _UI_DUMP_PATH)
            except PhoneError:
                pass
        lines = parse_ui_text(xml_text)
        if not lines:
            return _result("phone_read", "No readable text on screen.", lines=[])
        return _result("phone_read", _clip("\n".join(lines)), lines=lines)

    def _screenshot(self, params: dict[str, Any], limit: int) -> ToolResult:
        png = self.client.run("exec-out", "screencap", "-p", binary_output=True)
        if not png.startswith(b"\x89PNG"):
            raise PhoneError("The phone did not return a PNG screenshot.")
        folder = _screenshot_dir()
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / f"screenshot-{time.strftime('%Y%m%d-%H%M%S')}.png"
        path.write_bytes(png)
        return _result("phone_read", f"Screenshot saved to {path}", path=str(path))


@ToolRegistry.register("phone_act")
class PhoneActTool(BaseTool):
    """Do something on the Android phone. Always asks the user first."""

    tool_id = "phone_act"
    is_local = True

    def __init__(self, client: Optional[AdbClient] = None) -> None:
        self._client = client

    @property
    def client(self) -> AdbClient:
        if self._client is None:
            self._client = AdbClient(serial=os.environ.get("ANDROID_SERIAL"))
        return self._client

    @property
    def spec(self) -> ToolSpec:
        return ToolSpec(
            name="phone_act",
            description=(
                "Act on the user's Android phone; the user confirms every call. "
                "Actions: 'call' (number), 'sms' (number, text: opens a "
                "pre-filled SMS for the user to send), 'whatsapp' (number with "
                "country code, text: opens a pre-filled chat), 'open_app' (app: "
                "name like 'instagram' or a package id), 'open_url' (url), "
                "'navigate' (destination), 'alarm' (hour, minute, label), "
                "'key' (key: home, back, recents, power, play_pause, next, "
                "previous, volume_up, volume_down, mute, end_call, enter), "
                "'type_text' (text, ASCII only, into the focused field). Look up "
                "numbers with phone_read action='contacts' first."
            ),
            parameters={
                "type": "object",
                "properties": {
                    "action": {
                        "type": "string",
                        "enum": [
                            "call",
                            "sms",
                            "whatsapp",
                            "open_app",
                            "open_url",
                            "navigate",
                            "alarm",
                            "key",
                            "type_text",
                        ],
                    },
                    "number": {"type": "string"},
                    "text": {"type": "string"},
                    "app": {"type": "string"},
                    "url": {"type": "string"},
                    "destination": {"type": "string"},
                    "hour": {"type": "integer"},
                    "minute": {"type": "integer"},
                    "label": {"type": "string"},
                    "key": {"type": "string", "enum": sorted(_KEYCODES)},
                },
                "required": ["action"],
            },
            category="phone",
            requires_confirmation=True,
            timeout_seconds=_ADB_TIMEOUT + 10,
        )

    def execute(self, **params: Any) -> ToolResult:
        action = str(params.get("action", "")).strip()
        handler = {
            "call": self._call,
            "sms": self._sms,
            "whatsapp": self._whatsapp,
            "open_app": self._open_app,
            "open_url": self._open_url,
            "navigate": self._navigate,
            "alarm": self._alarm,
            "key": self._key,
            "type_text": self._type_text,
        }.get(action)
        if handler is None:
            return _result("phone_act", f"Unknown action {action!r}.", False)
        try:
            return _result("phone_act", handler(params), action=action)
        except PhoneError as exc:
            return _result("phone_act", str(exc), False, action=action)

    def _view(self, uri: str) -> None:
        self.client.shell("am", "start", "-a", "android.intent.action.VIEW", "-d", uri)

    def _call(self, p: dict[str, Any]) -> str:
        number = normalize_phone_number(p.get("number"))
        self.client.shell(
            "am", "start", "-a", "android.intent.action.CALL", "-d", f"tel:{number}"
        )
        return f"Calling {number}."

    def _sms(self, p: dict[str, Any]) -> str:
        number = normalize_phone_number(p.get("number"))
        text = str(p.get("text", ""))
        self.client.shell(
            "am",
            "start",
            "-a",
            "android.intent.action.SENDTO",
            "-d",
            f"smsto:{number}",
            "--es",
            "sms_body",
            text,
        )
        return f"SMS to {number} is open and filled in; tap send on the phone."

    def _whatsapp(self, p: dict[str, Any]) -> str:
        number = normalize_phone_number(p.get("number")).lstrip("+")
        text = str(p.get("text", ""))
        uri = f"https://api.whatsapp.com/send?phone={number}"
        if text:
            uri += "&text=" + url_quote(text, safe="")
        self._view(uri)
        return f"WhatsApp chat with +{number} is open with the message; tap send."

    def _open_app(self, p: dict[str, Any]) -> str:
        package = resolve_package(p.get("app"))
        out = self.client.shell(
            "monkey", "-p", package, "-c", "android.intent.category.LAUNCHER", "1"
        )
        if "No activities found" in out or "monkey aborted" in out:
            raise PhoneError(f"App {package} is not installed on the phone.")
        return f"Opened {package}."

    def _open_url(self, p: dict[str, Any]) -> str:
        url = str(p.get("url", "")).strip()
        if not re.match(r"^https?://[^\s]+$", url):
            raise PhoneError("Only http(s) links can be opened.")
        self._view(url)
        return f"Opened {url}."

    def _navigate(self, p: dict[str, Any]) -> str:
        destination = str(p.get("destination", "")).strip()
        if not destination:
            raise PhoneError("Missing 'destination'.")
        self._view("google.navigation:q=" + url_quote(destination, safe=""))
        return f"Navigation to {destination} started."

    def _alarm(self, p: dict[str, Any]) -> str:
        try:
            hour = int(p.get("hour"))
            minute = int(p.get("minute", 0) or 0)
        except (TypeError, ValueError) as exc:
            raise PhoneError("Alarm needs a numeric 'hour' (and 'minute').") from exc
        if not (0 <= hour <= 23 and 0 <= minute <= 59):
            raise PhoneError("Alarm time out of range.")
        label = str(p.get("label", "") or "Jarvis")
        self.client.shell(
            "am",
            "start",
            "-a",
            "android.intent.action.SET_ALARM",
            "--ei",
            "android.intent.extra.alarm.HOUR",
            str(hour),
            "--ei",
            "android.intent.extra.alarm.MINUTES",
            str(minute),
            "--es",
            "android.intent.extra.alarm.MESSAGE",
            label,
            "--ez",
            "android.intent.extra.alarm.SKIP_UI",
            "true",
        )
        return f"Alarm set for {hour:02d}:{minute:02d} ({label})."

    def _key(self, p: dict[str, Any]) -> str:
        key = str(p.get("key", "")).strip()
        code = _KEYCODES.get(key)
        if code is None:
            raise PhoneError(f"Unknown key {key!r}.")
        self.client.shell("input", "keyevent", code)
        return f"Pressed {key}."

    def _type_text(self, p: dict[str, Any]) -> str:
        text = str(p.get("text", ""))
        if not text:
            raise PhoneError("Missing 'text'.")
        if not text.isascii() or not text.isprintable():
            raise PhoneError(
                "adb can only type plain ASCII; use 'sms' or 'whatsapp' "
                "to send accented text."
            )
        # `input text` reads %s as a space.
        self.client.shell("input", "text", text.replace(" ", "%s"))
        return "Text typed."


__all__ = [
    "APP_PACKAGES",
    "AdbClient",
    "PhoneActTool",
    "PhoneError",
    "PhoneReadTool",
    "normalize_phone_number",
    "parse_battery",
    "parse_contacts",
    "parse_notifications",
    "parse_ui_text",
    "resolve_package",
]
