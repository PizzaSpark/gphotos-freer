"""Tells people when a newer PC version is out. Only reads one public file; sends nothing about the user."""
from __future__ import annotations

import os
import re
import threading

from . import __version__

VERSION_URL = "https://raw.githubusercontent.com/PizzaSpark/gphotos-freer/main/gphotos_freer/__init__.py"
EXIT_CODE = 77  # tells start.ps1 or Start.command to run the installer, then open the new version
_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def _numbers(version: str) -> tuple[int, ...]:
    return tuple(int(n) for n in version.split("."))


def newer(text: str, current: str = __version__) -> str | None:
    """The version in `text` (the public __init__.py) if it's newer than this one."""
    m = re.search(r'^__version__ = "(\d+(?:\.\d+)*)"', text, re.M)
    return m.group(1) if m and _numbers(m.group(1)) > _numbers(current) else None


def how() -> str:
    """'key': the menu can do it. 'git': a clone, updated with git. 'command': started some other way."""
    if os.path.exists(os.path.join(_ROOT, ".git")):
        return "git"
    return "key" if os.environ.get("GPHOTOS_FREER_LAUNCHER") else "command"


class Checker:
    """Looks in the background, so being offline never slows the menu down."""
    def __init__(self):
        self.version: str | None = None
        self._thread = threading.Thread(target=self._look, daemon=True)
        self._thread.start()

    def _look(self):
        try:
            import requests
            r = requests.get(VERSION_URL, timeout=5)
            r.raise_for_status()
            self.version = newer(r.text)
        except Exception:
            pass  # offline or GitHub is down: just don't mention updates

    def result(self, wait: float = 1.5) -> str | None:
        self._thread.join(wait)
        return self.version
