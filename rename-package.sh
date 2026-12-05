#!/usr/bin/env bash
# Renames the Kotlin/Java package  com.gratux.app  ->  com.gratux  everywhere:
#   * moves  .../com/gratux/app/*  up to  .../com/gratux/
#   * rewrites "package", "import", namespace, manifest, docs, scripts, proguard, JNI names
#   * removes stale build output
#
# Usage (from the project root, the folder that contains settings.gradle.kts):
#   bash rename-package.sh --dry-run    # only show what would change
#   bash rename-package.sh              # do it
#
# Commit first (git add -A && git commit) so you can undo with: git reset --hard
set -euo pipefail

OLD_DOT='com.gratux.app'
OLD_PATH='com/gratux/app'
OLD_JNI='com_gratux_app'
NEW_DOT='com.gratux'
NEW_PATH='com/gratux'
NEW_JNI='com_gratux'

DRY=0
[ "${1:-}" = "--dry-run" ] && DRY=1

if [ ! -f settings.gradle.kts ] || [ ! -d app/src ]; then
  echo "Run this from the project root (the folder with settings.gradle.kts and app/)." >&2
  exit 1
fi

run() {
  if [ "$DRY" -eq 1 ]; then echo "[dry-run] $*"; else "$@"; fi
}

# Portable in-place sed (GNU: -i, BSD/macOS: -i '')
if sed --version >/dev/null 2>&1; then SED_I=(sed -i); else SED_I=(sed -i ''); fi

EXCLUDES=(--exclude-dir=.git --exclude-dir=build --exclude-dir=.gradle --exclude-dir=.kotlin
          --exclude-dir=node_modules --exclude-dir=.idea
          --exclude='*.bundle.js' --exclude=rename-package.sh)

echo "== 1/3  Rewriting text files (package, import, namespace, manifest, docs...) =="
count=0
while IFS= read -r -d '' f; do
  echo "  edit: $f"
  run "${SED_I[@]}" \
    -e "s#${OLD_PATH}#${NEW_PATH}#g" \
    -e "s/com\.gratux\.app/${NEW_DOT}/g" \
    -e "s/${OLD_JNI}/${NEW_JNI}/g" \
    "$f"
  count=$((count + 1))
done < <(grep -rIlF --null "${EXCLUDES[@]}" -e "$OLD_DOT" -e "$OLD_PATH" -e "$OLD_JNI" . || true)
echo "  $count file(s) rewritten."

echo "== 2/3  Moving source folders com/gratux/app/* -> com/gratux/ =="
moved=0
while IFS= read -r -d '' dir; do
  parent="$(dirname "$dir")"
  echo "  folder: $dir  ->  $parent"
  for item in "$dir"/* "$dir"/.[!.]*; do
    [ -e "$item" ] || continue
    name="$(basename "$item")"
    if [ -e "$parent/$name" ]; then
      echo "CONFLICT: $parent/$name already exists, aborting." >&2
      exit 1
    fi
    run mv "$item" "$parent/$name"
    moved=$((moved + 1))
  done
  run rmdir "$dir"
done < <(find . -type d -path '*/com/gratux/app' \
           -not -path '*/.git/*' -not -path '*/build/*' -not -path '*/node_modules/*' -print0)
echo "  $moved item(s) moved."

echo "== 3/3  Removing stale build output =="
run rm -rf app/build .kotlin

echo
if [ "$DRY" -eq 1 ]; then
  echo "Dry run finished, nothing was changed."
else
  left="$(grep -rIlF "${EXCLUDES[@]}" -e "$OLD_DOT" -e "$OLD_PATH" . || true)"
  if [ -n "$left" ]; then
    echo "Still mentioning the old name (check by hand):"
    echo "$left"
  else
    echo "Done. No references to $OLD_DOT are left."
  fi
  echo "Next: Android Studio -> File > Sync Project, then Build > Clean Project, then Run."
fi
