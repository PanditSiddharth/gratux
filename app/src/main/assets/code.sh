#!/data/data/com.termux/files/usr/bin/sh
# code / open - VS Code style command of the Gratux IDE.
#   code .                 open current folder (workspace + explorer)
#   code <folder>          open a folder as workspace
#   code <file> [file...]  open files in tabs (missing files are created)
#   code app.js:12:5       open at line 12, column 5   (also: code -g app.js:12)
#   echo hi | code -       open stdin as a temporary file
# The app picks the request up from $GRATUX_OPEN_FILE (.open_request) within ~0.5s.

VERSION="0.2.0"
PREFIX="${PREFIX:-$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)}"
FILES_DIR="${GRATUX_FILES_DIR:-${PREFIX%/usr}}"
OPEN_FILE="${GRATUX_OPEN_FILE:-$FILES_DIR/.open_request}"
TMP_DIR="${TMPDIR:-$PREFIX/tmp}"

warn() { printf 'code: %s\n' "$*" >&2; }
die()  { warn "$*"; exit 1; }

usage() {
    cat <<'EOF'
Usage: code [options] [paths...]

  code .                   open the current folder
  code <folder>            open a folder as the workspace
  code <file> [file ...]   open files in tabs; missing files are created
  code app.js:12:5         open app.js at line 12, column 5
  code -g app.js:12        same, VS Code style
  echo hi | code -         open standard input as a temporary file

Options:
  -g, --goto <file:line[:col]>   open a file at a position
  -r, -n, -a                     accepted for compatibility
  -d, --diff <a> <b>             opens both files (no diff view yet)
  -w, --wait                     not supported, ignored
  -v, --version                  print the version
  -h, --help                     show this help
EOF
}

# Writes the request atomically and waits until the IDE has taken it.
send() {
    mkdir -p "$(dirname "$OPEN_FILE")" 2>/dev/null
    i=0
    while [ -e "$OPEN_FILE" ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
    tmp="$OPEN_FILE.$$.tmp"
    printf '%s\n' "$1" > "$tmp" 2>/dev/null || die "cannot write $OPEN_FILE"
    mv -f "$tmp" "$OPEN_FILE" 2>/dev/null || { rm -f "$tmp"; die "cannot write $OPEN_FILE"; }
    i=0
    while [ -e "$OPEN_FILE" ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
    [ -e "$OPEN_FILE" ] && { warn "the IDE has not picked up the request (is Gratux open?)"; return 1; }
    return 0
}

abspath() {
    case "$1" in /*) p="$1" ;; *) p="$PWD/$1" ;; esac
    if [ -d "$p" ]; then (cd "$p" && pwd); return; fi
    d="$(dirname "$p")"; b="$(basename "$p")"
    [ -d "$d" ] && d="$(cd "$d" && pwd)"
    printf '%s/%s\n' "${d%/}" "$b"
}

# "file.js:12" / "file.js:12:5" -> SPEC_PATH, SPEC_LINE, SPEC_COL (an existing path is never split)
split_spec() {
    SPEC_PATH="$1"; SPEC_LINE=""; SPEC_COL=""
    [ -e "$1" ] && return 0
    case "$1" in
        *:[0-9]*:[0-9]*) c="${1##*:}"; rest="${1%:*}"; l="${rest##*:}"; p="${rest%:*}" ;;
        *:[0-9]*)        c=""; l="${1##*:}"; p="${1%:*}" ;;
        *) return 0 ;;
    esac
    case "$l" in ''|*[!0-9]*) return 0 ;; esac
    case "$c" in *[!0-9]*) return 0 ;; esac
    [ -n "$p" ] || return 0
    SPEC_PATH="$p"; SPEC_LINE="$l"; SPEC_COL="$c"
}

LINES=""
add() { LINES="${LINES}$1
"; }

open_target() {
    split_spec "$1"
    full="$(abspath "$SPEC_PATH")"
    if [ -d "$full" ]; then add "$(printf 'dir\t%s' "$full")"; return 0; fi
    case "$SPEC_PATH" in
        */) mkdir -p "$full" 2>/dev/null || { warn "cannot create folder $full"; return 1; }
            add "$(printf 'dir\t%s' "$full")"; return 0 ;;
    esac
    parent="$(dirname "$full")"
    [ -d "$parent" ] || mkdir -p "$parent" 2>/dev/null || { warn "cannot create folder $parent"; return 1; }
    if [ ! -e "$full" ]; then
        : > "$full" 2>/dev/null || { warn "cannot create $full"; return 1; }
        echo "code: created $full"
    fi
    add "$(printf 'file\t%s\t%s\t%s' "$full" "$SPEC_LINE" "$SPEC_COL")"
}

[ $# -eq 0 ] && { usage; exit 0; }

count=0
only_paths=0
while [ $# -gt 0 ]; do
    arg="$1"; shift
    if [ "$only_paths" = 0 ]; then
        case "$arg" in
            -h|--help) usage; exit 0 ;;
            -v|--version) echo "gratux $VERSION"; exit 0 ;;
            -g|--goto|-r|--reuse-window|-n|--new-window|-a|--add) continue ;;
            -w|--wait) warn "--wait is not supported, continuing"; continue ;;
            -d|--diff) warn "no diff view yet, opening both files"; continue ;;
            --list-extensions|--install-extension|--uninstall-extension)
                die "extensions are managed inside the IDE: run 'gratux extensions'" ;;
            --) only_paths=1; continue ;;
            -)
                if [ -t 0 ]; then warn "nothing piped into 'code -'"; continue; fi
                mkdir -p "$TMP_DIR" 2>/dev/null
                f="$TMP_DIR/gratux-stdin-$$.txt"
                cat > "$f" || { warn "cannot read standard input"; continue; }
                add "$(printf 'file\t%s\t\t' "$f")"; count=$((count + 1)); continue ;;
            -*) warn "ignoring unknown option $arg"; continue ;;
        esac
    fi
    open_target "$arg" && count=$((count + 1))
done

[ "$count" -gt 0 ] || exit 1
send "$LINES" || exit 1

