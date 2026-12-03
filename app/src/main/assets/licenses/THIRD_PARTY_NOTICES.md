Gratux is distributed under GPL-3.0-only. The full license is in
`GPL-3.0.txt`.

Gratux uses Termux terminal libraries, including `terminal-view` and
`termux-shared` version 0.118.3. The Termux application source is
GPL-3.0-only, with exceptions documented by upstream:

- https://github.com/termux/termux-app/blob/v0.118.3/LICENSE.md
- https://github.com/termux/termux-app/blob/v0.118.3/termux-shared/LICENSE.md

The Android Terminal Emulator code used by the terminal libraries is under
Apache-2.0 as documented by the Termux app license. Gratux's Play-compatible
binary launch logic follows the model in Termux's `TermuxShellUtils` and has
been adapted for this app.

The Termux Play Store bootstrap and packages are downloaded at install time.
Individual package licenses and copyright notices are provided by those
packages in the installed prefix. Other dependencies retain their respective
upstream licenses and notices.
