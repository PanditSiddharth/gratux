#!/data/data/com.termux/files/usr/bin/sh
# gratux-doctor - check the Gratux environment (all languages) and repair common problems.
# Usage: gratux-doctor [--fix]      (run it inside your project folder)

FIX=0
[ "$1" = "--fix" ] && FIX=1

ok()   { printf '  [ ok ] %s\n' "$1"; }
bad()  { printf '  [FAIL] %s\n' "$1"; FAILS=$((FAILS + 1)); }
info() { printf '  [info] %s\n' "$1"; }
have() { command -v "$1" >/dev/null 2>&1; }
FAILS=0

echo "Gratux doctor  (prefix: ${PREFIX:-unset})"

echo "-- Environment"
if /usr/bin/env true 2>/dev/null; then
    ok "termux-exec is active (/usr/bin/env and /bin/sh scripts work)"
else
    info "termux-exec is not active: scripts starting with #!/usr/bin/env may say 'not found'"
    info "  -> restart the app, open a NEW terminal; otherwise run: bash <script>"
fi

if [ -f "$SSL_CERT_FILE" ]; then ok "TLS certificates found"; else bad "missing TLS certificates: $SSL_CERT_FILE"; fi

case "$PWD" in
    /storage/*|/sdcard*|/mnt/*)
        bad "this folder is on shared storage: Android blocks running programs and symlinks here"
        info "  -> move the project inside the app: cp -r \"$PWD\" \"$HOME/\"" ;;
    *) ok "project folder allows executables and symlinks" ;;
esac

sdk="${ANDROID_API_LEVEL:-$(getprop ro.build.version.sdk 2>/dev/null)}"
if [ "${sdk:-0}" -ge 31 ] 2>/dev/null; then
    info "Android 12+ may kill busy terminals with '[Process completed (signal 9)]'"
    info "  -> Developer options: 'Disable child process restrictions' (Android 14+), or from a PC:"
    info "     adb shell settings put global settings_enable_monitor_phantom_procs false"
fi

echo "-- Package managers (apt, dpkg, sudo)"
# The real apt cannot install Termux packages into this app. Packages and install scripts
# that call apt / apt-get / dpkg / sudo internally crash unless these commands are the
# Gratux wrappers, which forward the work to sid.
APTC="$PREFIX/libexec/gratux/apt-compat"
mkwrap() { # command name
    rm -f "$PREFIX/bin/$1" &&
        printf '#!/system/bin/sh\nexec "%s" %s "$@"\n' "$APTC" "$1" > "$PREFIX/bin/$1" &&
        chmod 755 "$PREFIX/bin/$1"
}
if have sid; then
    ok "sid is installed"
else
    bad "sid is missing -> restart the Gratux app so it reinstalls its commands"
fi
if [ -x "$APTC" ]; then
    ok "apt compatibility layer is installed"
    for c in apt apt-get apt-cache apt-mark sudo; do
        w="$PREFIX/bin/$c"
        if [ -f "$w" ] && grep -q 'libexec/gratux/apt-compat' "$w" 2>/dev/null; then
            ok "$c is handled by sid"
        elif [ "$FIX" -eq 1 ] && mkwrap "$c"; then
            ok "$c: wrapper recreated"
        else
            bad "$c is not the Gratux wrapper (the real one cannot install Termux packages here) -> run: gratux-doctor --fix"
        fi
    done

    if grep -q GRATUX_DPKG_WRAPPER "$PREFIX/bin/dpkg" 2>/dev/null; then
        if [ -x "$PREFIX/libexec/gratux/dpkg.real" ]; then
            ok "dpkg: install/remove go through sid, queries (-l, -s, -L) use the real dpkg"
        else
            bad "dpkg wrapper has no real dpkg behind it -> restart the Gratux app (it restores dpkg)"
        fi
    else
        bad "dpkg is the original one: dpkg -i would copy files into the wrong app folder -> restart the Gratux app"
    fi

    if apt --version >/dev/null 2>&1; then ok "apt runs"; else bad "apt does not run"; fi
    if [ -n "$(dpkg --print-architecture 2>/dev/null)" ]; then
        ok "dpkg runs ($(dpkg --print-architecture 2>/dev/null))"
    else
        bad "dpkg does not run"
    fi
    if sudo true >/dev/null 2>&1; then
        ok "sudo runs commands directly (there is no root user here)"
    else
        bad "sudo true failed"
    fi
else
    bad "apt compatibility layer is missing ($APTC) -> restart the Gratux app"
fi
if [ -f "$PREFIX/var/lib/dpkg/status" ]; then
    ok "dpkg status database found"
else
    info "no dpkg status database: dpkg -l and apt-cache policy will not know the base packages"
fi
if have sid && sid resolve python >/dev/null 2>&1; then
    ok "package index available (apt search / apt install work)"
else
    info "no package index yet -> run: apt update   (or: sid update)"
fi

echo "-- Languages"
check_tool() { # command package
    if ! have "$1"; then
        info "$1: not installed -> sid install $2"
    elif "$1" --version >/dev/null 2>&1 || "$1" version >/dev/null 2>&1 || "$1" -v >/dev/null 2>&1; then
        ok "$1 starts"
    else
        bad "$1 is installed but does not start -> sid install --force $2"
    fi
}
check_tool python python
check_tool ruby ruby
check_tool php php
check_tool perl perl
check_tool go golang
check_tool rustc rust
check_tool clang clang
check_tool java openjdk-21
check_tool git git

if have python && ! python -m pip --version >/dev/null 2>&1; then
    bad "pip is missing -> run: sid install python-pip"
fi
if have java && [ -z "$JAVA_HOME" ]; then
    info "JAVA_HOME is not set -> open a NEW terminal tab"
fi
if have python || have node; then
    if ! have clang || ! have make; then
        info "packages with native code need a compiler -> sid install clang make pkg-config"
    fi
fi

echo "-- Known language problems"

# Go: pure-Go programs read /etc/resolv.conf. Android has no such file, so Go falls back to
# a DNS server on [::1]:53 and fails with "lookup ... on [::1]:53: connection refused".
# Termux keeps the file at $PREFIX/etc/resolv.conf.
if have go; then
    if [ -s "$PREFIX/etc/resolv.conf" ]; then
        ok "Go: DNS configuration found ($PREFIX/etc/resolv.conf)"
    elif [ "$FIX" -eq 1 ]; then
        mkdir -p "$PREFIX/etc"
        if printf 'nameserver 8.8.8.8\nnameserver 8.8.4.4\n' > "$PREFIX/etc/resolv.conf"; then
            ok "Go: created $PREFIX/etc/resolv.conf"
        else
            bad "Go: could not create $PREFIX/etc/resolv.conf"
        fi
    else
        bad "Go: $PREFIX/etc/resolv.conf is missing, DNS lookups of Go programs fail -> run: gratux-doctor --fix"
    fi
fi

# Python: these packages have no Android wheels on PyPI. pip would compile them for a long
# time and usually fails. The Termux repository ships ready-made builds.
if have python; then
    seen_libs=" "
    for f in requirements.txt pyproject.toml setup.py setup.cfg Pipfile; do
        [ -f "$f" ] || continue
        for lib in numpy scipy matplotlib pandas cryptography pillow; do
            grep -qiE "(^|[^a-z0-9_-])${lib}([^a-z0-9_-]|\$)" "$f" 2>/dev/null || continue
            case "$seen_libs" in *" $lib "*) continue ;; esac
            seen_libs="$seen_libs$lib "
            case "$lib" in
                matplotlib) pkgname=matplotlib ;;
                *) pkgname="python-$lib" ;;
            esac
            if have sid && sid list-installed 2>/dev/null | cut -f1 | grep -qx "$pkgname"; then
                ok "Python: $lib comes from the Termux repository ($pkgname)"
            elif [ "$lib" = pandas ]; then
                info "Python: pandas has to be built against Termux's numpy:"
                info "  -> sid install python-numpy && pip install Cython setuptools wheel && pip install --no-build-isolation pandas"
            else
                info "Python: $lib is used here, pip would compile it from source (slow, often fails)"
                info "  -> sid install $pkgname   (use: python -m venv --system-site-packages .venv)"
            fi
        done
    done
fi

# Ruby: nokogiri's bundled libxml2 usually fails to build here; the system libraries work.
if have ruby && grep -qs nokogiri Gemfile Gemfile.lock; then
    if [ -f "$PREFIX/lib/libxml2.so" ] && [ -f "$PREFIX/lib/libxslt.so" ] && have pkg-config; then
        ok "Ruby: libxml2, libxslt and pkg-config found (needed to build nokogiri)"
    else
        bad "Ruby: nokogiri needs system libraries -> sid install libxml2 libxslt pkg-config clang make"
    fi
    if have bundle; then
        if grep -qs 'use-system-libraries' .bundle/config "$HOME/.bundle/config"; then
            ok "Ruby: bundler builds nokogiri with the system libraries"
        elif [ "$FIX" -eq 1 ]; then
            if bundle config build.nokogiri --use-system-libraries >/dev/null 2>&1; then
                ok "Ruby: bundler configured with build.nokogiri --use-system-libraries"
            else
                bad "Ruby: could not configure bundler -> run: bundle config build.nokogiri --use-system-libraries"
            fi
        else
            bad "Ruby: bundler would build its own libxml2 for nokogiri -> run: gratux-doctor --fix"
        fi
    fi
fi

# Git: Android reports another owner for some folders, so git refuses them
# ("fatal: detected dubious ownership"). Only this one folder is trusted by --fix.
if have git; then
    gerr="$(git rev-parse --git-dir 2>&1 >/dev/null)"
    case "$gerr" in
        *"dubious ownership"*|*"unsafe repository"*)
            if [ "$FIX" -eq 1 ]; then
                if git config --global --add safe.directory "$PWD"; then
                    ok "git: $PWD added to safe.directory"
                else
                    bad "git: could not update the git config"
                fi
            else
                bad "git refuses this folder (dubious ownership) -> run: gratux-doctor --fix"
            fi ;;
        "") ok "git: this folder is a usable repository" ;;
    esac
fi

# Android projects: Gradle downloads a PC build of aapt2 that cannot run on the phone.
# The Termux aapt2 has to be used instead.
if grep -qsE 'com\.android\.(application|library)' build.gradle build.gradle.kts app/build.gradle app/build.gradle.kts settings.gradle settings.gradle.kts; then
    gprops="$HOME/.gradle/gradle.properties"
    if grep -qs '^android.aapt2FromMavenOverride=' "$gprops"; then
        ok "Gradle: aapt2 override is set"
    elif [ -x "$PREFIX/bin/aapt2" ]; then
        if [ "$FIX" -eq 1 ]; then
            mkdir -p "$HOME/.gradle"
            printf 'android.aapt2FromMavenOverride=%s/bin/aapt2\n' "$PREFIX" >> "$gprops"
            ok "Gradle: aapt2 override written to $gprops"
        else
            bad "Gradle: Android builds need the Termux aapt2 -> run: gratux-doctor --fix"
        fi
    else
        info "Android project: Gradle's own aapt2 is a PC binary and cannot run here"
        info "  -> sid install aapt2, then run: gratux-doctor --fix"
    fi
fi

finish() {
    echo
    if [ "$FAILS" -eq 0 ]; then echo "All checks passed."; else echo "$FAILS problem(s) found."; fi
    exit 0
}

echo "-- Node.js"
if ! have node; then
    info "node: not installed -> sid install nodejs"
    finish
fi
ok "node $(node -v)"
if have npm; then ok "npm $(npm -v 2>/dev/null)"; else bad "npm is missing -> run: sid install npm"; fi

case "$NODE_OPTIONS" in
    *node-shim.js*) ok "node compatibility shim is active" ;;
    *) bad "node shim not loaded (NODE_OPTIONS='$NODE_OPTIONS') -> open a NEW terminal tab" ;;
esac

if node -e "require('child_process').execSync('exit 0')" 2>/dev/null; then
    ok "child_process can start a shell (fixes 'spawnSync .../com.termux/.../sh ENOENT')"
else
    bad "child_process cannot start a shell"
fi

if node -e "require('os').networkInterfaces(); if(!require('os').cpus().length) process.exit(1)" 2>/dev/null; then
    ok "os.networkInterfaces()/os.cpus() work"
else
    bad "os.networkInterfaces()/os.cpus() fail"
fi

if have npm; then
    reg="$(npm config get registry 2>/dev/null)"
    if [ -n "$reg" ]; then ok "npm registry: $reg"; else bad "npm config get registry failed"; fi
fi

if [ -f package.json ]; then
    info "project: $PWD"
    nextver="$(node -e "try{const p=require('./package.json');const v=(p.dependencies&&p.dependencies.next)||(p.devDependencies&&p.devDependencies.next)||'';process.stdout.write(v.replace(/[^0-9.]/g,''))}catch(e){}" 2>/dev/null)"
    if [ -n "$nextver" ]; then
        major="${nextver%%.*}"
        info "Next.js $nextver (uses the wasm SWC build on Android; Turbopack is not available)"
        if [ "$major" -ge 15 ] 2>/dev/null; then
            if node -e "const s=require('./package.json').scripts||{};process.exit(Object.values(s).some(v=>/next (dev|build)/.test(v)&&/--turbo/.test(v))||(${major}>=16&&Object.values(s).some(v=>/next (dev|build)/.test(v)&&!/--webpack/.test(v)))?1:0)" 2>/dev/null; then
                ok "package.json scripts do not use Turbopack"
            else
                if [ "$FIX" -eq 1 ]; then
                    node -e "
const fs=require('fs');const p=JSON.parse(fs.readFileSync('package.json','utf8'));
const major=${major};p.scripts=p.scripts||{};
for(const k of Object.keys(p.scripts)){
  let v=p.scripts[k];
  if(!/next (dev|build)/.test(v)) continue;
  v=v.replace(/\s--turbopack|\s--turbo\b/g,'');
  if(major>=16&&!/--webpack/.test(v)) v=v.replace(/next (dev|build)/,'next \$1 --webpack');
  p.scripts[k]=v;
}
fs.writeFileSync('package.json',JSON.stringify(p,null,2)+'\n');"
                    ok "package.json patched: scripts now use webpack instead of Turbopack"
                    # Turbopack and webpack build caches do not mix; a stale .next makes
                    # pages render blank/partially/stale. It is only a build cache.
                    if [ -d .next ]; then
                        rm -rf .next
                        info "removed the .next build cache (it must be rebuilt by webpack)"
                    fi
                else
                    bad "scripts use Turbopack, which needs a native SWC binary -> run: gratux-doctor --fix"
                fi
            fi
        fi

        cfg=""
        for f in next.config.ts next.config.js next.config.mjs next.config.cjs; do
            if [ -f "$f" ]; then cfg="$f"; break; fi
        done
        if [ "$major" -ge 16 ] 2>/dev/null && [ -n "$cfg" ]; then
            if grep -q "allowedDevOrigins" "$cfg" 2>/dev/null; then
                ok "next.config: dev origins allowed (allowedDevOrigins)"
            elif [ "$FIX" -eq 1 ]; then
                if GX_CFG="$cfg" node -e '
const fs = require("fs");
const file = process.env.GX_CFG;
const src = fs.readFileSync(file, "utf8");
if (src.indexOf("allowedDevOrigins") !== -1) process.exit(0);
const origins = new Set(["localhost", "127.0.0.1", "*.local", "192.168.*.*", "10.*.*.*"]);
try {
  for (const list of Object.values(require("os").networkInterfaces())) {
    for (const iface of list || []) {
      if (String(iface.family).indexOf("4") !== -1) origins.add(iface.address);
    }
  }
} catch (e) {}
const m = src.match(/((?:const|let|var)\s+nextConfig[^=]*=\s*\{|module\.exports\s*=\s*\{|export\s+default\s*\{)/);
if (!m) process.exit(2);
const at = m.index + m[0].length;
fs.copyFileSync(file, file + ".gratux.bak");
fs.writeFileSync(file, src.slice(0, at) + "\n  allowedDevOrigins: " + JSON.stringify([...origins]) + "," + src.slice(at));
'; then
                    ok "next.config patched: allowedDevOrigins added (backup: $cfg.gratux.bak)"
                    info "  -> restart the dev server (npm run dev)"
                else
                    bad "could not patch $cfg -> add allowedDevOrigins by hand (see docs/KNOWN_ISSUES.md)"
                fi
            else
                bad "Next 16 blocks LAN dev requests (HMR, refresh) -> run: gratux-doctor --fix"
            fi
        fi

        # webpack resolves modules by walking up to "/" and then watches the missing
        # <dir>/node_modules candidates, so watchpack ends up scanning "/", "/data" and
        # "/data/data" - which an Android app cannot read. Every compile then prints
        # "Watchpack Error (watcher): Error: EACCES ...". Ignore only those three paths.
        if [ -n "$cfg" ]; then
            if grep -q "watchOptions" "$cfg" 2>/dev/null; then
                ok "next.config: webpack watch options customised"
            elif grep -q "webpack:" "$cfg" 2>/dev/null; then
                info "next.config already has a webpack() -> add watchOptions.ignored yourself"
            elif [ "$FIX" -eq 1 ]; then
                if GX_CFG="$cfg" node -e '
const fs = require("fs");
const file = process.env.GX_CFG;
const src = fs.readFileSync(file, "utf8");
if (src.indexOf("watchOptions") !== -1) process.exit(0);
if (src.indexOf("webpack:") !== -1) process.exit(3);
const m = src.match(/((?:const|let|var)\s+nextConfig[^=]*=\s*\{|module\.exports\s*=\s*\{|export\s+default\s*\{)/);
if (!m) process.exit(2);
const block = [
  "",
  "  // Gratux on Android: /, /data and /data/data are not readable by an app, so",
  "  // watchpack prints \"Error: EACCES: permission denied, watch ...\" for each of",
  "  // them. Keep Next.js own ignore rule and skip just these three directories.",
  "  webpack: (config) => {",
  "    const base = (config.watchOptions && config.watchOptions.ignored) || null;",
  "    const unreadable = new RegExp(\"^(?:/|/data|/data/data)$\");",
  "    config.watchOptions = {",
  "      ...config.watchOptions,",
  "      // watchpack mishandles an array that contains RegExp objects, so merge",
  "      // the sources into one RegExp.",
  "      ignored: base instanceof RegExp",
  "        ? new RegExp(\"(?:\" + base.source + \")|(?:\" + unreadable.source + \")\")",
  "        : unreadable,",
  "    };",
  "    return config;",
  "  },",
].join("\n");
const at = m.index + m[0].length;
fs.copyFileSync(file, file + ".gratux.bak");
fs.writeFileSync(file, src.slice(0, at) + block + src.slice(at));
'; then
                    ok "next.config patched: watchpack skips /, /data, /data/data (no more EACCES)"
                    info "  -> restart the dev server (npm run dev)"
                else
                    bad "could not patch $cfg -> see docs/KNOWN_ISSUES.md"
                fi
            else
                bad "watchpack spams EACCES for /, /data, /data/data -> run: gratux-doctor --fix"
            fi
        fi
    fi

    # rollup (used by vite): its native Android binary is often missing (npm bug 4828) or
    # cannot load. rollup itself recommends the WebAssembly build @rollup/wasm-node.
    if [ -d node_modules/rollup ]; then
        if node -e "require('rollup')" >/dev/null 2>&1; then
            ok "rollup loads"
        elif [ "$FIX" -eq 1 ]; then
            node -e "
const fs=require('fs');const p=JSON.parse(fs.readFileSync('package.json','utf8'));
const spec='npm:@rollup/wasm-node';
if(fs.existsSync('pnpm-lock.yaml')){p.pnpm=p.pnpm||{};p.pnpm.overrides=Object.assign({},p.pnpm.overrides,{rollup:spec});}
else if(fs.existsSync('yarn.lock')){p.resolutions=Object.assign({},p.resolutions,{rollup:spec});}
else{p.overrides=Object.assign({},p.overrides,{rollup:spec});}
fs.writeFileSync('package.json',JSON.stringify(p,null,2)+'\n');"
            ok "package.json patched: rollup now uses the WebAssembly build (@rollup/wasm-node)"
            info "  -> now run: rm -rf node_modules package-lock.json && npm install"
        else
            bad "rollup cannot load its native binary (vite will fail) -> run: gratux-doctor --fix"
            info "  or delete node_modules and package-lock.json and run npm install again (npm bug 4828)"
        fi
    fi

    # sharp: no prebuilt libvips for Android; the WebAssembly build works.
    if [ -d node_modules/sharp ]; then
        if node -e "require('sharp')" >/dev/null 2>&1; then
            ok "sharp loads"
        elif [ "$FIX" -eq 1 ]; then
            if npm install @img/sharp-wasm32 >/dev/null 2>&1 || npm install --cpu=wasm32 sharp >/dev/null 2>&1; then
                ok "sharp: WebAssembly build installed (@img/sharp-wasm32)"
            else
                bad "sharp: could not install the WebAssembly build -> try: npm install --cpu=wasm32 sharp"
            fi
        else
            bad "sharp has no Android binary -> run: gratux-doctor --fix (installs the WebAssembly build)"
        fi
    fi

    # Tailwind CSS v4: the CSS generator is a Rust "oxide" addon. npm often skips the
    # optional platform package (npm bug 4828), and the Android build of the addon cannot
    # be loaded inside Termux/Gratux at all, so Tailwind emits no CSS and every page
    # renders unstyled. The addon has a WebAssembly fallback that works everywhere.
    if [ -d node_modules/@tailwindcss/oxide ]; then
        if node -e "require('@tailwindcss/oxide')" >/dev/null 2>&1; then
            ok "tailwindcss v4 engine loads"
        elif [ "$FIX" -eq 1 ]; then
            tv="$(node -e 'try{process.stdout.write(require("./node_modules/@tailwindcss/oxide/package.json").version)}catch(e){}' 2>/dev/null)"
            spec="@tailwindcss/oxide-wasm32-wasi"
            [ -n "$tv" ] && spec="$spec@$tv"
            if npm install --no-save --no-audit --ignore-scripts "$spec" >/dev/null 2>&1 \
                && node -e "require('@tailwindcss/oxide')" >/dev/null 2>&1; then
                ok "tailwindcss: WebAssembly engine installed (native addon cannot load here)"
                info "  -> restart the dev server (npm run dev)"
            else
                bad "tailwindcss v4 engine will not load -> rm -rf node_modules package-lock.json && npm install, then run: gratux-doctor --fix"
            fi
        else
            bad "tailwindcss v4 engine cannot load (pages render unstyled) -> run: gratux-doctor --fix"
        fi
    fi

    # postcss (used by next/font, PostCSS configs, tailwind) loses its source-map-js
    # dependency when node_modules was installed in pieces; every page then fails with
    # "Cannot find module 'source-map-js'" inside next/font.
    if [ -d node_modules/postcss ]; then
        if node -e "require.resolve('source-map-js')" >/dev/null 2>&1; then
            ok "postcss dependencies resolve (source-map-js)"
        elif [ "$FIX" -eq 1 ]; then
            if npm install --no-save source-map-js >/dev/null 2>&1; then
                ok "source-map-js installed (fixes next/font / postcss)"
            else
                bad "source-map-js missing -> npm install --no-save source-map-js"
            fi
        else
            bad "postcss cannot find 'source-map-js' (next/font fails) -> run: gratux-doctor --fix"
        fi
    fi

    if [ ! -d node_modules ]; then info "node_modules missing -> run: npm install"; fi
else
    info "no package.json here (cd into your project to check it)"
fi

finish
