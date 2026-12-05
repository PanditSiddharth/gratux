# Gratux

Gratux is an Android development environment with a code editor, terminal,
workspace browser, extensions, and a Termux-based Linux userland.

## Play edition

This edition targets Android API 37 and supports Android 11 (API 30) and newer.
Its Termux binaries run through Android's system linker, and first-run setup
downloads a SHA-256-verified Termux Play Store bootstrap after showing its
approximate download size. Play Console approval is not guaranteed; the app
requires review of its All files access, foreground-service, and extension
marketplace declarations.

## Build

Use JDK 21 and Android SDK Platform 37:

```sh
./gradlew :app:assembleDebug
```

For signed Play bundles and release requirements, see
[docs/RELEASING.md](./docs/RELEASING.md).

## Privacy

The privacy policy is published at <https://gratux.studic.in/privacy>.

## License and notices

Gratux is proprietary software. Copyright (c) 2026 PanditSiddharth. All rights
reserved; see [LICENSE](./LICENSE) and
[THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md). The app includes
Termux terminal libraries, and its Linux bootstrap downloads packages with
their own licenses.
