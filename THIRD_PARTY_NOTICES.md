# Third-party notices

Gratux is distributed under GPL-3.0-only; see [LICENSE](./LICENSE).

## Termux

Gratux uses Termux terminal libraries, including `terminal-view` and
`termux-shared` version 0.118.3. The Termux application source is GPL-3.0-only,
with the exceptions documented by the upstream project. `termux-shared` is
GPLv3-only with additional file-specific exceptions.

- [Termux app license and exceptions](https://github.com/termux/termux-app/blob/v0.118.3/LICENSE.md)
- [termux-shared license and exceptions](https://github.com/termux/termux-app/blob/v0.118.3/termux-shared/LICENSE.md)
- [Termux Play Store app source](https://github.com/termux-play-store/termux-apps)
- [Termux Play Store packages and bootstrap](https://github.com/termux-play-store/termux-packages)

The Android Terminal Emulator code used by the terminal libraries is under
Apache-2.0 as documented by the Termux app license. Gratux's Play-compatible
binary launch logic follows the model in Termux's `TermuxShellUtils` and has
been adapted for this app.

The bootstrap and packages are downloaded at install time. Individual package
licenses and copyright notices are provided by those packages in the installed
Termux prefix; each package remains under its own license.

Other dependencies retain their respective upstream licenses and notices.
