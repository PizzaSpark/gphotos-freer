"""Pick-a-number menus: plain `gphotos-freer` and `gphotos-freer setup`."""
from __future__ import annotations

import json
import os
import shlex
import shutil
import subprocess
import sys
import time
import traceback

SETUP_SCRIPT = os.path.join(os.path.dirname(__file__), "setup-android.ps1")


def choose(question: str, options: list[str], default: int = 1) -> int:
    """Show numbered options, return the picked number (0 = the last option when it's 'Back/Exit')."""
    print(f"\n{question}")
    for i, o in enumerate(options, 1):
        print(f"  [{i}] {o}")
    while True:
        a = input(f"Pick 1-{len(options)} [{default}]: ").strip()
        if not a:
            return default
        if a.isdigit() and 1 <= int(a) <= len(options):
            return int(a)
        print("  Please type one of the numbers.")


def ask(question: str, default: str = "") -> str:
    a = input(f"{question}{f' [{default}]' if default else ''}: ").strip().strip('"').strip("'")
    return a or default


def dropped(text: str) -> list[str]:
    """The files in what was typed or dragged in. A Mac writes My\\ Photos for "My Photos", and can add several."""
    if os.name == "nt" or not text or os.path.exists(text):
        text = text.strip('"').strip("'")
        return [text] if text else []
    try:
        paths = [os.path.expanduser(p) for p in shlex.split(text)]
    except ValueError:  # a quote in the name, typed by hand
        return [text]
    missing = [p for p in paths if not os.path.exists(p)]
    if missing:
        raise SystemExit(f"Can't find {missing[0]}")
    return paths


def yes(question: str, default: bool = True) -> bool:
    a = input(f"{question} [{'Y/n' if default else 'y/N'}]: ").strip().lower()
    return default if not a else a.startswith("y")


def ask_number(question: str, default: float) -> float:
    while True:
        a = ask(question, f"{default:g}").replace(",", ".")
        try:
            if 0 < float(a) < 100_000:
                return float(a)
        except ValueError:
            pass
        print("  Please type a number above 0.")


_OFFLINE = ("ConnectionError", "ConnectTimeout", "ReadTimeout", "NameResolutionError")


def attempt(base: str, action):
    """Run a menu action. If it fails, say why and keep the menu open. Returns its result, or None."""
    try:
        return action()
    except EOFError:  # nobody can type any more
        raise
    except SystemExit as e:  # the tool's own "can't do this because..." messages
        if e.code:
            print(f"\n{e.code}")
    except Exception as e:
        if type(e).__name__ in _OFFLINE or "net::ERR_" in str(e):
            print("\nCouldn't reach Google. Check your internet, then try again.")
        else:
            print(f"\nThat stopped because of a problem: {(str(e) or type(e).__name__).splitlines()[0][:300]}")
        os.makedirs(base, exist_ok=True)
        log = os.path.join(base, "error-log.txt")
        with open(log, "a", encoding="utf-8") as f:
            f.write(f"--- {time.strftime('%Y-%m-%d %H:%M:%S')}\n{traceback.format_exc()}\n")
        print(f"Details for a bug report: {os.path.abspath(log)} (look through it before sharing; it can name your files)")
    return None


def pause():
    input("\nPress Enter to go back to the menu...")


# --- Setup -----------------------------------------------------------------------------------

def setup(work: str = "work") -> int:
    from . import accounts, auth
    print("\n=== One-time setup ===")
    if accounts.email_of(work):
        print(f"Account: {accounts.email_of(work)}")
    print("Free uploads need a sign-in token for your Google account. You sign in once to get it.")
    if auth.load(work):
        print(f"\nYou already have a sign-in token ({os.path.abspath(auth.auth_path(work))}).")
        if not yes("Get a new one anyway?", default=False):
            return _setup_browser(work)

    how = choose("How do you want to sign in?", [
        "In a browser window on this computer  (easiest, nothing extra to install)",
        "On an Android phone or emulator with a patched Google Photos  (if the browser way fails)",
        "Back",
    ])
    if how == 3:
        return 0
    if how == 1:
        if auth.browser_sign_in(work) != 0:
            print("That didn't work. Try again, or run setup again and pick the Android way.")
            return 1
        return _setup_browser(work if accounts.email_of(work) else accounts.resolve(work) or work)

    pick = choose("Which Android device will you sign in on?", [
        "My own Android phone, over a USB cable  (downloads adb, ~10 MB)",
        "An emulator on this computer  (downloads ~4 GB, needs Java 17 and ~8 GB disk)",
        "It's already set up (Photos is installed and I'm signed in)",
        "Back",
    ])
    if pick == 4:
        return 0
    if pick in (1, 2):
        if os.name != "nt":
            print("The automatic device setup is Windows-only. Install adb, ReVanced GmsCore and your "
                  "patched Photos yourself, then pick option 3.")
            return 1
        print("\nYou need a ReVanced-patched Google Photos APK (this tool can't include it).")
        print("Make one with ReVanced Manager / CLI, or leave this empty if it's already installed.")
        apk = ask("Path to the patched Photos .apk (Enter to skip)")
        if apk and not os.path.isfile(apk):
            print(f"Can't find {apk}.")
            return 1
        cmd = ["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", SETUP_SCRIPT,
               "-Mode", "phone" if pick == 1 else "emulator"]
        if apk:
            cmd += ["-PhotosApk", os.path.abspath(apk)]
        if subprocess.run(cmd).returncode != 0:
            print("\nDevice setup stopped (see the message above). Fix that and run setup again.")
            return 1

    where = "phone" if pick == 1 else "emulator" if pick == 2 else "device"
    print(f"\nNow, on the {where}: open Photos and sign in to {accounts.email_of(work) or 'your Google account'} (type it yourself).")
    input("Press Enter once you've signed in (or while you're signing in)...")
    if auth.capture(work) != 0:
        return 1
    if not accounts.email_of(work):  # first account: we know which one it is now
        work = accounts.resolve(work) or work
    return _setup_browser(work)


def _setup_browser(work: str) -> int:
    if not yes("\nLast step: check uploads are free (uploads one tiny test image, then trashes it)?"):
        return 0
    from .check import check
    return check(work)


# --- Run -------------------------------------------------------------------------------------

def _scan_summary(work: str) -> tuple[int, float] | None:
    p = os.path.join(work, "space-scan.json")
    if not os.path.exists(p):
        return None
    with open(p, encoding="utf-8") as f:
        found = json.load(f)["found"]
    return len(found), sum(int(x.get("size") or 0) for x in found) / 1e9


def run_menu(work: str = "work") -> int:
    summary = _scan_summary(work)
    os.makedirs(work, exist_ok=True)
    free = shutil.disk_usage(os.path.abspath(work)).free / 1e9
    if summary:
        print(f"\nLast scan: {summary[0]} items taking up {summary[1]:.1f} GB. Free disk here: {free:.0f} GB.")
    else:
        print(f"\nFree disk here: {free:.0f} GB.")
    pick = choose("How much at a time?", [
        "Everything at once  (needs free disk of about the total size + 20%)",
        "In 10 GB rounds  (safe if disk space is tight; you can stop between rounds)",
        "In rounds of a size I pick",
        "Back",
    ], default=1 if summary and free > summary[1] * 1.2 else 2)
    if pick == 4:
        return 0
    chunk = None if pick == 1 else 10.0 if pick == 2 else ask_number("Size per round in GB", 5)
    confirm = yes("Show the review page and ask before moving old copies to Trash?")
    from .pipeline import run
    return run(work, chunk, "all", yes=not confirm)


# --- Accounts --------------------------------------------------------------------------------

def pick_account(base: str) -> str:
    """List the accounts, return the chosen one's work folder (the base folder if there are none)."""
    from . import accounts, auth
    while True:
        emails = accounts.known(base)
        if not emails:
            print("\nNo Google accounts yet.")
        width = max((len(e) for e in emails), default=0)
        rows = [f"{e:<{width}}  " + ("ready" if auth.load(accounts.folder_for(base, e))
                                     else "can scan; needs setup before freeing space or uploading") for e in emails]
        current = accounts.last(base)
        pick = choose("Which Google account?", rows + ["Find or add an account (opens the tool's Chrome window)"]
                      + ([] if emails else ["Back"]),
                      default=emails.index(current) + 1 if current else 1)
        if pick <= len(emails):
            accounts.remember(base, emails[pick - 1])
            return accounts.folder_for(base, emails[pick - 1])
        if pick == len(emails) + 2:
            return base
        found = accounts.detect(base)
        print("Signed in there: " + (", ".join(found) or "none"))
        if len(accounts.known(base)) == len(emails) and yes("No new ones. Sign in to another account now?"):
            accounts.detect(base, add=True)


# --- Main menu -------------------------------------------------------------------------------

def _update_note(version: str) -> str:
    from . import __version__, update
    note = f"  Version {version} is out (you have {__version__}). "
    return note + {"key": "Pick Update below.", "git": "Update with: git pull",
                   "command": "Update with the install command in the README."}[update.how()]


def main_menu(base: str = "work") -> int:
    from . import accounts, auth, update
    checker = update.Checker()
    try:
        attempt(base, lambda: accounts.migrate(base))
        emails = accounts.known(base)
        work = accounts.folder_for(base, emails[0]) if emails else base
        if len(emails) > 1:
            work = attempt(base, lambda: pick_account(base)) or work
        while True:
            print("\n" + "=" * 52)
            print("  gphotos-freer: move Google Photos onto free storage")
            print("=" * 52)
            print("  Account: " + (accounts.email_of(work) or "none yet"))
            print("  Sign-in token: " + ("found" if auth.load(work) else "not set up yet (pick 1)"))
            version = checker.result()
            if version:
                print(_update_note(version))
            options = [
                "Set up (first time)",
                "See your storage and what takes up space",
                "Free up space",
                "Upload photos/videos from this computer",
                "Check uploads are still free",
                "Switch or add an account",
                "Exit",
            ]
            if version and update.how() == "key":
                options.append(f"Update to {version}")
            pick = choose("What do you want to do?", options, default=2 if auth.load(work) else 1)
            if pick == 7:
                return 0
            if pick == 8:
                return update.EXIT_CODE
            if pick == 6 or (pick in (2, 3, 4, 5) and not accounts.email_of(work)):
                work = attempt(base, lambda: pick_account(base)) or work
                if pick == 6 or not accounts.email_of(work):
                    continue
            attempt(base, lambda: _do(pick, work))
            if pick == 1 and not accounts.email_of(work) and accounts.last(base):
                work = accounts.folder_for(base, accounts.last(base))
            pause()
    except (KeyboardInterrupt, EOFError):
        print("\nBye.")
        return 0


def _do(pick: int, work: str) -> None:
    if pick == 1:
        setup(work)
    elif pick == 2:
        from . import storage, web
        web.scan(work)
        storage.storage(work)
    elif pick == 3:
        run_menu(work)
    elif pick == 4:
        paths = dropped(input("Folder or file to upload (you can drag it into this window): ").strip())
        if paths:
            from .inbox import upload
            upload(paths, work)
    elif pick == 5:
        from .check import check
        check(work)
