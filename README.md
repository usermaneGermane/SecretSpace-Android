# SecretSpace for Android

[![Latest release](https://img.shields.io/github/v/release/usermaneGermane/SecretSpace-Android?label=release)](https://github.com/usermaneGermane/SecretSpace-Android/releases/latest)
[![Licence](https://img.shields.io/github/license/usermaneGermane/SecretSpace-Android?label=licence)](LICENSE)
[![tests](https://img.shields.io/github/actions/workflow/status/usermaneGermane/SecretSpace-Android/tests.yml?branch=main&label=tests)](https://github.com/usermaneGermane/SecretSpace-Android/actions/workflows/tests.yml)
![Platform: Android 8.0+](https://img.shields.io/badge/platform-Android%208.0%2B-blue)

**SecretSpace is an open-source password manager, and this is its app for
Android.** Your vaults are encrypted on the phone and it works without any
online account; if you want your devices in step, or a vault shared with
other people, it syncs through a SecretSpace server you run yourself. Vault
keys are protected with post-quantum encryption, and the same account opens
on Android, Windows, Linux and iPhone.

**Install:** not in Google Play yet. Download `SecretSpace-Android-<version>.apk`
from the [latest release](https://github.com/usermaneGermane/SecretSpace-Android/releases/latest) and open it on
the phone (Android 8.0 or newer). More in [Installing](#installing).

| SecretSpace app | Repository | How you get it |
|---|---|---|
| Windows | [SecretSpace-Client-Windows](https://github.com/usermaneGermane/SecretSpace-Client-Windows) | installer from Releases |
| Linux | [SecretSpace-Client-Linux](https://github.com/usermaneGermane/SecretSpace-Client-Linux) | apt, or a .deb from Releases |
| **Android** | **SecretSpace-Android** (this one) | APK from Releases |
| iPhone | [SecretSpace-iOS](https://github.com/usermaneGermane/SecretSpace-iOS) | work in progress: build it yourself |
| Browser extension (Chrome, Edge, Brave, Firefox) | [SecretSpace-Browser](https://github.com/usermaneGermane/SecretSpace-Browser) | fills from the Windows or Linux app |
| Sync server for Windows | [SecretSpace-Server-Windows](https://github.com/usermaneGermane/SecretSpace-Server-Windows) | installer from Releases (optional) |
| Sync server for Linux | [SecretSpace-Server-Linux](https://github.com/usermaneGermane/SecretSpace-Server-Linux) | apt, or a .deb from Releases (optional) |

## SecretSpace and other password managers

A rough guide to a few facts side by side (December 2026). They
change, so check each project's own website before you choose.

| | SecretSpace | Bitwarden | KeePassXC | 1Password |
|---|---|---|---|---|
| Open source | yes (GPL-3.0) | yes (GPL-3.0 and AGPL-3.0; some parts under its own licence) | yes (GPL) | no |
| Sync between devices | optional, through a server you run yourself | Bitwarden's cloud, or a server you host yourself | no server: you sync the database file yourself | 1Password's cloud |
| Online account needed | no: the account lives on your device | yes | no | yes |
| Platforms | Windows, Linux, Android, iPhone (in progress), browser extension | Windows, macOS, Linux, Android, iOS, browser extensions, web | Windows, macOS, Linux, browser extension; phones through other KeePass apps | Windows, macOS, Linux, Android, iOS, browser extensions, web |
| Price | free | free plan and paid plans | free | paid subscription |

**Help and contributing:** [questions and ideas (Discussions)](https://github.com/usermaneGermane/SecretSpace-Android/discussions) · [privacy policy](PRIVACY.md) · [reporting a security problem](SECURITY.md) · [contributing](CONTRIBUTING.md) · [what changed in each version](CHANGELOG.md).

## In more detail

The Android app of [SecretSpace](https://github.com/usermaneGermane/SecretSpace-Client-Windows),
a password manager with its own sync server. **Version 6.0.1: everything the PC app
does with your vaults. Make an account on the phone only or on your server, or
sign in to one there; unlock with your fingerprint, and fill in logins in other
apps. New in 6.0.1: [syncs by itself](#new-in-601-syncs-by-itself);
in 6.0.0: [a login for one server only](#new-in-600-a-login-for-one-server-only);
in 5.4.0: [security fixes](#new-in-540-security-fixes);
in 5.1.12: [one vault no longer stops the sync of the others](#new-in-5112-one-vault-no-longer-stops-the-others);
in 5.1.11: [the top buttons stay free during a sync](#new-in-5111-the-top-buttons-stay-free-during-a-sync);
in 5.1.10: [servers on your own network, on Android 17](#new-in-5110-servers-on-your-own-network-on-android-17);
in 5.1.9: [nothing saved for https on an http page](#new-in-519-nothing-saved-for-https-on-an-http-page);
in 5.1.8: [the names of vaults and contacts are sealed, and autofill is stricter](#new-in-518-sealed-names-and-a-stricter-autofill);
in 5.1.7: [the Secret Key is locked to the phone too](#new-in-517-the-secret-key-is-locked-to-the-phone);
in 5.1.6: [the 2FA secret is hidden in the edit screen](#new-in-516-the-2fa-secret-is-hidden-in-the-edit-screen);
in 5.1.5: [the Address field also takes ssh://, sftp:// and rdp://](#new-in-515-the-address-field-takes-ssh-sftp-and-rdp);
in 5.1.4: [a faster sync](#new-in-514-a-faster-sync);
in 5.1.3: [fingerprint unlock right after the app starts](#new-in-513-fingerprint-unlock-right-after-the-app-starts);
in 5.1.2: [a link to the server's admin page](#new-in-512-open-server-admin-page);
in 5.1.1: [each vault's short id](#new-in-511-each-vaults-short-id),
as the server's admin page lists it; in 5.0: [post-quantum only](#secretspace-50-post-quantum-only), with
the same version number as every other SecretSpace app and server; before that,
in 1.3: [post-quantum seals on the change log](#new-in-13-post-quantum-seals-on-the-change-log);
in 1.2: [post-quantum signatures on vault keys](#new-in-12-post-quantum-signatures-on-vault-keys);
in 1.1: [post-quantum protection](#new-in-11-post-quantum-protection).**

It opens the same accounts and vaults as the apps for
[Windows](https://github.com/usermaneGermane/SecretSpace-Client-Windows) and
[Linux](https://github.com/usermaneGermane/SecretSpace-Client-Linux), and syncs
with [SecretSpace Server](https://github.com/usermaneGermane/SecretSpace-Server-Linux)
on your own network. The iPhone app is a separate project.

## Where it is

| Step | State |
|---|---|
| 1. The cryptography, byte for byte as on the PC | done |
| 2. Accounts and vaults on the phone, sign-in from a server | done |
| 3. Sync (the same three-way merge as the PC) | done |
| 4. The app: list, details, edit, generator, 2FA codes (typed or scanned) | done (0.1.0) |
| 5. A new account on the phone, fingerprint / face / PIN unlock, autofill | done (0.2.0) |
| 6. An account on the phone only, put on a server later if you like | done (0.3.0) |
| 7. The desktop's look: its colours, typeface, cards and tiles, light and dark | done (0.4.0) |
| 8. Vaults: make, rename, delete or leave, put back | done (0.5.0) |
| 9. Sharing a vault: members, roles, the fingerprint check, remove with a new key | done (0.6.0) |
| 10. Activity: the vault's signed change log, and the server's log for owners | done (0.7.0) |
| 11. A new master password, recovery with the 12 words, a new phrase, a delay after wrong passwords | done (0.8.0) |
| 12. Import from other password managers, plain export, web addresses checked as on the PC | done (0.9.0) |
| 13. Settings: appearance, sort, sync when I unlock, when it locks, the update check, the kit again | done (0.10.0) |
| 14. All vaults in one list, and the vault picked for a new entry | done (0.11.0) |
| 15. The finishing round: the 2FA code behind the master password, the shared mark, lint clean | done (0.12.0) |
| 16. A removed member keeps no copy; Share in the vault menu too | done (0.13.0) |
| 16a. Download goes straight to the APK, not to the release page | done (0.13.1) |
| 16b. A removed vault put back by 0.12 no longer blocks Sync (it was deleted; from 5.4.0 it is kept and marked); Put back only for your own vaults | done (0.13.2) |
| 16c. Removed from a shared vault? It goes right after unlock, every time, not at the next Sync | done (0.13.3) |
| 17. 1.0.0: the first stable release, after the owner's test on a real phone (30 Nov 2026) | done (1.0.0) |
| 18. Post-quantum protection, step 1: the switch, hybrid vault keys, the Members marks, Upgrade to post-quantum | done (1.1.0) |
| 19. Post-quantum signatures on vault keys (step 2a): ML-DSA-65 next to Ed25519, checked, back-filled | done (1.2.0) |
| 20. Post-quantum seals on the change log (step 2b): one ML-DSA-65 seal per sync, the mark in Activity | done (1.3.0) |
| 21. SecretSpace 5.0: post-quantum only, no switch, vaults upgrade themselves, fingerprint v2; one version for all apps | done (5.0.0) |
| 22. Each server vault's short id on the Vaults screen, as on the server's admin page | done (5.1.1) |
| 23. *Open server admin page* in Settings → Sync server, when the server has one | done (5.1.2) |
| 24. Fingerprint / face / PIN unlock right after the app starts, not only after a lock | done (5.1.3) |
| 25. A faster sync: one login per sync, member lists once, vaults in step not downloaded, one connection | done (5.1.4) |
| 26. The Address field also takes ssh://, sftp:// and rdp:// (copy only); an IP address autofills only itself | done (5.1.5) |
| 27. The 2FA secret is hidden in the edit screen; Show asks for the master password when one is saved | done (5.1.6) |
| 28. The stored Secret Key opens only with the master password and a key in the phone's Android Keystore | done (5.1.7) |
| 29. Vault and contact names in `account.json` are sealed; autofill by the saved host and its subdomains only, with the Public Suffix List | done (5.1.8) |
| 30. Autofill on an `http://` page offers only entries saved for `http://`, as on the PC | done (5.1.9) |
| 31. Android 17: the permission to reach a server on the local network, asked for when it is needed | done (5.1.10) |
| 32. The fixes of the security review: a server cannot add members, delete your vaults or bring old keys back; autofill believes only checked browsers | done (5.4.0) |
| 33. A login is signed for the server it is made to, and is worth nothing at another; accounts of 5.x move by themselves | done (6.0.0) |
| 34. Sync after every change, with no change ever lost to a sync; log out of this device; a master password changed on another device | done (6.0.1) |

## New in 6.0.1: syncs by itself

- **Syncs after every change.** Add, edit, move, archive, restore or delete an
  entry, and a moment later it is on your server. You can go on working
  meanwhile. *Settings → Sync server → Sync after every change* turns it off,
  for this phone and account.
- **It never interrupts you.** It waits while a form or a dialog is open, and
  questions wait until you press Sync. If your server can't be reached, the
  line under your name says *Not synced yet, will try again*; the app tries
  every five minutes while it is unlocked, and after the next unlock.
- **Nothing you save during a sync is lost.** Until now a change saved in the
  moment a sync ended could be overwritten. An open form also no longer puts
  back what another device changed in the fields you did not touch.
- **Log out of this device** (Settings) takes the place of *Remove this account
  from this phone* for an account on a server. It syncs first. If something is
  only on this phone, it says which vaults and how many entries, and removes
  nothing until you decide.
- **“Changed it on another device?”** After a wrong master password, an account
  on a server can take over the new master password from there. What was not
  synced yet stays on the phone and is synced then. After a recovery with the
  12 words there is a new Secret Key too: type the one from the new kit.

The server stays on 6.0.0. How a sync and your own changes keep out of each
other's way is under [Syncing](#syncing-stage-3).

## New in 6.0.0: a login for one server only

**Update the server and every device.** SecretSpace 6.0 syncs only with
SecretSpace Server 6.0 or newer, and that server takes only apps from 6.0 on.
Until both are updated a sync says so and changes nothing. Your vaults open as
always.

- **A login is now good for one server only.** The app signs which server it
  is really connected to, and the server checks that. What this app sends to
  one server is of no use at another.
- **A new master password and a recovery are signed too**, by your account's
  own key, which only your devices have.
- **Your account moves by itself** at the first sync with 6.0. There is
  nothing to type and nothing to choose. The other devices need no new
  sign-in.
- **SecretSpace does not go back to the old login.** If a server says that it
  does not know your login any more, the app stops and asks you. That is right
  only when the server's admin put back a backup from before 6.0; then choose
  **Register again**. If nobody did, choose **Cancel**.
- **Behind a reverse proxy** the server's admin enters the address you use,
  once. Until then the app shows what the server says about it.

How it works is under [Logging in to the server](#logging-in-to-the-server-600).

## New in 5.4.0: security fixes

**Autofill believes only browsers it can check.** Android hands an autofill
service whatever web site an app names, so any app could ask for the login of
any site. Now a site counts only when a known browser names it, checked by its
package name and its signing certificate together. The certificates come from
Google Password Manager's
[open list](https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json)
and, for Fennec F-Droid, Cromite, IronFox and Iceraven, from
[Bitwarden's](https://github.com/bitwarden/android) community list
(`autofill/Browsers.kt`). Chrome, Firefox, Samsung Internet, Edge, Brave,
Opera, Vivaldi, DuckDuckGo, Yandex, Vanadium and Chromium are among them.

- **Any other app** gets what is saved for the app itself. If it named a site,
  the window says so and why nothing is suggested for it; the search still
  works, so a browser that is not on the list is not shut out.
- **The window always names the app** that asks, and the site if it is known.
- **The login fields' own page counts,** not the first one named on the screen.
  Fields of different sites, or in a frame of another site, get nothing.
- **On an `http://` page** the search does not fill a login saved for https
  either; until now that was only a warning.

**The master password again** before a plain-text export, before the
Emergency Kit is saved and before a new recovery phrase, as on the PC.

**Locking goes by the phone's running time,** not by the date: setting the
clock back no longer keeps the app open or ends the wait after wrong
passwords. A file picker or a permission question holds the lock off for three
minutes at most (or for the time you set, if that is longer).

**Keyboards** are asked not to learn from any field of the app and to suggest
and correct nothing. It is a request: a keyboard can ignore it.

**The server is trusted with less.** It keeps the list of a vault's members
and answers what the phone asks, so the phone now checks more of it:

- **A new vault key goes only to people you confirmed for that vault** on this
  phone, by their fingerprint: when you share it with them, or in **Check the
  members of this vault**. Knowing somebody from another vault is not enough.
  A key change that happens by itself waits until every other member is
  confirmed; the vault then says so in *Vaults*. A vault you shared before
  5.4.0 needs this check once. Until now a server could add a member of its
  own making and be given the next key.
- **An answer about another name than the one asked for is refused,** and a
  vault id that is not written as one is left out.
- **A vault you made or ever owned is never deleted here** because the server
  stops listing it, says you are only a member now, or has another vault with
  its id. It stays, marked *Not on the server any more*, and you decide:
  **Put it on the server again** or **Delete here**.
- **An old vault key does not come back.** The phone remembers which keys a
  vault has had, also after the vault is gone.
- **A sync that replaces an entry keeps the replaced version** in the entry's
  history, so an old copy handed out by the server takes no password away.
- **The recovery copy is signed** by the account. A copy from the server
  without a signature (servers and apps before 5.4) is taken, but the one from
  before is kept beside it and the 12 words are tried on both.
- **Answers have a size limit, and a redirect is not followed:** your login
  goes only to the address you entered.

## New in 5.1.12: one vault no longer stops the others

When one vault could not be synced, for example because the app does not
trust the key the server offers for it, the sync ended there and the vaults
after it were not synced. Now that vault is left as it is, here and on the
server, nothing of it is sent, and all the others are synced. A message that
stays says which vault it was and why, and the line under the account's name
keeps the time of the last complete sync. A server that does not answer or
refuses the login still ends the sync.

## New in 5.1.11: the top buttons stay free during a sync

The *Syncing…* line no longer lies over the top of the screen. The vault
screen says it under the account's name; the other screens show it at the
bottom, in a place of its own. Meanwhile entries, Settings, Vaults and Lock
work; Import and Export wait, Members and the Server log load when the sync
is done. A sync that ends after the app was locked shows nothing over the
lock screen.

The line under the account's name says when the last sync went through
(*Synced 14:05*), and *Offline* while the server does not answer. Pressing
Sync then says what that means, with *Try again*; an unlock away from home
shows no message.

## New in 5.1.10: servers on your own network, on Android 17

From Android 17 an app may connect to devices on the local network only with
the permission `ACCESS_LOCAL_NETWORK` (Android's settings call it *Nearby
devices*). SecretSpace up to 5.1.9 did not ask for it: on such a phone every
contact with a server at home timed out.

- **When it asks:** just before the first contact with a server on a local
  address: signing in, making or putting an account on a server, recovery, or
  the first sync or membership check after an unlock. First SecretSpace says why, then
  Android asks. At most once each time the app starts, and not by itself again
  once Android has your no.
- **What counts as local:** the addresses the server's name resolves to:
  `10.x`, `172.16-31.x`, `192.168.x`, `169.254.x`, `100.64-127.x`, IPv6
  `fc00::/7` and `fe80::/10`, and any `.local` name. If the name does not
  resolve it counts as local when you pressed something; after an unlock the
  app then does not ask.
- **Never asked:** on Android 16 and older, for an account on this phone only,
  for a server with a public address, or from the autofill window.
- **Refused, or taken back in the settings:** actions that need the server say
  so at once, with **Open settings**. The vaults on the phone keep working.
- **VPN and routed networks:** Android stops only what is on the network the
  phone itself is in. Through a VPN or another router a private address can
  work without the permission, so there the app still tries after a no.

**Settings** also links to the [privacy policy](PRIVACY.md), and a device
without a back camera is no longer left out by an app store.

## New in 5.1.9: nothing saved for https on an http page

**Autofill looks at the page's scheme**, with the rule of the PC apps
(`site_match.py`). An entry saved for an `https://` address was also offered
on an `http://` page of the same site, where anyone on the network can read
what is filled in, or change the page to collect it. Now:

| The entry's Address | on an `https://` page | on an `http://` page |
|---|---|---|
| `https://bank.example` | offered | not offered |
| `bank.example` (no scheme: counts as https) | offered | not offered |
| `http://router.example` | offered | offered |
| `ssh://`, `sftp://`, `rdp://` | never | never |

- **No exceptions:** `localhost`, a router, a NAS or an IP address on your own
  network follow the same rule. For a device that has only an `http://` page,
  save its Address with `http://` in front (a bare address gets `https://`
  when you save it).
- **The port still does not count**, and which host belongs to which entry is
  as in [5.1.8](#new-in-518-sealed-names-and-a-stricter-autofill).
- **The window says it:** on such a page it shows *This page is not encrypted
  (http). Logins saved for https are not filled here, not from the search
  either.* *(Until 5.4.0 the search filled them.)*

**What the phone cannot know.** Android does not always say if a page is
encrypted. SecretSpace then never takes it for https: the host alone decides,
as before 5.1.9, and the window says *Android does not say if this page is
encrypted. In a browser, look at the address bar before you fill.* Offering
nothing instead would stop autofill on every page there. That is so:

- **on Android 8.0 and 8.1, always:** an autofill service is told the host
  only; the scheme came with Android 9.
- **from Android 9 on, when the browser leaves it out.** Browsers hand Android
  the page's origin (Chrome, Firefox and apps with a WebView do, by their
  source code), and Android takes the scheme from it. A browser that gives
  only a host name says no scheme.

Browsers built on a recent Chromium do not ask an autofill service at all on
an `http://` page, `http://localhost` excepted (seen with WebView 145). There
"Fill from SecretSpace" does not come up; copy the login from the app.

Whether the app that names a page is a browser is checked from 5.4.0 on
([above](#new-in-540-security-fixes)). Not known, on any version: whether an https page's
certificate was accepted after a warning, and, for a login form of an app,
how the app sends the password on. A login field in a frame of its own counts
too: if the page or one of its login fields is `http://`, the form is.

`autofill-matching.json` holds these cases for both phone apps, and
`pc-site-match-cases.json` is the PC's own list of cases, which both are held
to as well.

## New in 5.1.8: sealed names, and a stricter autofill

**Names in `account.json` are sealed.** The file held the names of your
vaults, and the usernames and key fingerprints of the people you share with,
in clear text. Now it is format 3: all of that is one AES-256-GCM blob
(`sealed`: version, nonce, ciphertext, the same as in the PC apps from 5.3.7
on) that opens only with a key made from the account's personal vault key (HKDF-SHA256, a label of its own), bound to
the username. What stays in the clear is what the app needs before an unlock:

| In the clear | Why |
|---|---|
| `format` | which kind of file it is |
| `username` | whose account it is |
| `secret_key` | the sealed Secret Key record: it opens the account |
| `personal_vault` | the id (no name) of the vault the account key is for; a sign-in checks that it is the same account |
| `server` | the server's address and certificate file: a recovery with the 12 words asks the server before anything is open |
| `sealed_damaged` | only after *Start again* (below): the sealed part that did not open, kept unread |

Everything else, also a field a later version adds, is sealed. How many
vaults there are can still be counted from the files in `vaults/`, whose
names are random ids.

- **An account already on the phone** is changed at its next unlock: the
  sealed file is opened again to check it, then replaces the old one in one
  step. If anything fails the old file stays and the unlock goes on. It works
  together with the Secret Key change of 5.1.7, in either order.
- **Damage is reported.** If the blob does not open, or is gone, the app
  opens the Personal vault, says *Vault list damaged* and syncs, shares and
  changes nothing: known contacts are never quietly forgotten. **Start again**
  makes a new list: vaults on the server come back, a vault on this phone
  only is lost, and contacts must be compared again. The part that did not
  open stays in the file, unread, in case it can still be read one day.
- **5.1.7 and older** say *made by a newer SecretSpace; update this one* and
  change nothing. So does a PC app up to 5.3.6 with an account folder copied
  from the phone; from 5.3.7 on it opens it.
- It does not protect against someone who can write the app's files and puts
  back an older copy of the whole file, and copies made before
  the update still hold the names in the clear.

**Autofill knows which site is which.** An entry is offered when the page's host is
the host of its Address, or a subdomain of it, and never the other way round:
an entry for `login.example.com` is no longer offered on `example.com`. To
have it there, set its Address to `https://example.com`. A `www.` in front of
the saved host does not count. If the saved host is a *public suffix*, a name
under which anyone can have a site (`github.io`, `co.uk`, `herokuapp.com`),
only that exact host matches; so do IP addresses and single names like
`localhost`. A public suffix between the two counts as well: an entry for
`amazonaws.com` is not offered on `bucket.s3.amazonaws.com`. The suffixes are a snapshot of the
[Public Suffix List](https://publicsuffix.org/) inside the app
(`core/src/main/resources/secretspace/core/public_suffix_list.txt`); nothing is
fetched. `tools/make_public_suffix_list.py` makes it again from a newer list,
and the cases both phone apps are held to are in `autofill-matching.json`.

## New in 5.1.7: the Secret Key is locked to the phone

The phone keeps your account's Secret Key, so that the master password
alone opens the account. Until 5.1.6 it was sealed under the master password
only (Argon2id, then AES-GCM): someone who copied the app's files could try
passwords on the copy. Now it takes **both** the master password and a
**device key** that cannot be copied out of the phone:

- **the device key** is 32 random bytes per account, kept in the app's
  `noBackupFilesDir` and wrapped by an AES-GCM key in the Android Keystore,
  which never gives that key out. It asks for no fingerprint or PIN, so
  changing those does not touch it. It is not the fingerprint unlock's key.
- **the record** in `account.json` has the scheme `device`: the fields of
  the old one plus a short id of the device key. Its AES key is
  HKDF-SHA256(Argon2id(master password) + device key).
- **an account already on the phone** is changed at its next unlock: the
  new record is made, opened once to check it, then written in one step. If
  anything fails the old one stays and the unlock goes on. The app says once
  that it was done.
- **if the device key is gone** (a new or reset phone), the app asks for the
  Secret Key from the **Emergency Kit** once, as a new phone does. If the
  key store only fails to answer, it says so, and you can try again.
- **a phone whose key store does not work** keeps the old way, and tries
  again at each unlock.
- **removing the account** from the phone deletes its device key.

An account folder copied from the phone to a PC still opens there, with the
Emergency Kit: the PC does not know the scheme and asks for the Secret Key.
(From 5.1.8 on the PC app must be 5.3.7 or newer, see above.)
This does not protect against someone who controls the running phone (root),
nor a copy of the files made before the update.

## New in 5.1.6: the 2FA secret is hidden in the edit screen

As on the PC (Windows and Linux 5.3.0): the edit screen showed an entry's
2FA secret in clear text. It is now hidden like the password, with
**Show** / **Hide**:

- **a saved secret** (editing an entry that has one) is shown only after
  the master password, asked every time, as the entry's 2FA code; the
  fingerprint does not count. The note under the field says so: "Hidden like
  the password. Show asks for your master password."
- **a secret being typed** (a new entry, an entry with none, the field
  emptied first, or one scanned from the site's QR code) is your own and
  shows at once, without asking. The note says "Hidden like the password."
- **Hide** never asks.

Nothing else on the screen changed, and the stored secret is unchanged.

## New in 5.1.5: the Address field takes ssh://, sftp:// and rdp://

As on the PC (Windows and Linux 5.2.1): an entry's *Web address* is now
called **Address**, and besides a web address (`https://…`, `http://…`, or
a bare `github.com/login`, which gets `https://` in front) it takes the
address of an SSH, SFTP or remote-desktop login: `ssh://192.168.222.133`,
`ssh://user@host:2222`, `sftp://host/path`, `rdp://10.0.0.5`. It is kept
as typed (the scheme in lower case) and shown in full, with **Copy** only:

- **never opened:** an `ssh://`, `sftp://` or `rdp://` address has no
  **Open**; it is never handed to a browser or another app. Only `http://`
  and `https://` addresses open.
- **never autofilled:** autofill never suggests such an entry, on any site
  or app, not even one on the same host or IP address.
- **nothing else:** every other scheme (`ftp:`, `file:`, `mailto:`,
  `javascript:` and the like) is refused, as before, and every address needs
  a host. An import keeps an `ssh://`, `sftp://` or `rdp://` address, and
  drops any other that is not a web address, as before.
- **an IP address matches only itself:** autofill no longer suggests an
  entry for `10.3` on `10.10.10.3`; an IP address is never a "subdomain" of
  another one.

The stored field is unchanged (`url`), so a vault stays readable by every
5.x app. An older app shows such an address, but its edit form will not
save the entry until the address is changed.

## New in 5.1.4: a faster sync

The sync speed-ups of SecretSpace 5.1.4 on the PC (the iPhone app 5.1.4 has
them too):

- **One login per sync.** Each vault used to check the server and log in
  again (a health check, a login with the server's Argon2, and a session
  left open on the server per vault). Now the session from the start of a
  sync carries every vault in it. A session that ends half-way (it expired,
  or another device ended it) is logged in again once and the request sent
  again; a second refusal is an answer. The sync ends with one logout.
- **Each shared vault's member list is asked for once per sync** (the
  signature back-fill and the post-quantum upgrade check share it). It is
  dropped when the vault's members or key change, and never kept from one
  sync to the next: the membership check after every unlock still asks the
  server.
- **A vault in step on both sides is not downloaded.** The server's list of
  vaults (asked once per sync) gives each one's revision. When that is the
  revision this phone last agreed with the same server, under the same key
  generation and member count, and the vault here is exactly that agreed
  copy, the merge runs against the agreed copy instead of a download of the
  same thing. If that leaves any work (a post-quantum seal owed, for one)
  the vault is downloaded as before. Anything sent about a vault in the
  sync drops what the list said about it.
- **One connection per sync.** A request read to its end no longer shuts
  its connection: the next request of the sync goes over the same one, as
  the PC does with servers 5.1.7 and later (they keep connections open).
  A sync with nothing changed is 7 requests over one connection, where 5.1.3
  made about 20, each over a new connection. A request that breaks off still
  closes its connection.

Nothing changes in what is stored or sent; older servers work as before.

## New in 5.1.3: fingerprint unlock right after the app starts

With **Unlock with fingerprint** on for an account (Settings → Security),
your fingerprint, face or the phone's PIN now opens it right after
SecretSpace starts too, also when Android has closed the app in the
background, not only after a lock; the iPhone app 5.1.3 does the same with
Face ID. Until 5.1.2 the sealed master password lived in the app's memory
only, so every start asked for the master password first.

The master password is sealed to the account's key in the Android Keystore,
as before (a random AES key wrapped with RSA-OAEP, the password under
AES-GCM), and that sealed copy is now kept in a file in the app's
`noBackupFilesDir`: private to the app, never in a cloud backup and never
copied to another phone (the app turns backup off besides). The plain
password is never written anywhere. Only the Keystore key opens the copy,
after your fingerprint, face or PIN, and that key never leaves the phone's
secure hardware.

Locking keeps it. It is deleted when the feature is turned off, the account
is removed from the phone, the phone's screen lock is removed (Android then
invalidates the key; on Android 8 to 10 also when a fingerprint is added), or
when it turns out to hold an
old master password (changed on another device and synced): then the app
says *The master password was changed. Enter the new one.*, and unlocking
with the new one seals that, so the fingerprint works again. Changing the
master password on the phone replaces it. The unlock screen, and the
autofill unlock, ask for the fingerprint by themselves once each time they
appear (when the app is in front); after a cancel they wait for the button
or the password.

## New in 5.1.2: Open server admin page

**Settings → Sync server** now links to the server's own admin web page, as
the Windows, Linux and iPhone apps 5.1.2 do. Each time the card shows, the
app asks the server's `GET /health` (no login): only when the server lists
the admin page (SecretSpace Server 5.1 and later) does the card show
*Server admin* and **Open server admin page**, which opens
`https://<your server>/admin` in the phone's browser. The page is on the
same host as the sync address, on the port the server names (server 5.1.6
and later; 443, left out of the address, when it names none). When the
server's admin has turned the page off, the card says *The server's admin
page is off* and shows no link. An account on this phone only, an older
server, or one that cannot be reached shows nothing. Only an `https://`
address is ever opened; the admin page asks for the server's admin password,
which is not your master password.

## New in 5.1.1: each vault's short id

SecretSpace Server 5.1 is managed on its own web page,
`https://<your server>/admin`. Vault names are end-to-end encrypted and the
server never sees them, so that page lists each vault by a short id: the
first 8 characters of the vault's id, such as `4c7f7ed9` (from server 5.1.5
the admin can give each vault a label there). The **Vaults** screen now
shows that same id, quietly, under every vault that is on the account's
server: *Vault ID  4c7f7ed9*, so you can tell which vault is which. Tap or
long-press it to copy the whole id. A vault only on this phone (no server
yet, not synced yet, or gone from the server) shows none; the personal vault
has one as soon as the account is on a server. The same as the Windows and
Linux apps 5.1.1.

There is no Android 5.1.0: the PC's 5.1.0 moved its *Server admin* window
to the server's web page, and the Android app never had that window. 5.1.1
works with server 5.0 and 5.1 alike.

## SecretSpace 5.0: post-quantum only

The same as SecretSpace 5.0 on the PC, and it works together with it. From
5.0 every SecretSpace app and server has the same version number: this app
goes from 1.3 straight to **5.0.0**.

Every vault key this app writes is now protected against quantum computers,
with no switch to turn on. 5.0 needs **SecretSpace Server 5.0**, and the
server takes nothing else; an older SecretSpace on another device has to be
updated to 5.0 before it can sync with that server (it says so and changes
nothing).

- **Always on.** The 1.1 - 1.3 *Post-quantum protection* switch is gone:
  *Settings → Post-quantum* is a status line. Your post-quantum keys are
  published at the first sync with the server (or when the account is made
  on it, or put on it), if they are not there yet. An account that had the
  switch off still opens as it is.
- **Only post-quantum wraps.** New vaults, sharing and **Change key** write
  only the hybrid wrap (X25519 + ML-KEM-768), always signed twice (Ed25519 +
  ML-DSA-65). Every change-log batch of yours gets its post-quantum seal at
  the sync.
- **Your vaults upgrade themselves.** A vault you own whose key is still
  wrapped the classic way for someone gets a new, post-quantum key at your
  sync by itself, once every member has post-quantum keys and *(from 5.4.0)*
  is confirmed for that vault on this phone: the same as
  **Change key**, and the sync summary names it (*New post-quantum key
  for: …*). The *Upgrade to post-quantum* card in *Members* is gone.
- **Signatures are required.** A vault key signed by someone whose
  post-quantum keys this phone knows (you, once your keys are on the server,
  or a contact whose keys it holds) must carry a valid post-quantum
  signature, or it is refused. Keys from before that get theirs with their
  signer's next sync, which adds it to every copy it signed.
- **Activity.** A line is marked **· post-quantum** when its author's seal
  checks it, **· not sealed yet** (muted, not an error) when its author has
  post-quantum keys and the seal comes with their next sync, and
  **· classic** when its author has no post-quantum keys on this phone
  (**Check signatures** fetches them).
- **Fingerprint v2.** The fingerprint now covers all four public keys
  (X25519, Ed25519, ML-KEM-768, ML-DSA-65), in the same 6 × 4 digits, so
  it reads differently from 1.x and 4.x. People you checked before stay
  checked: their post-quantum keys were vouched for by the key you compared.
  The fingerprint window says the number changed and suggests comparing once
  more.
- **Sharing** needs post-quantum keys: an account without them (an app
  older than 5.0 that never published them) cannot be added until it has
  updated to 5.0 and synced once.
- **Straight from any older version.** A phone that goes from 1.x (or
  earlier) straight to 5.0 works: it reads the classic wraps it has,
  publishes its keys, signs its old keys post-quantum, seals its lines and
  upgrades the vaults it owns.

Not changed: the Secret Key and recovery phrase stay at 128 bits (about 64
bits against a quantum search, the class of AES-128).

**The connection to the server** (HTTPS) is post-quantum too where the
system allows it: the hybrid key exchange X25519MLKEM768 needs OpenSSL 3.5 or
newer on both ends. SecretSpace Server on Ubuntu 26.04 and the Windows
server and app (which bundle OpenSSL 3.5) use it, and so do iPhones with
iOS 26. On Ubuntu 22.04 / 24.04 (OpenSSL 3.0), and on Android depending on
the phone, the connection uses the classic exchange. Your vault data is
post-quantum protected either way, because it is encrypted on the device
before it travels.

## New in 1.3: post-quantum seals on the change log

The same as SecretSpace 4.17 on the PC, and it works together with it.

Every line of a vault's **Activity** is signed by the account that made it
(Ed25519), so nobody can write a line under someone else's name. With
**Post-quantum protection** on (in 5.0 always), your lines now also get a
**seal**: at each
sync, one **ML-DSA-65** signature over all of your lines that are not
sealed yet (their ids and a hash of exactly what each line says).

- In a vault's **Activity**, a line checked by its author's seal shows
  **· post-quantum** next to it. For another member's lines that needs their
  checked post-quantum keys on this phone: **Check signatures** fetches them.
- A seal that does not check out is ignored, and Activity says so under the
  list; it never makes a line look forged. Whether a line is genuine is
  still decided by its own signature.
- One seal per sync, not one signature per line: about 4.4 KB per seal, at
  most 200 seals per vault, and a seal goes once none of its lines is left
  in the log. An older SecretSpace keeps the seals as they are.
- Nothing changes on the server: the seals travel inside the encrypted vault.

## New in 1.2: post-quantum signatures on vault keys

The same as SecretSpace 4.16 on the PC, and it works together with it.

Every copy of a vault key on the server carries its owner's signature, so a
server cannot hand out a key of its own making. With **Post-quantum
protection** on (in 5.0 always), that signature now comes twice: **Ed25519** as before and
**ML-DSA-65** over the same thing, so it holds against a quantum forger too.

- Written at new vaults, sharing and **Change key**, once your post-quantum
  keys are published and the server keeps the new signature (SecretSpace
  Server 2.7.0 Linux / 2.6.0 Windows or newer); with an older server
  nothing changes.
- Keys you signed earlier get the second signature at your next sync, with
  no new key.
- A key whose post-quantum signature does not check out against the
  signer's checked post-quantum keys is **refused**, and nothing is changed.
  A key with no post-quantum signature is taken on Ed25519 alone, as before
  (in 5.0 only while its signer's post-quantum keys are not known here).

## New in 1.1: post-quantum protection

The same as SecretSpace 4.15 on the PC, and it works together with it.

A vault's key travels to its members wrapped to each member's public key.
Until now that wrap used X25519 only, which a future quantum computer could
break: someone who copies the server's store today could open those vault
keys later. **Post-quantum protection** adds a second, quantum-safe layer.

- **The switch** (1.1 - 1.3; gone in 5.0, where it is always on).
  *Settings → Post-quantum → **Post-quantum protection***, **off** by
  default. In those versions you turned it on once every device of the
  account ran a version that has it (1.1, Windows 4.15 or newer): an older
  SecretSpace cannot open a key wrapped the new way. Turning it on publishes the
  account's post-quantum public keys to the server, once (they cannot be
  replaced, like the signing key). It needs SecretSpace Server 2.6.0 (Linux)
  / 2.5.0 (Windows) or newer; with an older server it says so and stays off.
  An account on this phone only just keeps the choice for later.
- **How.** The vault key is wrapped with **X25519 + ML-KEM-768** together
  (hybrid): it stays secret as long as either holds. The post-quantum keys
  come from the account's keyset, so every device has the same ones and
  nothing new has to be kept. They are vouched for by the account's signing
  key and by an **ML-DSA-65** signature, so your fingerprint did not change
  (until 5.0, whose fingerprint v2 covers them) and a server cannot swap
  them in: keys whose signatures do not check out are ignored (the
  fingerprint check says so; in 1.x the vault key then went the classic way,
  in 5.0 it is not shared).
- **When** (1.1 - 1.3). A new wrap was post-quantum when the server could
  keep it, the member had published checked post-quantum keys (for you: your
  switch was on) and the vault was in the current format; otherwise it was
  classic. In 5.0 every new wrap is post-quantum.
- **Members** shows each member's copy as *post-quantum* or *classic*, as
  the server reports it (an older server does not: then only the copies this
  phone wrapped are marked).
- **Upgrade to post-quantum.** A key that was already wrapped the classic
  way may already have been copied, so wrapping the same key again does not
  help. For a vault you own whose members all have post-quantum keys,
  *Members* offered **Upgrade to post-quantum**: it is **Change key** — a new
  key, the vault re-encrypted, every copy wrapped post-quantum. (In 5.0 your
  sync does this by itself.)

Older wraps keep working; in 1.1 - 1.3 nothing changed until you turned the
switch on. The
cryptography is BouncyCastle's ML-KEM (FIPS 203) and ML-DSA (FIPS 204), held
to the PC's own test vectors byte for byte, and the PC's code opens what the
phone wraps (see [How it is kept in step with the PC](#how-it-is-kept-in-step-with-the-pc)).

## Installing

Download `SecretSpace-Android-<version>.apk` from the
[Releases](https://github.com/usermaneGermane/SecretSpace-Android/releases) page and open it on
the phone (Android 8.0 or newer; the phone asks once to allow installing apps
from the browser or file manager). Then either:

- **create a new account on this phone only**: a username and master
  password, nothing else. As on the PC, you then save the Emergency Kit (a
  text file with the Secret Key), write down the 12-word recovery phrase and
  type three of its words back. The phone holds the only copy: if it is lost
  or reset, the passwords are gone. Settings → Sync server → **Connect to a
  server** puts the account on your server later, with everything in it;
- **create a new account on your server**: the same, plus the server address
  (as on the PC), the server's certificate file (`server.crt`, the one the PC
  uses, copied to the phone) and the server's sign-up code (its token:
  `sudo secretspace-setup show-token` on the server). Nothing is written until
  the server has the account; your PCs can then sign in to it; or
- **sign in** to an account you already have on your server, with the server
  address, that certificate file, your username, master password and the
  Secret Key from the Emergency Kit.

After that the master password alone opens the account on the phone. The app
locks itself after a minute in the background (Settings → Security → Lock), blocks screenshots, clears a
copied password from the clipboard after 30 seconds, and keeps nothing in
Android's cloud backup.

## What the app does

It looks like SecretSpace on the PC (its design rules, "direction C"): the
same colours in light and dark, following the phone's setting; the Manrope
typeface (SIL Open Font License, shipped in the app as
`assets/Manrope-OFL.txt`); cards without borders; one green button per
screen for its main action; each site's letter on the same pastel tile as on
the PC; dates written as the PC writes them. A test checks that every text
colour is readable (WCAG AA) on every surface in both modes, and that no
screen uses a colour of its own.


- **Unlock with fingerprint** (Settings → Security), as Windows Hello on the
  PC: your fingerprint, face or, from Android 11, the phone's PIN opens the
  account after a lock and, from 5.1.3, right after the app starts. The
  master password is kept sealed to a key in the phone's secure hardware that
  works only after the phone has checked you (the sealed copy in the app's
  no-backup folder, for this phone only).
  From Android 11 on, where the PIN works too, a fingerprint added to the
  phone later opens SecretSpace as well: Android ties the key to the screen
  lock, and whoever can add a fingerprint knows the PIN. On Android 8 to 10
  adding one turns this off again. Off until you turn it on.
- **Autofill** (Settings → Security → Autofill): in other apps and browsers
  that use Android's autofill, a login form offers "Fill from SecretSpace".
  A web site is believed only from a browser the app can check *(5.4.0)*.
  Nothing leaves the vault until you tap it, unlock and pick the entry: the
  entries whose address is that site, or a site above it *(5.1.8)*, come first (on an `http://` page only those saved
  for `http://` *(5.1.9)*; an app is matched by
  its name; an IP address only by itself; an `ssh://`, `sftp://` or
  `rdp://` entry never *(5.1.5)*), and a search finds any other. New logins are not saved from
  other apps; add them in SecretSpace.
- **Vaults** (menu → Vaults), as the PC's Vaults window: each vault with
  where it lives; make one (it goes on the server at the next Sync), rename
  one you own, delete one (on the server first, so it disappears from your
  other devices; for every member if it is shared) or leave one someone
  shared with you, both confirmed with the master password. A vault of yours
  that is no longer on the server is kept here, marked and not synced, until
  you delete it here too or put it on the server again. A vault on the account's server shows its
  short id under its status, *Vault ID  4c7f7ed9*, as the server's admin
  page lists it; tap or long-press it to copy the whole id.
- **Sharing** (Vaults → Share, or ⋮ → Share on the vault you are in; Members on a vault shared with you), as
  the PC's Members window: your own fingerprint to read out; **Add a
  person** of the same server as editor, reader or owner, after you compare
  their fingerprint with them (that is what keeps a dishonest server from
  slipping in its own key); change someone's role; **Remove** someone, which
  gives the vault a new key in the same step so they can open nothing
  written afterwards, and their devices delete their copy at their next sync
  (a vault shared with you that you are removed from goes from this phone
  right after the next unlock — the app asks the server every time, it is
  not a setting — and says *No longer shared with you, so removed from this
  device*; nothing else is synced by that check, and if the server cannot be
  reached nothing changes and nothing is said. One you own or ever owned is
  kept, and only that one can be put back); **Change key**; **Check** a member
  you have not confirmed for this vault on this phone: they get no new key
  until you do *(5.4.0)*. The vault key reaches a member only wrapped to their
  own key, signed by yours.
- **Activity** (menu → Activity, or Vaults → Activity), as the PC's Activity
  window: who changed what in a vault, newest first, in the PC's words
  (*dave changed the password of “Mail”*), each line's signature checked
  against its author's key; **Check signatures** fetches the keys of people
  the phone has not met. Owners also see the **Server log**: uploads,
  members added and removed, key changes, with the address each came from.
  Values are never recorded, and neither is who looked at an entry.
- **Master password and recovery phrase** (Settings), as on the PC:
  **Change master password** (on a server, the server is changed first, so
  the two never disagree; other devices sign in again with the new one) and
  **New phrase** (the old words then open nothing). **Forgot your master
  password?** on the unlock and sign-in screens opens the account with its
  12 words: on this phone, or from its server on a phone that does not have
  it. You choose a new master password and get a new phrase and, because
  the phone keeps its Secret Key sealed under the forgotten password, a new
  Emergency Kit. After three wrong master passwords each further try waits
  longer (5 s, 15 s, 1 min, 5 min), as on the PC.
- **Import** (menu → Import into “…”): a CSV or JSON export from Chrome,
  Firefox, Bitwarden, LastPass, KeePass and others, read as the PC reads it,
  with notes and 2FA secrets. It says how many are new, skips duplicates,
  and names what the file holds that SecretSpace cannot store (custom
  fields, cards, attachments) before anything is added.
- **Export** (menu → Export “…”), after a warning and with the master password
  *(5.4.0)*: CSV for another
  password manager (archived entries left out) or JSON with everything,
  byte for byte the files the PC writes.
- An **address** is checked as on the PC (http and https; a bare
  `github.com/login` gets `https://`), and **Open** shows it in the browser.
  An `ssh://`, `sftp://` or `rdp://` address is kept too, with **Copy**
  only: never opened *(5.1.5)*.
- **Settings**, as on the PC: **Appearance** (as the phone is set, light or
  dark); **Lock** (as soon as you leave the app, or after 1 to 60 minutes
  away); **Sync after every change** (on until you turn it off) and
  **Sync when I unlock** (a full sync, off until you turn it on); with both,
  questions wait for Sync. (Whether you are still in each shared vault is
  checked at every unlock either way.) **Change address or certificate** of the server (no sign-up
  code); **Post-quantum protection** (a status line: always on from 5.0, see
  [SecretSpace 5.0](#secretspace-50-post-quantum-only)); **Save kit** again; **Updates**: Check for a new version, and a
  check when the app starts (off until you turn it on). The check is one
  request to GitHub for this app's releases. A newer version shows
  **Download**, which opens its APK (only a file of this app's own GitHub
  releases) in your browser; you open the downloaded file to install it. A
  build from an app store has none of this: the store updates the app.
- **Sort** the list by date or name (above the list), remembered. Search
  finds an entry by its name, username or address, as on the PC.
- **All vaults** (the vault menu above the list): every vault's entries in
  one list, each row naming its vault, searched and sorted together. A new
  entry asks which vault it goes to, as the PC's *Add an entry* does.
- A row in a vault someone else is in says **shared**, as on the PC.
- Every vault of the account, shared ones included (read only where you are a
  reader), with search.
- An entry: copy the username or password, the 2FA code of the moment (hidden
  until you press Show, which asks for the master password every time, as on
  the PC; leaving the entry or locking hides it again), the web
  address and notes; earlier versions, which can be put back.
- Add and edit entries, with the password generator and the strength meter; a
  2FA secret typed in or **scanned from the site's QR code** (phone only),
  hidden like the password: a saved one shows only after the master
  password, every time *(5.1.6)*.
- Archive, restore, delete for good, and the archive's keep-for setting.
- Move an entry to another vault.
- Sync, with the same questions as on the PC when both sides changed an entry.
- **Sync server** (Settings): connect an account that is on this phone only
  to a server (made there with the sign-up code, or, if the account is there
  already, without one), or stop syncing on this phone: the entries stay
  here and the server keeps its copy.
- **Log out of this device** (Settings) *(6.0.1)*: a sync first, then the
  account and its vaults go from this phone. What is only here is named
  before anything is removed.

## How it is kept in step with the PC

`core/` is plain Kotlin: everything that is not Android (formats,
cryptography, sync), tested on a PC without a phone.

- `tools/make_vectors.py` makes test data **with the PC app's own code**;
  `core/src/test/resources/vectors.json` is that data, and the Kotlin tests
  must reproduce every byte of it.
- `tools/make_merge_vectors.py` does the same for the merge, entry history,
  the change log and moves: 169 merges and each way of settling them, with
  the clock and fresh ids replaced by counters on both sides so that every
  byte can be compared.
- `HostileServerTest` plays a dishonest server, made up in memory: invented
  members, answers about somebody else, old keys, vaults that vanish, junk
  instead of a recovery copy, redirects and endless replies *(5.4.0)*.
- **The login of 6.0**: what is signed is checked against
  `login-vectors.json`, which every app and the server share.
  `LoginServerTest` moves accounts from a real 5.4 server to 6.0 and tries
  the login against a dishonest server with an HTTPS certificate of its own.
  `LoginConnectionTest` breaks the connection at every point of a request:
  what was signed for one connection must never arrive over another.
- `tools/check_on_pc.py` goes the other way: the PC's code opens what the
  Kotlin code made.
- **Post-quantum** (1.1): `make_vectors.py` also takes the PC's own
  post-quantum groups (its `tests/fixtures/make_pq_vectors.py`): fixed
  keysets → seeds and ML-KEM / ML-DSA public keys (every byte), the Ed25519
  signature on them, the PC's ML-DSA signatures (which must verify here),
  forged key sets (which must be refused), and hybrid wraps the PC made
  (which must open here) or damaged (which must not). `check_on_pc.py` checks
  the phone's PQ keys, both signatures and hybrid wraps with the PC's code.
  The lab test checks, on the server, that the wraps the phone writes at
  sharing and Change key are hybrid (1181 bytes), and that the PCs open them.
- **Post-quantum signatures** (1.2): the PC's `pq_key_sigs` group is added
  as the PC holds it (the groups already in `vectors.json` stay byte for
  byte as they are): its ML-DSA signatures on vault keys must verify here,
  the tampered ones must not. `check_on_pc.py` verifies the phone's
  `key_sig_pq` signatures with the PC's `verify_pq`. The lab test
  (`PqSign2Test`) writes, checks and back-fills them against the real
  server, and plays a dishonest server by editing its files.
- **Post-quantum seals** (1.3): the PC's `pq_change_seals` group is added
  the same way: its signed lines and their hashes, and seals that must
  check (or must not: another author, a changed name, line hash or
  signature byte, an id that is not its signature's hash, another
  account's key), every seal message byte for byte. `check_on_pc.py`
  checks seals made on the phone with the PC's `changelog` code. The lab
  test (`PqSealsTest`) has PCs and the phone seal and sync the same vaults,
  each checking the other's seals.
- **5.0, post-quantum only**: the PC's `fingerprint_v2` group is added at
  the end of `vectors.json` (fixed keysets → fingerprint v2, the exact bytes
  hashed, and the 4.x one), and `check_on_pc.py` checks the phone's
  fingerprints with the PC's `own_fingerprint`. The lab test (`V5Test`)
  runs against the 5.0 server: sign-up with the post-quantum keys, only
  hybrid wraps, required signatures, the Activity marks, the automatic
  upgrade, sharing refused without post-quantum keys, and a direct jump from
  data as 4.14 / 1.x left it (the lab takes the server, the PCs and the
  phone back to that).
- `tools/lab_server.py` starts a real SecretSpace Server 6.0 over HTTPS and fills
  it **with the PC app's own code**: an account with a personal vault, a
  second vault, and a vault another account shares with it. The Kotlin
  sign-in tests run against it, and afterwards the PC's code opens the account
  folder the phone wrote: the same vaults, nothing left to merge, and a vault
  made on the phone reaches the PC.
- CI does all of this against the PC app's current `main` on every change and
  once a week.

### Syncing (stage 3)

The phone merges exactly as the PC does: three-way, against the copy last
agreed with the server, so a change made on one side is never mistaken for a
deletion on the other; a change on both sides is a question for the user,
and whichever side loses is kept as an earlier version, an archived copy or
a second entry. Each change is signed into the vault's change log. In the
lab test the phone and a PC of the same account take turns, through a real
server: changes, a conflict settled each way, an edit made while the
question was open (kept, and synced), an entry added to a vault
another account shares, and at the end the PC finds nothing left to merge.

**You can change entries while a sync runs** *(6.0.1)*. A sync puts its merge
in the place of a vault only if that vault is still the one it merged. If you
saved something meanwhile, it does that vault again, with your change in it.
What you save after that is newer than the copy agreed with the server, and
goes with the next sync. `NoLostEditTest` saves a change before each single
request of a sync, against a real server, and looks for it afterwards in
memory, on disk and on a PC. Locking the app during a sync is safe too: after
the next unlock the old sync writes nothing any more.

**Sync after every change** *(6.0.1)* starts one second after the last change.
Whether something is not synced yet is read from the vaults themselves, set
against the copy last agreed with the server, so it is still known after the
app was closed. After a login the server refuses, nothing syncs by itself until
the next unlock or a press of Sync that gets through.

### Logging in to the server (6.0.0)

A login needs two things, and both come from your master password and your
Secret Key: the **Login Key**, and a **signature** that names the server. For
the signature the app takes a one-time number from the server, looks at the
certificate it sees on that very connection and at the address you entered,
and signs all of it. The server lets the login in only if the certificate is
its own (behind a reverse proxy: if its admin entered that address). The
signing key never leaves the phone; the server has only its public half. The
phone does not store it: it is made anew at every unlock, with the
fingerprint too.

- **An account from 5.x** has no public half on the server yet. The first
  login of a 6.0 app sends it, signed with the account's own signing key.
- **It is sent once.** This phone remembers, sealed in the account's file,
  which servers have it. Should one of them say later that it has none,
  SecretSpace does not send it again and asks you. The honest cause is a
  backup from before 6.0 that the admin put back. **Register again** then
  sends it once more. A sync that runs by itself, such as the one at unlock,
  only says so; press Sync to get the question.
- **“This server does not know the address you use”** is the server's own
  message: it is behind a reverse proxy whose address its admin has not
  entered. It says what to do. If there should be no proxy, do not use that
  connection.
- **Over plain `http://`** there is no certificate, so only the address is
  signed. That does not stop someone on the network in between.

### Signing in (stage 2)

A phone signs in to an account that already exists on a server, with the
username, master password and the Secret Key from the Emergency Kit. The
Secret Key is then kept on the phone, locked to the master password and to this
phone ([how](#new-in-517-the-secret-key-is-locked-to-the-phone)), so afterwards
the master password alone opens the account. The account is stored in the same folder layout as on the
PC. A vault key from the server is taken only when it is signed by the
account itself or by someone it has reason to trust, exactly as on the PC. An
account still in the format of SecretSpace 3 is not converted on the phone:
open it once on a PC first.

<!-- compatibility:start (the same text in all five repositories; tests/test_compatibility.py checks it) -->
## Compatibility

**From 5.0 every SecretSpace app and server has the same version number:**
6.x works with 6.x, and 5.x with 5.x. Before 5.0 the apps and the servers each had
their own numbers, and they did not line up: Windows 4.5 and Linux 2.4 are
the same app. Versions in one row belong together, and each needs a server
of the version shown **or newer**, for Windows or Linux alike.

| Windows app | Linux app | Server | Worth knowing |
|---|---|---|---|
| 6.0 and newer | 6.0 and newer | 6.0.0 | **a login is good for one server only**: every device and the server on 6.0 |
| 5.0 – 5.4 | 5.0 – 5.4 | up to 5.4.0 | post-quantum only; needs a 5.x server. Server 6.0 no longer serves it |
| 4.6 – 4.17 | 2.5 – 2.15 | 2.1.0 | keeps what a newer version added to your vaults, even if it does not know it |
| 4.5 | 2.4 | 2.1.0 | the web address: update every device before you use it |
| 4.4 | 2.3 | 2.1.0 | |
| 4.3 | – | 2.1.0 | no Linux release |
| 4.0 – 4.2 | 2.0 – 2.2 | 2.1.0 | the current account format |
| 3.x | 1.x | 2.0.0 | the format before it; newer servers keep serving it |
| 2.x | 0.x | up to 5.1.8 | one vault file per user; finished. Server 5.1.9 and newer no longer syncs it |

Before 5.0 the Android app had its own numbers too. It uses the same
accounts as the Windows and Linux apps, side by side with them:

| Android app | Server | Worth knowing |
|---|---|---|
| 6.0 and newer | 6.0.0 | a login is good for one server only, like every 6.0 app |
| 5.0 – 5.4 | 5.0.0 up to 5.4.0 | post-quantum only, like every 5.x app |
| 0.13 – 1.3 | 2.1.0 | a removed member's copy is deleted right after unlock (from 0.13.3; before, at the next Sync) |
| 0.1 – 0.12 | 2.1.0 | a removed member's copy stays, marked; from 0.3 an account can also live on the phone only |

- **Update the server first**, then the apps.
- **SecretSpace 6.0 needs 6.0 everywhere.** Server 6.0.0 refuses apps older
  than 6.0, and 6.0 apps need server 6.0.0. An app that is not updated yet
  says so and does not sync; its vaults open as always and nothing is lost.
  Accounts move to the new login by themselves at the first sync. Make a
  backup of the server before the update: a 5.x server must not run on a store
  that 6.0 has used. Behind a reverse proxy the server's admin enters the
  address the apps use, once.
- **Android opens accounts in the current format only** (Windows 4.x /
  Linux 2.x). An account still from 3.x / 1.x is refused until a PC
  converts it. Like 4.7 / 2.6, it tells the server what it is, and it opens
  a vault that needs a newer app **read-only**. 1.0 is its first stable
  version.
- **A removed member's copy is deleted** only by Windows 4.13, Linux 2.11 and
  Android 0.13 or newer. An older device keeps its last copy. From Windows
  4.14.1, Linux 2.12.1 and Android 0.13.3 it goes right after unlock, every
  time; before that, at the next Sync.
- **Every device of an account on 4.x / 2.x, or none.** Once one device has
  converted an account to the current format, 3.x / 1.x devices cannot sync
  it. A shared vault stays in the old format until every member's account
  is converted.
- **Before 4.6 / 2.5 an app drops entry fields it does not know** when it
  saves, and that then syncs to your other devices. Devices on different
  versions below that are fine as long as you do not use what only the newer
  one has (the web address of 4.5 / 2.4).
- **From 4.7 / 2.6 the versions are checked by themselves.** The app tells
  the server what it is, and the server (2.3.0 for Windows, 2.4.0 for Linux)
  can say that an app is too old. A vault can say which version it needs: an
  older app that knows the check opens it **read-only** instead of damaging
  it. Nothing asks for that yet. Older servers and apps work as before.
- **Server admin is a web page on the server from 5.1.0:**
  https://<server>/admin, on port 443 and from the local network only,
  with web admins set by `secretspace-setup admin password NAME`. The app
  window (Windows 4.14 - 5.0, Linux 2.12 - 5.0) is gone; on a 5.1 server it
  says where the page is. The 5.1 apps only link to the page. Server 5.1
  serves every 5.0 app; Android and iPhone are 5.1 from 5.1.1.
- **HTTPS with one command** needs server 2.2.1, and apps 4.0.1 / 2.0.1 to
  keep their sync state when the address changes.
- **SecretSpace 5.0 is post-quantum only.** Server 5.0.0 refuses apps older
  than 5.0 (they say so and change nothing), and 5.0 apps need server 5.0.0.
  Update the server and every device together. Each device can go straight
  to 5.0 from any 4.x / 2.x / Android / iPhone version: it publishes the
  account's post-quantum keys, adds the signatures and seals, and an owner's
  device gives every vault still protected the classic way a new key by
  itself. Accounts must have post-quantum keys to receive a shared vault.
  The iPhone app needs iOS 26 for every vault except the personal one.
- **Post-quantum protection** (before 5.0) needed server 2.6.0 (Linux) / 2.5.0 (Windows)
  and Windows 4.15, Linux 2.13, Android 1.1 or iPhone 0.2.1 (iOS 26). Turn
  it on only when every device of the account has an app that has it: an
  older app cannot open a vault key wrapped post-quantum. Older servers keep
  working; the switch then stays off. Post-quantum signatures on vault keys
  need server 2.7.0 (Linux) / 2.6.0 (Windows) and Windows 4.16; an app
  without them still accepts the key by its classic signature.
<!-- compatibility:end -->

## Building

JDK 21, the Android SDK (platform 37.1) and Gradle (the wrapper fetches it):

```bash
./gradlew :core:test                                                    # sign-in tests skipped
py -3 tools/lab_server.py ../SecretSpace-Client-Windows/sourceFiles -- ./gradlew :core:test
./gradlew :app:assembleGithubDebug                                      # the app, as on the Releases page
./gradlew :app:bundleStoreRelease                                       # the app for the app stores
py -3 tools/make_vectors.py ../SecretSpace-Client-Windows/sourceFiles   # new test data
```

Two builds of the same app, with the same id, version and signing key:
`github` is the APK of the Releases page; `store` is for Google Play and the
Samsung Galaxy Store and never asks GitHub for a newer version nor offers one,
because the store updates the app. APKs are under
`app/build/outputs/apk/<github or store>/`, bundles under `app/build/outputs/bundle/`.

`env.sh` sets up the build environment used for development, kept apart from
the rest of the PC (JDK, SDK, emulators). Releases are signed with the
project's key, which is not in this repository (`SECRETSPACE_SIGNING`).

## Licence

GPL-3.0, as the rest of SecretSpace. The app contains the
[Public Suffix List](https://publicsuffix.org/) (Mozilla Public License 2.0;
the notice is in the file, `core/src/main/resources/secretspace/core/public_suffix_list.txt`)
and the Manrope typeface (SIL Open Font License, `assets/Manrope-OFL.txt`).
