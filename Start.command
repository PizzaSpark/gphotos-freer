#!/bin/bash
# For Macs. Double-click it, or run ./Start.command: installs what's missing (after asking), then opens the menu.
# Everything goes into this folder: Python and ExifTool into .tools, the tool's parts into .venv, your photos and
# sign-ins into work. Needs no admin password. Written for the old bash (3.2) that comes with macOS.
set -u
EXIFTOOL=13.71

stop_here() { printf '\n%s\n' "$1"; exit 1; }

has_browser() {
  local app
  for app in "/Applications/Google Chrome.app" "$HOME/Applications/Google Chrome.app" "/Applications/Microsoft Edge.app"; do
    [ -d "$app" ] && return 0
  done
  return 1
}

has_exiftool() { command -v exiftool >/dev/null || [ -x .tools/exiftool/exiftool ]; }

install_uv() {  # a small program that downloads Python and the tool's parts
  curl -fsSL https://astral.sh/uv/install.sh | env UV_UNMANAGED_INSTALL="$PWD/.tools/uv" sh >/dev/null 2>&1
  [ -x .tools/uv/uv ]
}

install_exiftool() {
  rm -rf .tools/exiftool.new && mkdir -p .tools/exiftool.new &&
    curl -fsSL "https://github.com/exiftool/exiftool/archive/refs/tags/$EXIFTOOL.tar.gz" -o .tools/exiftool.tar.gz &&
    tar -xzf .tools/exiftool.tar.gz -C .tools/exiftool.new --strip-components 1 &&
    [ "$(.tools/exiftool.new/exiftool -ver)" = "$EXIFTOOL" ] &&
    rm -rf .tools/exiftool && mv .tools/exiftool.new .tools/exiftool && rm -f .tools/exiftool.tar.gz
}

main() {
  cd "$(dirname "${BASH_SOURCE[0]}")" || exit 1
  [ "$(uname)" = Darwin ] || stop_here "This is for Macs. On Windows, use Start.bat."
  local answer code want py=.venv/bin/python
  export UV_PYTHON_INSTALL_DIR="$PWD/.tools/python" UV_CACHE_DIR="$PWD/.tools/cache" UV_PYTHON_PREFERENCE=only-managed

  if [ ! -x .tools/uv/uv ] || ! has_exiftool; then
    printf '\nThis tool needs a few free programs. They go into this folder, not into the rest of your Mac:\n'
    [ -x .tools/uv/uv ] || echo "  - Python (with uv, which downloads it)"
    has_exiftool || echo "  - ExifTool (reads and writes photo dates)"
    read -r -p "Download them now? [Y/n] " answer || exit 1
    case "$answer" in [nN]*) stop_here "Nothing was installed." ;; esac
    mkdir -p .tools
    [ -x .tools/uv/uv ] || install_uv || stop_here "Couldn't download uv. Check your internet and try again."
    has_exiftool || install_exiftool || stop_here "Couldn't download ExifTool. Check your internet and try again."
  fi

  while ! has_browser; do
    printf '\nGoogle Chrome is missing too. Its download page opens now. Drag Chrome into Applications as it says.\n'
    open "https://www.google.com/chrome/"
    read -r -p "Press Enter once Chrome is in Applications (or press Ctrl+C to stop)... " answer || exit 1
  done

  # Reinstalled when pyproject.toml changes, or when this folder was moved (its parts remember where they were).
  want="$(shasum -a 256 pyproject.toml | cut -d' ' -f1) $PWD"
  if [ "$(cat .venv/installed.txt 2>/dev/null)" != "$want" ]; then
    printf '\nSetting up the tool (first time only, a minute or two)...\n'
    rm -rf .venv
    .tools/uv/uv venv --quiet --python 3.13 .venv && .tools/uv/uv pip install --quiet --python "$py" -e . ||
      stop_here "Couldn't download the tool's parts. Check your internet and try again."
    printf '%s\n' "$want" > .venv/installed.txt
  fi

  export PATH="$PATH:$PWD/.tools/exiftool"
  export GPHOTOS_FREER_LAUNCHER=1  # lets the menu offer updates
  caffeinate -i "$py" -m gphotos_freer "$@"  # keeps the Mac awake while the tool is open
  code=$?
  [ $code -eq 77 ] || exit $code

  # 77: the user picked Update. The installer updates this folder, then opens the new version.
  local installer
  installer="$(curl -fsSL https://raw.githubusercontent.com/PizzaSpark/gphotos-freer/main/install.sh)" ||
    stop_here "Couldn't download the update. Check your internet and try again. Nothing was changed."
  GPHOTOS_FREER_DIR="$PWD" exec /bin/bash -c "$installer"
}

main "$@"
