# Vendored native libraries

These `.so` files shadow the copies that come with the Termux AARs
(`com.github.termux.termux-app:terminal-emulator:v0.118.3`). The app module's
`src/main/jniLibs` entries win over dependency copies, so no Gradle
`pickFirsts` rule is needed.

## Why they exist

Google Play requires 64-bit native code to be compatible with 16 KB memory
pages (Android 15+ devices use them). The `libtermux.so` in the JitPack
terminal-emulator AAR is still linked with the default 4 KB maximum page size,
so its second `PT_LOAD` segment is not 16 KB congruent and the app would run in
16 KB backcompat mode.

The 64-bit copies here are the upstream AAR binaries re-aligned with
`tools/patch-elf-16k.py`. The script only inserts file padding so every
`PT_LOAD` satisfies `p_vaddr % 0x4000 == p_offset % 0x4000`, raises `p_align` to
`0x4000` and fixes the offsets that moved. Code, symbols and relocations are
untouched; section headers still map onto the segments (checked by the script's
report and a section-to-segment consistency check).

`armeabi-v7a` is 32-bit and does not need 16 KB alignment; it is kept here only
so the directory has one file per ABI and the AAR copy cannot sneak back in.

## Regenerating after a Termux update

```sh
unzip -o ~/.gradle/caches/**/terminal-emulator-<ver>.aar 'jni/*' -d /tmp/te
python3 tools/patch-elf-16k.py /tmp/te/jni/arm64-v8a/libtermux.so \
  app/src/main/jniLibs/arm64-v8a/libtermux.so
python3 tools/patch-elf-16k.py /tmp/te/jni/x86_64/libtermux.so \
  app/src/main/jniLibs/x86_64/libtermux.so
cp /tmp/te/jni/armeabi-v7a/libtermux.so app/src/main/jniLibs/armeabi-v7a/
```

Verify afterwards:

```sh
readelf -lW app/src/main/jniLibs/arm64-v8a/libtermux.so | grep LOAD
# both LOAD lines must end with 0x4000 and keep vaddr/offset congruent
```

If a future Termux release is built with NDK r28+ it is already 16 KB aligned;
then these files can be deleted and the check only needs to confirm the AAR
copy reports `0x4000`.
