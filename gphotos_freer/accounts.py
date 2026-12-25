"""Several Google accounts, one tool.

Each account has its own folder, <work>/accounts/<email>/, holding its token, scans, batches and
logs. All accounts share the tool's one Chrome profile (<work>/browser-profile). Every other
module gets the account's folder as its `work`, so the folder itself says which account is meant.

In Chrome an account is always found by its email, never by its position: Google renumbers
photos.google.com/u/0/, /u/1/... when accounts sign out and in.
"""
from __future__ import annotations

import glob
import json
import os
import re
import sys
from urllib.parse import unquote

HOME = "https://photos.google.com/"
ADD_ACCOUNT = "https://accounts.google.com/AddSession?continue=https://photos.google.com/"
MAX_ACCOUNTS = 10
_EMAIL = re.compile(r"[^@\s/\\:*?\"<>|]+@[^@\s/\\:*?\"<>|]+\.[^@\s/\\:*?\"<>|.]+")
# Files from before accounts had their own folders. The token goes last: it marks an unfinished move.
_OLD_FILES = ["space-scan.json", "run-state.json", "check-history.jsonl", "audit.csv", "counts-list.html",
              "review-*.html", "delete-log-*.csv", "trash-log-*.json", "staged", "gp_auth.txt"]


# ---------------------------------------------------------------- emails and folders

def _key(email: str) -> str:
    """Gmail ignores dots and capitals, so two spellings can be the same account."""
    name, _, domain = email.strip().lower().partition("@")
    if domain in ("gmail.com", "googlemail.com"):
        return name.replace(".", "") + "@gmail.com"
    return f"{name}@{domain}"


def same(a: str | None, b: str | None) -> bool:
    return bool(a and b) and _key(a) == _key(b)


def token_email(token: str | None) -> str | None:
    m = re.search(r"(?:^|&)Email=([^&\s]+)", token or "")
    email = unquote(m.group(1)).lower() if m else ""
    return email if _EMAIL.fullmatch(email) else None


def email_of(work: str) -> str | None:
    """The account a work folder belongs to (None for the shared base folder)."""
    parent, name = os.path.split(os.path.abspath(work))
    return name if os.path.basename(parent) == "accounts" and "@" in name else None


def base_of(work: str) -> str:
    return os.path.dirname(os.path.dirname(os.path.abspath(work))) if email_of(work) else work


def profile_dir(work: str) -> str:
    return os.path.join(base_of(work), "browser-profile")


def _read(base: str) -> dict:
    try:
        with open(os.path.join(base, "accounts.json"), encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def _write(base: str, data: dict) -> None:
    os.makedirs(base, exist_ok=True)
    with open(os.path.join(base, "accounts.json"), "w", encoding="utf-8") as f:
        json.dump(data, f, indent=1)


def known(base: str) -> list[str]:
    folder = os.path.join(base, "accounts")
    dirs = sorted(d for d in os.listdir(folder) if "@" in d) if os.path.isdir(folder) else []
    out: list[str] = []
    for e in dirs + _read(base).get("seen", []):
        if not any(same(e, x) for x in out):
            out.append(e)
    return out


def last(base: str) -> str | None:
    e = _read(base).get("last")
    return next((x for x in known(base) if same(x, e)), None)


def folder_for(base: str, email: str) -> str:
    """The account's folder path (not created here, so a mistyped email leaves nothing behind)."""
    email = email.strip().lower()
    if not _EMAIL.fullmatch(email):
        raise SystemExit(f"That doesn't look like an email address: {email}")
    email = next((x for x in known(base) if same(x, email)), email)
    return os.path.join(base, "accounts", email)


def remember(base: str, email: str) -> None:
    data = _read(base)
    data["last"] = email
    data["seen"] = known(base) + ([] if any(same(email, x) for x in known(base)) else [email])
    _write(base, data)


def migrate(base: str) -> None:
    """Move files made before there were account folders under the account their token belongs to."""
    token_path = os.path.join(base, "gp_auth.txt")
    if email_of(base) or not os.path.exists(token_path):
        return
    with open(token_path, encoding="utf-8") as f:
        email = token_email(f.read())
    if not email:
        print(f"Can't tell which account {token_path} belongs to, so it was left alone. Run setup again.")
        return
    dest = folder_for(base, email)
    os.makedirs(dest, exist_ok=True)
    kept = []
    for pattern in _OLD_FILES:
        for src in glob.glob(os.path.join(glob.escape(base), pattern)):
            dst = os.path.join(dest, os.path.basename(src))
            if os.path.exists(dst):  # never overwrite
                kept.append(src)
            else:
                os.rename(src, dst)
    if not last(base):
        remember(base, os.path.basename(dest))
    print(f"Moved your existing files to {os.path.abspath(dest)}")
    if kept:
        print("  Left in place (already there): " + ", ".join(kept))


def resolve(base: str, account: str | None = None) -> str | None:
    """Work folder for the chosen account: --account, else the last one used, else the only one."""
    migrate(base)
    emails = known(base)
    email = account or last(base) or (emails[0] if len(emails) == 1 else None)
    if not email and not emails:
        email = token_email(os.environ.get("GP_AUTH_DATA"))
    if not email:
        if emails:
            raise SystemExit("Which account? Add --account with one of: " + ", ".join(emails))
        return None
    work = folder_for(base, email)
    print(f"Account: {os.path.basename(work)}")
    return work


# ---------------------------------------------------------------- finding accounts in Chrome

def page_email(page) -> str | None:
    """Email of the account this photos.google.com page is showing."""
    try:
        page.wait_for_function("window.WIZ_global_data && window.WIZ_global_data.oPEP7c", timeout=20000)
        return page.evaluate("window.WIZ_global_data.oPEP7c").lower()
    except Exception:
        return None


def url_index(url: str) -> int:
    m = re.match(r"https://photos\.google\.com/u/(\d+)(?:/|$)", url)
    return int(m.group(1)) if m else 0


def with_index(url: str, n: int) -> str:
    """The same Google Photos link, opened as account number n."""
    return re.sub(r"^https://photos\.google\.com/(?:u/\d+/)?", f"{HOME}u/{n}/", url)


def as_user(url: str, n: int) -> str:
    """A Google download link, fetched as account number n (without this, Google assumes the first)."""
    if not n:
        return url
    url = re.sub(r"([?&])authuser=[^&]*&?", r"\1", url).rstrip("?&")
    return f"{url}{'&' if '?' in url else '?'}authuser={n}"


def find(page, wanted: str | None = None) -> dict[str, int]:
    """{email: number} of accounts signed in to the tool's Chrome. Stops (on that page) at `wanted`."""
    out: dict[str, int] = {}
    for n in range(MAX_ACCOUNTS):
        page.goto(f"{HOME}u/{n}/", wait_until="domcontentloaded")
        if not page.url.startswith(HOME):
            continue  # signed out: Google shows its sign-in page for this one
        if url_index(page.url) != n:
            break     # past the last account: Google goes back to the first
        email = page_email(page)
        if email:
            out[email] = n
            if same(email, wanted):
                break
    return out


def open_account(page, work: str) -> int:
    """Leave `page` on the chosen account's Google Photos and return its number, or stop."""
    email = email_of(work)
    if not email:
        page.goto(HOME, wait_until="domcontentloaded")
        return url_index(page.url)
    while True:
        found = find(page, email)
        n = next((i for e, i in found.items() if same(e, email)), None)
        if n is not None:
            return n
        print(f"\n{email} isn't signed in to the tool's Chrome window"
              + (f" (found: {', '.join(found)})." if found else "."))
        if not sys.stdin.isatty():
            raise SystemExit("Sign in to it there (profile picture -> Add another account), then run this again.")
        page.goto(ADD_ACCOUNT, wait_until="domcontentloaded")
        input("Sign in to it there, then press Enter here (Ctrl+C to stop)...")


def detect(base: str, add: bool = False) -> list[str]:
    """Open the tool's Chrome, optionally let the user sign in to one more account, and list them all."""
    from playwright.sync_api import sync_playwright
    from . import deleter
    print("Opening the tool's own Chrome window (separate profile, not your normal Chrome)...")
    deleter.start_chrome(profile_dir(base))
    with sync_playwright() as p:
        browser = p.chromium.connect_over_cdp(f"http://127.0.0.1:{deleter.PORT}")
        ctx = browser.contexts[0]
        page = ctx.new_page()
        page.set_default_timeout(60000)
        try:
            deleter.wait_for_sign_in(ctx, page)
            if add:
                page.goto(ADD_ACCOUNT, wait_until="domcontentloaded")
                input("Sign in to the other account in that window, then press Enter here...")
            emails = list(find(page))
        finally:
            page.close()
    data = _read(base)
    seen = known(base)
    data["seen"] = seen + [e for e in emails if not any(same(e, x) for x in seen)]
    _write(base, data)
    return emails
