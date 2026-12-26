#!/bin/bash
# Runs the Mac installer and launcher for real. Only for a throwaway Mac: it writes to ~/gphotos-freer.
set -euo pipefail
repo="$(cd "$(dirname "$0")/.." && pwd)"
dest="$HOME/gphotos-freer"
[ ! -e "$dest" ] || { echo "$dest already exists"; exit 1; }
work="$(mktemp -d)"
git -C "$repo" archive --prefix=x/ -o "$work/main.tar.gz" HEAD
export GPHOTOS_FREER_SOURCE="file://$work/main.tar.gz"
step() { printf '\n=== %s\n' "$1"; }
has() { grep -q -- "$2" "$1" || { echo "MISSING: $2"; cat "$1"; exit 1; }; }

step "Install, with the system's own bash"
GPHOTOS_FREER_NO_START=1 /bin/bash -c "$(cat "$repo/install.sh")"
[ ! -e "$dest/tests" ] && [ ! -e "$dest/.update" ]

step "Saying no installs nothing"
echo n | "$dest/Start.command" > "$work/no.txt" && exit 1
has "$work/no.txt" "Nothing was installed"

step "First start: downloads everything, then the menu opens and exits"
printf 'y\n7\n' | "$dest/Start.command" | tee "$work/first.txt"
has "$work/first.txt" "What do you want to do?"
[ -x "$dest/.tools/exiftool/exiftool" ] || command -v exiftool

step "Second start: nothing to set up"
printf '7\n' | "$dest/Start.command" > "$work/second.txt"
has "$work/second.txt" "What do you want to do?"
grep -q "Setting up" "$work/second.txt" && exit 1

step "ExifTool, Chrome and Playwright"
cd "$dest"
PATH="$PATH:$dest/.tools/exiftool" .venv/bin/python - <<'END'
import os, tempfile
from playwright.sync_api import sync_playwright
from gphotos_freer import deleter, inbox, takeout
from gphotos_freer.prepare import ExifTool
d = tempfile.mkdtemp()
src, out = os.path.join(d, "My Photos"), os.path.join(d, "out")
os.makedirs(src); os.makedirs(out)
deleter.start_chrome(os.path.join(d, "profile"))
with sync_playwright() as p:
    b = p.chromium.connect_over_cdp(f"http://127.0.0.1:{deleter.PORT}")
    page = b.contexts[0].pages[0]
    page.goto("https://photos.google.com/", wait_until="domcontentloaded")
    print("Chrome", b.version, "opened", page.url.split("?")[0])
    page.screenshot(path=os.path.join(src, "IMG_20250107_154557.jpg"), type="jpeg")
    b.new_browser_cdp_session().send("Browser.close")
et = ExifTool()
copy, added = inbox._stage(et, inbox.collect([src])[0], out, set())
date = et.run("-s3", "-DateTimeOriginal", copy).strip()
et.close()
print("ExifTool wrote", date)
assert added and date == "2025:01:07 15:45:57", (added, date)
END

step "Updating from the menu keeps the saved data"
mkdir -p work && echo keep > work/mine.txt
mkdir "$work/bin"
printf '#!/bin/bash\ncase "$*" in *main/install.sh) cat "%s/install.sh" ;; *) exec /usr/bin/curl "$@" ;; esac\n' "$repo" > "$work/bin/curl"
mv .venv/bin/python .venv/bin/python.real
printf '#!/bin/bash\n[ -e "%s/asked" ] && exec "%s/.venv/bin/python.real" "$@"\ntouch "%s/asked"; exit 77\n' "$work" "$dest" "$work" > .venv/bin/python
chmod +x .venv/bin/python "$work/bin/curl"
printf '7\n' | PATH="$work/bin:$PATH" ./Start.command > "$work/update.txt"
has "$work/update.txt" "Updating gphotos-freer"
has "$work/update.txt" "What do you want to do?"
[ "$(cat work/mine.txt)" = keep ]
mv .venv/bin/python.real .venv/bin/python

step "A failed download changes nothing"
GPHOTOS_FREER_SOURCE="file://$work/nothing" /bin/bash "$repo/install.sh" > "$work/failed.txt" && exit 1
has "$work/failed.txt" "Nothing was changed"
[ -f gphotos_freer/__main__.py ]

step "The app opens Terminal"
open "$HOME/Applications/gphotos-freer.app"
for _ in $(seq 20); do pgrep -f "python -m gphotos_freer" && break; sleep 2; done
pgrep -f "python -m gphotos_freer" >/dev/null

step "Not updated while it's open"
/bin/bash "$repo/install.sh" > "$work/open.txt" && exit 1
has "$work/open.txt" "is open"
echo; echo "All good."
