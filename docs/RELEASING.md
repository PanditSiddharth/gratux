# Releasing Gratux on Google Play

The Play edition targets API 37 and requires Android 11 (API 30) or newer. It
starts Termux binaries from app-private storage through Android's system
linker, following the Termux Play Store execution model; do not lower the
target SDK to work around execution failures.

## Licensing and source

Gratux is distributed under GPL-3.0-only. Include the matching source code,
build scripts, `LICENSE`, and third-party notices for every published release.
The Play edition source is published at
<https://github.com/PanditSiddharth/gratux>; tag every Play release there so the
binary and its corresponding source can be matched. The app also includes Termux
libraries and downloads the Termux Play Store bootstrap; those components retain
their own licenses and notices.

## Signing

Create a long-lived upload key once, outside version control:

```sh
keytool -genkeypair -v \
  -keystore app/gratux-upload.jks \
  -alias gratux-upload \
  -keyalg RSA -keysize 4096 -validity 10000
```

Create `app/key.properties` locally (this file is ignored by Git):

```properties
storeFile=gratux-upload.jks
storePassword=REPLACE_WITH_YOUR_STORE_PASSWORD
keyAlias=gratux-upload
keyPassword=REPLACE_WITH_YOUR_KEY_PASSWORD
```

Back up the key and passwords securely. Never commit or send them. Google Play
App Signing is recommended; the upload key can be reset if it is lost.

## Build and verify

Increment `versionCode` in `app/build.gradle.kts` for every release, then build
the signed Android App Bundle:

```sh
./gradlew :app:clean :app:bundleRelease
```

The bundle is at `app/build/outputs/bundle/release/app-release.aab`. Verify the
upload-key signature before uploading:

```sh
jarsigner -verify -verbose -certs \
  app/build/outputs/bundle/release/app-release.aab
```

## Play Console declarations

Before rollout, complete the Data safety form and provide an in-app and listing
privacy policy. The app requests All files access only when a user opens a
shared-storage workspace; submit the `MANAGE_EXTERNAL_STORAGE` declaration and
review video, and be prepared to replace it with Storage Access Framework
access if Play determines the permission is not core functionality.

The background terminal service uses the `specialUse` foreground-service type.
Submit its Play Console declaration, explain that it keeps a user-started
interactive terminal or development server alive, and provide the requested
demonstration. Review the notification permission prompt and all extension
marketplace behavior before production rollout.

Passing a local build does not guarantee Play approval. Use an internal-testing
track first and verify the installed API 37 build on Android 11 or newer.

## Ready-to-upload artifacts

`./gradlew :app:bundleRelease :app:assembleRelease` produces:

| File | Purpose |
| --- | --- |
| `dist/gratux-0.1.6-v7-release.aab` | upload this to the Play Console |
| `dist/gratux-0.1.6-v7-release.apk` | side-load to test on a phone first |
| `dist/SHA256SUMS.txt` | checksums of both files |

The bundle is signed with the upload key in `app/gratux-upload.jks`
(alias `gratux-upload`, credentials in `app/key.properties`). Both files are
ignored by Git. If the key is lost before the first upload, generate a new one;
after the first upload, use the Play Console upload-key reset flow instead.

## 16 KB page size

Play requires 64-bit native code to support 16 KB memory pages (Android 15+
devices) and, from 1 February 2027, updates without it cannot be released. The
Termux `libtermux.so` in the JitPack AAR is 4 KB aligned, so
`app/src/main/jniLibs/` ships re-aligned copies (see the README there and
`tools/patch-elf-16k.py`). Verify a build with:

```sh
bundletool dump config --bundle=app/build/outputs/bundle/release/app-release.aab | grep alignment
# must print "PAGE_ALIGNMENT_16K"
$ANDROID_HOME/build-tools/<ver>/zipalign -c -P 16 -v 4 app/build/outputs/apk/release/app-release.apk
```

Any new native dependency has to pass the same check.

## Policy risks to check before production

1. **All files access.** `MANAGE_EXTERNAL_STORAGE` is one of the permissions Play
   reviewers scrutinise most. The declaration must argue that real filesystem
   paths are core to a terminal/IDE and that SAF cannot provide them. If it is
   rejected, ship without it: the app already falls back to app-private
   workspace storage and the document picker.
2. **Foreground service type `specialUse`.** Attach the declaration text from the
   service `<property>` and a short screen recording of a terminal kept alive
   while the app is backgrounded.
3. **Downloading a userland.** Gratux fetches the Termux bootstrap and packages
   after install. Keep the pinned release, the published SHA-256 check and the
   fact that the user triggers the install, and make the source of every
   downloaded component obvious in the setup screen (the Play policy on
   executable code is the usual objection to terminal apps).
4. **Cleartext HTTP** (`usesCleartextTraffic="true"`) exists for local AI servers
   such as `http://127.0.0.1:11434`. Mention it in the Data safety notes.
5. **Extensions marketplace.** The catalogue URL (`gratux.studic.in`) and the
   download host (`api.gratux.studic.in`) must stay reachable and serve only
   extension archives.

## Listing material

- Privacy policy text: `docs/PRIVACY_POLICY.md`. Host it at a public HTTPS URL
  and paste that URL in the Console (required because the app handles user files
  and talks to third-party AI providers).
- Data safety: no developer-operated backend, no analytics and no ads; local
  files are processed on device. Do **not** claim "no data collected": prompts,
  attached files and approved command output are sent to the user's chosen AI
  provider, so declare that user content as optional, ephemeral collection.
  Package, bootstrap and marketplace downloads also contact third-party hosts.
- Permissions declared: `INTERNET`, `MANAGE_EXTERNAL_STORAGE` (optional, used
  only for shared-storage workspaces), `POST_NOTIFICATIONS`,
  `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`.
- Content rating questionnaire: developer tool, no user-generated content
  sharing, no ads.
- Short description suggestion: "Linux terminal, code editor and AI assistant in
  one offline-first IDE for Android."
