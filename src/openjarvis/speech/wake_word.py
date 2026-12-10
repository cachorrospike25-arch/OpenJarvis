"""Wake-word helpers for the always-listening voice mode (``jarvis escutar``).

Two detectors are supported:

* **transcript** (default, no extra dependencies): every utterance picked up
  by the voice-activity recorder is transcribed locally and searched for the
  wake word. Lets you say the command in the same breath
  ("Jarvis, abre o Spotify").
* **openwakeword** (optional, ``pip install openwakeword``): a tiny neural
  model listens for "hey Jarvis" on the raw microphone stream, so speech is
  only transcribed after the wake word. Lighter on CPU for all-day use.
"""

from __future__ import annotations

import re
import unicodedata
from typing import Iterable, Optional

DEFAULT_WAKE_WORDS: tuple[str, ...] = ("jarvis",)

# How speech-to-text tends to spell "Jarvis", especially in Portuguese.
SOUND_ALIKES: dict[str, tuple[str, ...]] = {
    "jarvis": (
        "jarvis",
        "jarbas",
        "jarvas",
        "jarves",
        "jarviz",
        "jervis",
        "djarvis",
        "jarvi",
        "jarvys",
    ),
}

# Words people put in front of the name ("Ei Jarvis", "Ok Jarvis").
_GREETINGS = ("ei", "ey", "hey", "ok", "okay", "oi", "ola", "e ai", "fala", "alo")

_EDGE_PUNCTUATION = " \t\n,.;:!?¡¿-–—…\"'"


def fold(text: str) -> str:
    """Lowercase and strip accents ("Olá" -> "ola")."""
    decomposed = unicodedata.normalize("NFKD", text)
    return "".join(c for c in decomposed if not unicodedata.combining(c)).lower()


def _fold_with_offsets(text: str) -> tuple[str, list[int]]:
    """Fold ``text`` and record, per folded char, its index in ``text``."""
    chars: list[str] = []
    origin: list[int] = []
    for index, char in enumerate(text):
        for folded_char in fold(char):
            chars.append(folded_char)
            origin.append(index)
    return "".join(chars), origin


def wake_variants(words: Iterable[str]) -> list[str]:
    """Every spelling to accept for ``words``, longest first."""
    variants: set[str] = set()
    for word in words:
        key = fold(word.strip())
        if not key:
            continue
        variants.add(key)
        variants.update(SOUND_ALIKES.get(key, ()))
    return sorted(variants, key=len, reverse=True)


def _pattern(words: Iterable[str]) -> re.Pattern[str]:
    names = "|".join(re.escape(v) for v in wake_variants(words))
    if not names:
        raise ValueError("At least one wake word is required")
    greetings = "|".join(re.escape(g).replace(r"\ ", r"\s+") for g in _GREETINGS)
    return re.compile(
        rf"(?<![\w])(?:(?:{greetings})[\s,]+)?(?:{names})(?![\w])",
        re.IGNORECASE,
    )


def match_wake_word(
    text: str, words: Iterable[str] = DEFAULT_WAKE_WORDS
) -> Optional[str]:
    """Return the command spoken with the wake word, or ``None`` if absent.

    ``"Jarvis, que horas são?"`` -> ``"que horas são?"``;
    ``"Abre o Spotify, Jarvis"`` -> ``"Abre o Spotify"``;
    ``"Ei Jarvis"`` -> ``""`` (woken up, command still to come).

    Matching ignores case and accents but the returned command keeps the
    original spelling.
    """
    if not text:
        return None
    folded, origin = _fold_with_offsets(text)
    match = _pattern(words).search(folded)
    if match is None:
        return None
    start = origin[match.start()]
    end = origin[match.end() - 1] + 1
    before = text[:start].rstrip(_EDGE_PUNCTUATION).strip()
    after = text[end:].lstrip(_EDGE_PUNCTUATION).rstrip()
    command = f"{before} {after}".strip() if before and after else before or after
    return command


_SLEEP_PHRASES = frozenset(
    {
        "obrigado",
        "obrigada",
        "valeu",
        "pode dormir",
        "dormir",
        "nada",
        "nada nao",
        "esquece",
        "deixa pra la",
        "thanks",
        "thank you",
        "never mind",
    }
)
_EXIT_PHRASES = frozenset(
    {
        "encerrar",
        "encerra",
        "desligar",
        "desliga",
        "pare de escutar",
        "para de escutar",
        "shut down",
        "stop listening",
    }
)


def _bare(text: str) -> str:
    return re.sub(r"\s+", " ", fold(text).strip(_EDGE_PUNCTUATION)).strip()


def is_sleep_command(text: str) -> bool:
    """True for "obrigado", "pode dormir"... (stop the follow-up window)."""
    return _bare(text) in _SLEEP_PHRASES


def is_exit_command(text: str) -> bool:
    """True for "encerrar", "pare de escutar"... (quit listening mode)."""
    return _bare(text) in _EXIT_PHRASES


class OpenWakeWordDetector:
    """Block until the "hey Jarvis" openWakeWord model fires.

    Imported lazily; raises :class:`RuntimeError` with install instructions
    when ``openwakeword`` or ``sounddevice`` is missing.
    """

    MODEL = "hey_jarvis"
    SAMPLE_RATE = 16000
    FRAME = 1280  # 80 ms, the chunk size openWakeWord expects

    def __init__(self, threshold: float = 0.5) -> None:
        try:
            import numpy  # noqa: F401
            import openwakeword
            from openwakeword.model import Model
        except ImportError as exc:
            raise RuntimeError(
                "The openwakeword detector needs: pip install openwakeword "
                "sounddevice  (or use --detector transcricao)"
            ) from exc
        try:
            model = Model(wakeword_models=[self.MODEL])
        except Exception:
            # First run: fetch the bundled pretrained models, then retry.
            openwakeword.utils.download_models([self.MODEL])
            model = Model(wakeword_models=[self.MODEL])
        self._model = model
        self._threshold = threshold

    def wait(self) -> None:
        import numpy as np
        import sounddevice as sd

        self._model.reset()
        with sd.InputStream(
            samplerate=self.SAMPLE_RATE,
            channels=1,
            dtype="int16",
            blocksize=self.FRAME,
        ) as stream:
            while True:
                frame, _ = stream.read(self.FRAME)
                scores = self._model.predict(np.asarray(frame).reshape(-1))
                if any(score >= self._threshold for score in scores.values()):
                    return


__all__ = [
    "DEFAULT_WAKE_WORDS",
    "OpenWakeWordDetector",
    "SOUND_ALIKES",
    "fold",
    "is_exit_command",
    "is_sleep_command",
    "match_wake_word",
    "wake_variants",
]
