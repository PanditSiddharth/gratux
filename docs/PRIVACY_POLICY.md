# Gratux Privacy Policy

Last updated: 3 December 2026

Published at <https://gratux.studic.in/privacy>.

Gratux is an offline-first Android development environment. This policy explains
what the app does with your data. In short: Gratux has no account system, no
analytics and no server of its own that stores your content. The app may show
ads from third-party advertising partners to support development, as described
in section 7. Everything you edit or run stays on your device unless you
explicitly send it somewhere (for example, to an AI provider you configure
yourself, or to the package mirrors that `sid` downloads from).

## 1. Data Gratux does not collect

- No account, name, e-mail address or phone number is required or collected.
- No analytics or crash-reporting SDK is included in the app. Ads, when enabled,
  are served by the third-party advertising partners described in section 7.
- Gratux does not operate a backend that receives your source code, terminal
  output or files.

## 2. Data stored on your device

Gratux stores the following in its private app storage and removes it when you
uninstall the app:

- the Termux-compatible Linux userland and any packages you install with `sid`;
- files you create in the built-in workspace, terminal history/scrollback and
  the terminal session state while the app runs;
- app settings, including editor preferences and, if you add them, AI provider
  API keys;
- AI chat history, extension settings and extension permissions;
- exported logs you choose to save.

The Android backup and device-transfer rules for Gratux exclude all of this
data, so it is not uploaded to Google's backup service.

## 3. Files and storage access

Gratux requests the "All files access" permission (`MANAGE_EXTERNAL_STORAGE`)
only so that the terminal, editor, git and language servers can work with a
project folder you pick on shared storage, using real filesystem paths the
shell can use. Gratux reads a file only when you open it or when a command you
run reads it. Files are never uploaded by Gratux itself.

If you deny the permission, the app-private workspace still works.

## 4. Network use

Gratux makes network requests only when they are part of an action you start:

- `sid`/`pkg` downloads package indexes and `.deb` files from the mirrors listed
  in the Termux repositories configured in the app;
- the first-run setup downloads the Termux bootstrap archive and verifies its
  SHA-256 checksum;
- the Extensions page loads the catalogue from the Gratux marketplace and
  downloads the extensions you choose to install;
- the AI assistant sends your prompt (and any file or terminal context you
  attach to it) to the provider you selected;
- the app may request ads and ad measurement data from its advertising partner;
- language servers may download their own components;
- extensions may access the network only if they declare and you grant the
  network permission.

Those third parties (package mirrors, GitHub, the extension marketplace, AI
providers) receive the request data necessary to answer it, including your IP
address, under their own privacy policies. AI provider keys you enter are stored
locally and sent only to that provider.

## 5. Extensions

Extensions are third-party programs. Each extension declares the permissions it
needs (files, terminal, network, AI, UI) and Gratux asks you before granting
them. An extension can only use the permissions you grant. Review an extension
before installing it; the developer of the extension is responsible for how it
uses the access you give it.

## 6. AI features

The AI assistant is optional and disabled until you add a provider and an API
key. Prompts, file contents you attach and command output you approve are sent
to the model provider you configured. Gratux does not proxy or store that
traffic. Inline autocomplete works the same way.

## 7. Advertising

Gratux may display ads to support development. Ads are provided by third-party
advertising partners. Those partners may collect or receive device identifiers
(including the Android advertising ID), IP address, approximate location
inferred from the IP address, app interaction and ad performance data in order
to serve, measure and limit ads. Gratux itself does not sell your files, source
code, terminal output or AI prompts to advertisers.

Where required by law, the app asks for consent before using personalized
advertising, and you can change that choice later in the app or in Android
settings. You can reset or delete your advertising ID in Android Settings >
Privacy > Ads. The ad partner's own privacy policy, linked from the consent
screen or the app, explains its practices in more detail.

## 8. Children

Gratux is a developer tool intended for users aged 13 and older and is not
directed at children.

## 9. Your choices and data deletion

You can delete individual files, chat history and extension data inside the app.
Uninstalling Gratux deletes the app's private storage, including the Linux
userland and settings. Data you saved outside app storage (for example a project
folder on shared storage) remains yours and is not touched by uninstall. You can
also opt out of personalized advertising in the app or Android settings, and
reset or delete your advertising ID.

## 10. Changes

Material changes to this policy will be published with a new app release and
noted in the release notes.

## 11. Contact

Questions about this policy: support@gratux.studic.in
