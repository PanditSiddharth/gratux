#!/bin/sh
# Regenerate docs/Gratux-Documentation.pdf from docs/gratux-documentation.html.
# Needs Google Chrome (or Chromium); set CHROME=/path/to/chrome to override.
# This runs on a PC, not inside Gratux (Termux has no Chrome).
set -eu
cd "$(dirname "$0")"
CHROME="${CHROME:-google-chrome}"
command -v "$CHROME" >/dev/null 2>&1 || {
    echo "error: $CHROME not found; set CHROME=/path/to/chrome" >&2
    exit 1
}
"$CHROME" --headless=new --disable-gpu --no-sandbox --no-pdf-header-footer \
    --print-to-pdf=Gratux-Documentation.pdf "file://$PWD/gratux-documentation.html"
echo "wrote $PWD/Gratux-Documentation.pdf"
