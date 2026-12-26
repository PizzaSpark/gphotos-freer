"""The tool's own Chrome window: starts it with its own profile and a debugging port, and waits for
the user to sign in to Google by hand (never automated). Playwright then attaches to it."""
from __future__ import annotations

import os
import socket
import subprocess
import time

CHROME_PATHS = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    os.path.expandvars(r"%LOCALAPPDATA%\Google\Chrome\Application\chrome.exe"),
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
] if os.name == "nt" else [
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    os.path.expanduser("~/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"),
    "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
]
PORT = 9333


def find_chrome() -> str:
    for p in CHROME_PATHS:
        if os.path.exists(p):
            return p
    raise SystemExit("Chrome or Edge not found.")


def _port_open(port: int) -> bool:
    with socket.socket() as s:
        s.settimeout(0.5)
        return s.connect_ex(("127.0.0.1", port)) == 0


def start_chrome(profile_dir: str) -> None:
    if _port_open(PORT):
        return
    profile_dir = os.path.abspath(profile_dir)  # Chrome ignores relative profile paths
    os.makedirs(profile_dir, exist_ok=True)
    subprocess.Popen([find_chrome(), f"--remote-debugging-port={PORT}", f"--user-data-dir={profile_dir}",
                      "--no-first-run", "--no-default-browser-check", "--window-size=1280,900",
                      "https://photos.google.com/"],
                     # On a Mac, Chrome would write its log into the menu and close on Ctrl+C.
                     **({} if os.name == "nt" else {"start_new_session": True, "stdout": subprocess.DEVNULL,
                                                    "stderr": subprocess.DEVNULL}))
    for _ in range(60):
        if _port_open(PORT):
            return
        time.sleep(0.5)
    raise SystemExit("Chrome did not start.")


def _signed_in(ctx) -> bool:
    names = {c["name"] for c in ctx.cookies("https://photos.google.com")}
    return bool(names & {"SID", "__Secure-1PSID", "__Secure-3PSID"})


def wait_for_sign_in(ctx, page) -> None:
    """Wait until the tool's Chrome window is signed in to Google. Never types anything itself."""
    if not _signed_in(ctx):
        page.goto("https://accounts.google.com/ServiceLogin?continue=https://photos.google.com/",
                  wait_until="domcontentloaded")
        print("\nSign in to Google in the tool's Chrome window. Waiting (this can take a while)...")
        while not _signed_in(ctx):
            time.sleep(2)
    for attempt in range(3):
        try:
            page.goto("https://photos.google.com/", wait_until="commit", timeout=120000)
            break
        except Exception:
            if attempt == 2:
                raise
            time.sleep(5)
    for _ in range(30):
        if "photos.google.com" in page.url and "/about" not in page.url:
            print("Signed in.")
            return
        time.sleep(1)
    raise SystemExit("Signed in, but Google Photos didn't open. Check the Chrome window.")
