"""`storage`: how full the Google account is, read from one.google.com/storage (read-only)."""
from __future__ import annotations

import json
import re

from . import accounts, web

PAGE = "https://one.google.com/u/{}/storage/management"
NAMES = {"drive": "Google Drive", "gmail": "Gmail", "photos": "Google Photos"}
_UNITS = {"B": 0, "KB": 1, "MB": 2, "GB": 3, "TB": 4}
_SIZE = r"(\d[\d.,]*)\s?([KMGT]?B)"
# The page's own data: one entry per product with its link and exact bytes.
_DATA_JS = """() => {
  const t = [...document.querySelectorAll('script')].map(s => s.textContent)
    .find(t => t.startsWith('AF_initDataCallback') && t.includes('storage/management/'));
  return t ? t.slice(t.indexOf('data:') + 5, t.lastIndexOf(', sideChannel')) : null;
}"""


def size_text(n: float) -> str:
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024:
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.2f} {unit}"
        n /= 1024
    return f"{n:.2f} TB"


def _bytes(number: str, unit: str) -> int:
    return int(float(number.replace(",", ".")) * 1024 ** _UNITS[unit])


def parse(data: str | None, text: str) -> dict | None:
    """{'used', 'total', 'parts': {'drive': bytes, ...}} from the page, or None if it changed."""
    parts = {}
    for entry in (json.loads(data) or [[]])[0] or [] if data else []:
        found = re.search(r'"storage/management/(\w+)"', json.dumps(entry))
        sizes = [v[1] for v in entry if isinstance(v, list) and len(v) == 2 and isinstance(v[1], int)]
        if found and sizes:
            parts[found.group(1)] = sizes[0]
    m = re.search(_SIZE + r"\s+\D{1,12}\s+" + _SIZE, text)  # "8.89 GB of 400 GB"
    if not m:
        return None
    return {"used": _bytes(*m.groups()[:2]), "total": _bytes(*m.groups()[2:]), "parts": parts}


def read(page) -> dict | None:
    """Storage of the account `page` is showing in Google Photos. Leaves the page on Google One."""
    email, n = accounts.page_email(page), accounts.url_index(page.url)
    page.goto(PAGE.format(n), wait_until="domcontentloaded")
    if not accounts.same(accounts.page_email(page), email):
        return None  # never show another account's numbers
    for _ in range(20):
        info = parse(page.evaluate(_DATA_JS), page.locator("body").inner_text())
        if info:
            return info
        page.wait_for_timeout(500)
    return None


def show(info: dict) -> None:
    share = info["used"] / info["total"] if info["total"] else 0
    filled = max(1 if info["used"] else 0, min(30, round(share * 30)))
    print(f"\n  Storage {share:.0%} full: {size_text(info['used'])} of {size_text(info['total'])}")
    print("  [" + "#" * filled + "-" * (30 - filled) + "]")
    for key, name in NAMES.items():
        print(f"    {name:<14}{size_text(info['parts'].get(key, 0)):>12}")
    other = info["used"] - sum(info["parts"].get(k, 0) for k in NAMES)
    if other > 20 * 1024 ** 2:  # less than that is only rounding
        print(f"    {'Other':<14}{size_text(other):>12}")


def storage(work: str) -> int:
    with web.session(work) as (_, page):
        info = read(page)
    if not info:
        print("Couldn't read the storage page. Look at https://one.google.com/storage instead.")
        return 2
    show(info)
    return 0
