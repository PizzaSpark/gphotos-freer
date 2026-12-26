#!/bin/bash
# Installs or updates gphotos-freer on a Mac, then opens it. Paste this into Terminal:
#   /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/PizzaSpark/gphotos-freer/main/install.sh)"
#
# Goes into ~/gphotos-freer (set GPHOTOS_FREER_DIR first to use another folder).
# Running it again updates the program and leaves your sign-ins, scans and progress (work) alone.
set -u
SOURCE="${GPHOTOS_FREER_SOURCE:-https://github.com/PizzaSpark/gphotos-freer/archive/refs/heads/main.tar.gz}"
ITEMS="gphotos_freer pyproject.toml Start.command README.md LICENSE"

fail() { printf '\n%s\n' "$1"; exit 1; }

# Puts the old files back if anything goes wrong halfway.
swap() {
  local new="$1" old="$2" dest="$3" n
  mkdir -p "$old" || return 1
  for n in $ITEMS; do
    if [ -e "$dest/$n" ]; then mv "$dest/$n" "$old/$n" || return 1; fi
    if [ -e "$new/$n" ]; then mv "$new/$n" "$dest/$n" || return 1; fi
  done
}

restore() {
  local old="$1" dest="$2" n
  for n in $ITEMS; do
    if [ -e "$old/$n" ]; then rm -rf "${dest:?}/$n"; mv "$old/$n" "$dest/$n"; fi
  done
}

# A tiny app that opens Terminal with the tool, so it shows up in Spotlight and Launchpad.
add_app() {
  local dest="$1" app="$HOME/Applications/gphotos-freer.app"
  rm -rf "$app" && mkdir -p "$app/Contents/MacOS" || return 1
  cat > "$app/Contents/Info.plist" <<'END' || return 1
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleName</key><string>gphotos-freer</string>
<key>CFBundleIdentifier</key><string>com.seanti.gphotos-freer</string>
<key>CFBundleExecutable</key><string>gphotos-freer</string>
<key>CFBundlePackageType</key><string>APPL</string>
</dict></plist>
END
  printf '#!/bin/bash\nexec open -a Terminal %q\n' "$dest/Start.command" > "$app/Contents/MacOS/gphotos-freer" &&
    chmod +x "$app/Contents/MacOS/gphotos-freer"
}

main() {
  [ "$(uname)" = Darwin ] || fail "This is for Macs. On Windows, use the PowerShell command in the README."
  local dest="${GPHOTOS_FREER_DIR:-$HOME/gphotos-freer}" tmp n
  mkdir -p "$dest" && dest="$(cd "$dest" && pwd)" || fail "Couldn't make the folder $dest."
  [ ! -e "$dest/.git" ] || fail "$dest is a git clone. Update it with: git pull"
  ! pgrep -qf "^$dest/.venv/bin/python|^.venv/bin/python -m gphotos_freer" || fail "gphotos-freer is open. Close it, then run this again."
  if [ ! -d "$dest/gphotos_freer" ] && [ -n "$(ls -A "$dest")" ]; then
    fail "$dest already has something else in it. Move that away, or set GPHOTOS_FREER_DIR to another folder."
  fi

  printf '\n%s gphotos-freer in %s\n' "$([ -d "$dest/gphotos_freer" ] && echo Updating || echo Installing)" "$dest"
  tmp="$dest/.update"
  rm -rf "$tmp" && mkdir -p "$tmp/new" || fail "Couldn't write to $dest."
  curl -fsSL "$SOURCE" -o "$tmp/main.tar.gz" && tar -xzf "$tmp/main.tar.gz" -C "$tmp/new" --strip-components 1 ||
    { rm -rf "$tmp"; fail "Couldn't download it. Check your internet and run this again. Nothing was changed."; }
  for n in gphotos_freer/__main__.py pyproject.toml Start.command; do
    [ -f "$tmp/new/$n" ] || { rm -rf "$tmp"; fail "The download is incomplete. Run this again to retry. Nothing was changed."; }
  done
  if ! swap "$tmp/new" "$tmp/old" "$dest"; then
    restore "$tmp/old" "$dest"
    rm -rf "$tmp"
    fail "Couldn't replace the files in $dest, so the old version was put back."
  fi
  rm -rf "$tmp"
  chmod +x "$dest/Start.command"

  if add_app "$dest"; then
    printf '\nReady. Next time, open gphotos-freer with Spotlight (Cmd+Space). To update, run this command again.\n'
  else
    printf '\nReady. Next time, open %s/Start.command.\n' "$dest"
  fi
  [ -n "${GPHOTOS_FREER_NO_START:-}" ] || exec "$dest/Start.command"
}

main "$@"
