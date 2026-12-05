Gratux is proprietary software. All rights reserved. See the LICENSE file in
the source tree. Third-party components below keep their own licenses.

Gratux uses the Termux terminal libraries `terminal-view` and
`terminal-emulator` (version 0.118.3). The Termux application source is
GPL-3.0-only, with exceptions documented by upstream:

- https://github.com/termux/termux-app/blob/v0.118.3/LICENSE.md

The Android Terminal Emulator code used by the terminal libraries is under
Apache-2.0 as documented by the Termux app license. A copy of that license is
in `Apache-2.0.txt`; it applies to the third-party code released under it, not
to Gratux's own code. Gratux does not include the `termux-shared` library.

Gratux's Play-compatible binary launch logic was originally adapted from the
model in Termux's `TermuxShellUtils` and has since been rewritten with a
different structure. It uses the same general technique of starting
private-storage binaries through the system linker.

The Termux Play Store bootstrap and packages are downloaded at install time.
Individual package licenses and copyright notices are provided by those
packages in the installed prefix. Other dependencies retain their respective
upstream licenses and notices.
