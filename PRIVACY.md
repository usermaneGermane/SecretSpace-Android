# SecretSpace for Android: privacy policy

Last updated: 26 December 2026. Applies to the SecretSpace app for Android,
from GitHub or from an app store. The source code is public in this
repository, so every statement below can be checked against it.

## In short

- The developer gets no data from the app. There is no analytics, no crash
  reporting, no ads and no trackers, and no server of ours that it talks to.
- Your passwords are kept in encrypted vaults on your phone.
- If you want them on more devices, the app syncs them with **a server you
  choose**: a SecretSpace server that you, or someone you trust, runs.
- Nothing is sold, or shared for advertising.

## What is on your phone

- **Vaults:** your entries (names, usernames, passwords, addresses, notes, 2FA
  secrets, earlier versions, the change log) are in encrypted files in the
  app's private storage. They open only with your account's keys, which need
  your master password. The master password itself is never stored, except
  sealed for fingerprint unlock (below).
- **Not encrypted by the app:** your account's username, the address and
  certificate of your server, a count of wrong master passwords since the last
  right one, and settings such as light or dark. They too are in the app's
  private storage.
- **Backups:** the app turns off Android's cloud backup and device-to-device
  copy for its data.
- **Files you save yourself** are written where you choose. An exported vault
  holds your passwords **in clear text**, and the Emergency Kit holds your
  Secret Key. Keep them safe, or delete them.
- **Clipboard:** a password, 2FA code, note or Secret Key you copy is marked
  as sensitive and cleared after 30 seconds if the app is still running. Other
  things you copy, such as a username, are not cleared.

## What goes to your server

Only if you connect the app to one, over HTTPS. An account on the phone only
sends nothing.

**The server can read:** your username; which vaults you have, by a random id,
who their members are and their roles, how big they are and when they change;
your public keys; and the app's version. Like any server it also sees your phone's network
address. Its logs can hold usernames, addresses and times; the person who runs
it decides how long.

**The server gets this only encrypted, or as a value made from it:** the
content and names of your vaults and your account's keys arrive encrypted. To
sign in, the app sends a value calculated from your master password and Secret
Key, never either of them.

If you share a vault, its members can read what is in it, and their app shows
who made each change.

## The update check (only in the app from GitHub)

The app from the GitHub Releases page can ask GitHub if there is a newer
version: when you press *Check for a new version*, or at each start if you turn
that on (it is off at first). It is one request for the public list of
releases, with nothing about you or your vaults in it. GitHub sees your network
address, as with any visit to its site
([GitHub's privacy statement](https://docs.github.com/site-policy/privacy-policies/github-privacy-statement)).

The app from Google Play or the Samsung Galaxy Store never makes this request.
The store updates the app, under the store's own privacy policy.

## What the app may use on your phone

- **Camera:** only when you choose to scan a 2FA QR code. The picture is read
  on the phone, in memory. No photo or video is saved or sent.
- **Fingerprint, face or phone PIN:** off until you turn it on. Android does
  the check; the app is only told whether it was you and never sees your
  fingerprint or face. For this the app keeps your master password on the
  phone, encrypted with a key that Android releases only after that check.
- **Autofill:** off until you choose SecretSpace in Android's settings. Android
  then shows the app the login form you are in. The app looks for the username
  and password fields and the name of the site or app, to offer matching
  logins. It asks Android for that app's name and signature, to tell a real
  browser from an app that only says it is one. It fills in only the login you
  pick, and does not save or send what it saw of the form or the app.
- **Nearby devices** (Android 17 and newer): asked only when your server is on
  your local network, because Android then lets no app connect there without
  it. The app uses it to connect to your server, and does not look for or
  contact other devices. You can take it back in Android's settings; your
  vaults on the phone keep working.
- **Internet:** only for your server and, in the app from GitHub, the update
  check. The app also reads which network the phone is in, to tell why a server
  cannot be reached; this stays on the phone. A web address or admin page you open goes to your browser.

## How to delete your data

- **An account on this phone:** *Settings → Log out of this device*, or, for an
  account that is on this phone only, *Settings → Remove this account from this
  phone*, with your master password. It deletes the account, its vaults and the
  keys kept for it. An account that is on this phone only is gone for good.
  The app's settings, the server's certificate and a count of wrong passwords,
  if there is one, stay until you uninstall the app, which deletes everything
  the app keeps.
- **What is on your server stays there** when you do that. In the app you can
  first delete vaults you own, except the personal one (*Vaults → Delete*), or
  leave vaults shared with you; that also reaches the server.
- **The whole account on the server** is deleted by the person who runs it, on
  the server's admin page: *Accounts → Delete*. The server keeps deleted
  accounts and vaults, still encrypted, in its `_v2/deleted` folder, and in any
  backups, until that person removes them.
- **Files you saved,** such as an export or the Emergency Kit: delete them
  yourself.

The developer has no copy of your data, and cannot see, delete or recover it.

## Changes and contact

Changes to this policy are made in this file; its history is in this
repository. Questions or concerns: open an issue at
<https://github.com/usermaneGermane/SecretSpace-Android/issues>. Issues are
public: please do not put anything private in them.
