#!/data/data/com.termux/files/usr/bin/sh
# gratux / code / open - open files and folders in the Gratux IDE (like VS Code's `code`)
#
#   code .              open the current folder as the workspace (explorer follows)
#   code <folder>       open that folder
#   code <file>         open the file in the editor (created when it does not exist)
#   code <file>:12      a ":line[:col]" suffix is accepted (file opens, line is ignored)
#   code a.js b.js dir  several targets: folder sets the workspace, last file is shown
#   code                same as "code ."
# Flags such as -r, -n, -g, -w, --reuse-window are accepted and ignored.

usage() {
    echo "Usage: code [options] [file|folder ...]"
    echo "  code .          open current folder in the Gratux explorer"
    echo "  code app.py     open (or create) app.py in the editor"
}

# The IDE watches this one file and reads a single path from it.
req="${GRATUX_OPEN_FILE:-/data/data/com.termux/files/usr/var/run/gratux/open_request}"
mkdir -p "$(dirname "$req")" 2>/dev/null || { echo "code: cannot create $(dirname "$req")" >&2; exit 1; }

list="$req.$$.list"
: > "$list" || { echo "code: cannot write $list" >&2; exit 1; }

n=0
[ $# -eq 0 ] && set -- .

for arg in "$@"; do
    case "$arg" in
        -h|--help) usage; rm -f "$list"; exit 0 ;;
        -v|--version) echo "gratux 0.1.0"; rm -f "$list"; exit 0 ;;
        -*) continue ;;
    esac

    base="$arg"
    # file.js:12 or file.js:12:5 -> file.js (only when the literal name is missing)
    if [ ! -e "$base" ]; then
        stripped="$(printf '%s' "$base" | sed -E 's/(:[0-9]+){1,2}$//')"
        [ -e "$stripped" ] && base="$stripped"
    fi

    if [ -d "$base" ]; then
        final="$(cd "$base" 2>/dev/null && pwd)"
    else
        dir="$(dirname "$base")"
        name="$(basename "$base")"
        if [ ! -d "$dir" ]; then
            mkdir -p "$dir" 2>/dev/null || { echo "code: cannot create folder $dir" >&2; continue; }
        fi
        full="$(cd "$dir" 2>/dev/null && pwd)"
        final="$full/$name"
        if [ ! -e "$final" ]; then
            : > "$final" 2>/dev/null || { echo "code: cannot create $final" >&2; continue; }
            echo "code: created $final"
        fi
    fi

    [ -n "$final" ] || continue
    printf '%s\n' "$final" >> "$list"
    echo "Opening $final in Gratux..."
    n=$((n + 1))
done

if [ "$n" -eq 0 ]; then
    rm -f "$list"
    exit 1
fi

# Hand the targets over one at a time, waiting (max 2s) for the IDE to take each.
while IFS= read -r target; do
    i=0
    while [ -e "$req" ] && [ "$i" -lt 20 ]; do
        sleep 0.1
        i=$((i + 1))
    done
    # Atomic: the IDE never sees a half-written request.
    printf '%s\n' "$target" > "$req.$$.tmp" && mv -f "$req.$$.tmp" "$req"
done < "$list"
rm -f "$list"
