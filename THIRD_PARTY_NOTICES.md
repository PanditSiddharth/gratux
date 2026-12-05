# Third-party notices

Gratux is proprietary software; see [LICENSE](./LICENSE). The
third-party components below keep their own licenses.

## Termux

Gratux uses the Termux terminal libraries `terminal-view` and
`terminal-emulator` (version 0.118.3). The
Android Terminal Emulator code used by these libraries is under Apache-2.0 as
documented by the Termux app license. A copy of that license is in
[Apache-2.0.txt](./app/src/main/assets/licenses/Apache-2.0.txt); it applies to
the third-party code released under it, not to Gratux's own code. Gratux does
not include the `termux-shared` library.

- [Termux app license and exceptions](https://github.com/termux/termux-app/blob/v0.118.3/LICENSE.md)
- [Termux Play Store app source](https://github.com/termux-play-store/termux-apps)
- [Termux Play Store packages and bootstrap](https://github.com/termux-play-store/termux-packages)

Gratux's Play-compatible binary launch logic (`TermuxCommand.kt`) was
originally adapted from the model in Termux's `TermuxShellUtils` and has since
been rewritten with a different structure. It uses the same general technique
of starting private-storage binaries through the system linker.

The bootstrap and packages are downloaded at install time. Individual package
licenses and copyright notices are provided by those packages in the installed
Termux prefix; each package remains under its own license.

Other dependencies (AndroidX, Jetpack Compose, kotlinx.coroutines and others)
retain their respective upstream licenses and notices.
