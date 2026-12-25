"""`auth`: get the Google Photos sign-in token, for direct PC uploads.

The easy way is browser_sign_in (below). The older way captures it from a phone or emulator:

ReVanced GmsCore logs the Photos sign-in request. This watches the emulator's log for it and
writes the token to gp_auth.txt in the folder of the account it belongs to (see accounts.py). The token is never printed: treat that file like a
password (it's in .gitignore; never share it).
"""
from __future__ import annotations

import os
import re
import subprocess
import time

from . import accounts

MARK = "auth%2Fphotos.native"
_TOKEN = re.compile(r"(androidId=\S+)")


def auth_path(work: str) -> str:
    return os.path.join(work, "gp_auth.txt")


def load(work: str) -> str | None:
    """The account's token. A token that belongs to a different account counts as no token."""
    p = auth_path(work)
    if os.path.exists(p):
        with open(p, encoding="utf-8") as f:
            token = f.read().strip() or None
    else:
        token = os.environ.get("GP_AUTH_DATA")
    email = accounts.email_of(work)
    if token and email and not accounts.same(accounts.token_email(token), email):
        return None
    return token


def _save(work: str, token: str) -> str | None:
    """Save a captured token under its own account; None if it's not the account we're waiting for."""
    email = accounts.token_email(token)
    wanted = accounts.email_of(work)
    if not email or (wanted and not accounts.same(email, wanted)):
        return None
    base = accounts.base_of(work)
    folder = work if wanted else accounts.folder_for(base, email)
    os.makedirs(folder, exist_ok=True)
    with open(auth_path(folder), "w", encoding="utf-8") as f:
        f.write(token)
    accounts.remember(base, os.path.basename(folder))
    print(f"Got the sign-in for {email}. Saved to {os.path.abspath(auth_path(folder))} (keep this file private).")
    return folder


def capture(work: str, serial: str | None = None, timeout_min: float = 15) -> int:
    from .device import adb_path
    base = [adb_path()] + (["-s", serial] if serial else [])
    # Already in the log from an earlier sign-in?
    dump = subprocess.run(base + ["logcat", "-d", "-v", "raw"], capture_output=True, text=True,
                          encoding="utf-8", errors="replace").stdout
    for line in reversed(dump.splitlines()):
        m = _TOKEN.search(line) if MARK in line else None
        if m and _save(work, m.group(1).strip()):
            return 0
    wanted = accounts.email_of(work)
    print("Watching the device for the Google Photos sign-in" + (f" of {wanted}..." if wanted else "..."))
    print("If nothing appears within a minute: in the emulator, open the 'microG Settings' app ->")
    print("Accounts -> remove your account, then open Photos and sign in again (you type it yourself).")
    proc = subprocess.Popen(base + ["logcat", "-v", "raw"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                            text=True, encoding="utf-8", errors="replace")
    end = time.time() + timeout_min * 60
    try:
        for line in proc.stdout:
            if MARK in line:
                m = _TOKEN.search(line)
                if m and _save(work, m.group(1).strip()):
                    return 0
                if m:
                    print("  Saw a sign-in for a different account; still waiting.")
            if time.time() > end:
                break
    finally:
        proc.kill()
    print("Timed out without seeing the sign-in. Try removing and re-adding the account as described.")
    return 2


# ---------------------------------------------------------------- sign in with a browser instead

# Google's own sign-in page for adding an account to an Android device. When it finishes it leaves a
# one-time code in the oauth_token cookie, which is swapped for the same kind of token a phone gets.
EMBEDDED_SETUP = "https://accounts.google.com/EmbeddedSetup"
AUTH_URL = "https://android.googleapis.com/auth"
PHOTOS_APP = "com.google.android.apps.photos"
PHOTOS_SIG = "24bb24c05e47e0aefa68a58a766179d9b613a600"  # public fingerprint of Google's Photos app
_DEVICE = {"device_country": "us", "operatorCountry": "us", "lang": "en_US", "sdk_version": "36",
           "google_play_services_version": "250932000", "source": "android"}


def _exchange(code: str, email: str, android_id: str) -> dict[str, str]:
    """Swap the one-time code for a long-lived token. Returns Google's answer as a dict."""
    import requests
    r = requests.post(AUTH_URL, timeout=60, headers={"User-Agent": "GoogleAuth/1.4", "device": android_id}, data={
        **_DEVICE, "accountType": "HOSTED_OR_GOOGLE", "Email": email, "has_permission": "1", "add_account": "1",
        "ACCESS_TOKEN": "1", "Token": code, "service": "ac2dm", "androidId": android_id,
        "client_sig": PHOTOS_SIG, "callerSig": PHOTOS_SIG, "droidguard_results": "dummy123"})
    return dict(line.split("=", 1) for line in r.text.splitlines() if "=" in line)


def _auth_data(email: str, android_id: str, token: str) -> str:
    from urllib.parse import urlencode
    return urlencode({"androidId": android_id, "app": PHOTOS_APP, "client_sig": PHOTOS_SIG, "callerPkg": PHOTOS_APP,
                      "callerSig": PHOTOS_SIG, "Email": email, **_DEVICE, "oauth2_foreground": "1",
                      "service": "oauth2:openid https://www.googleapis.com/auth/mobileapps.native "
                                 "https://www.googleapis.com/auth/photos.native", "Token": token})


def browser_sign_in(work: str, timeout_min: float = 15) -> int:
    """Get the token by signing in on Google's page in the tool's Chrome: no phone or emulator.

    The user types everything themselves. Codes and tokens are never printed.
    """
    import secrets
    from playwright.sync_api import sync_playwright
    from . import deleter
    if not accounts.email_of(work):
        work = accounts.folder_for(work, input("Your Google account's email: "))
    wanted = accounts.email_of(work)
    print("Opening Google's sign-in page in the tool's own Chrome window...")
    deleter.start_chrome(accounts.profile_dir(work))
    code = None
    with sync_playwright() as p:
        ctx = p.chromium.connect_over_cdp(f"http://127.0.0.1:{deleter.PORT}").contexts[0]

        def cookie():
            return next((c["value"] for c in ctx.cookies(EMBEDDED_SETUP) if c["name"] == "oauth_token"), None)

        old = cookie()
        page = ctx.new_page()
        try:
            page.goto(EMBEDDED_SETUP, wait_until="domcontentloaded", timeout=60000)
            page.bring_to_front()
            print(f"Sign in as {wanted} there and click 'I agree'. "
                  "If it then keeps loading forever, that's fine.\n"
                  "If Google asks whether the account is for you or a child, pick the first option (for yourself).",
                  flush=True)
            end = time.time() + timeout_min * 60
            while time.time() < end and not page.is_closed():
                now = cookie()
                if now and now != old:
                    code = now
                    break
                time.sleep(1)
        finally:
            if not page.is_closed():
                page.close()
    if not code:
        print("Stopped: the sign-in wasn't finished.")
        return 2

    android_id = secrets.token_hex(8)
    res = _exchange(code, wanted, android_id)
    token, email = res.get("Token"), (res.get("Email") or wanted).lower()
    if not token:
        print(f"Google didn't give a token ({res.get('Error', 'no reason given')}).")
        return 2
    if not accounts.same(email, wanted):
        print(f"You signed in as {email}, not {wanted}. Nothing was saved.")
        return 2
    data = _auth_data(email, android_id, token)
    try:  # does Google Photos accept it?
        from gpmc import Client
        ok = bool(Client(auth_data=data).api.bearer_token)
    except Exception as e:
        print(f"Google Photos didn't accept the token ({e.__class__.__name__}).")
        ok = False
    if not ok or not _save(work, data):
        print("Nothing was saved.")
        return 2
    return 0
