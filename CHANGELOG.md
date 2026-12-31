# Changelog

Every released version of SecretSpace-Android, newest first. Built from the [GitHub releases](https://github.com/usermaneGermane/SecretSpace-Android/releases). Download, install and checksum notes are left out: they are on each release page. Pre-releases (test versions) are marked.

## [6.0.1](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v6.0.1) - 2026-12-31

**SecretSpace for Android 6.0.1:** syncs by itself.

- **Syncs after every change.** Add, edit, move, archive, restore or delete an entry, and a moment later it is on your server. You can go on working meanwhile. *Settings → Sync server → Sync after every change* turns it off, for this phone and account.
- **It never interrupts you.** It waits while a form or a dialog is open, and questions wait until you press Sync. If your server can't be reached, the line under your name says *Not synced yet, will try again*; the app tries every five minutes while it is unlocked, and after the next unlock.
- **Nothing you save during a sync is lost.** Until now a change saved in the moment a sync ended could be overwritten. An open form also no longer puts back what another device changed in the fields you did not touch.
- **Log out of this device** (Settings) takes the place of *Remove this account from this phone* for an account on a server. It syncs first. If something is only on this phone, it says which vaults and how many entries, and removes nothing until you decide.
- **“Changed it on another device?”** After a wrong master password, an account on a server can take over the new master password from there. What was not synced yet stays on the phone and is synced then.

No change to the vault format or its encryption. The server stays on 6.0.0.

**Works with** SecretSpace server 6.0.0 and newer, and every 6.x app.

## [6.0.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v6.0.0) - 2026-12-30

**SecretSpace for Android 6.0.0:** a login for one server only.

**Update the server and every device.** SecretSpace 6.0 syncs only with SecretSpace Server 6.0 or newer, and that server takes only apps from 6.0 on. Until both are updated a sync says so and changes nothing. Your vaults open as always.

- **A login is now good for one server only.** The app signs which server it is really connected to, and the server checks that. What this app sends to one server is of no use at another.
- **A new master password and a recovery are signed too**, by your account's own key, which only your devices have.
- **Your account moves by itself** at the first sync with 6.0. There is nothing to type and nothing to choose. The other devices need no new sign-in.
- **SecretSpace does not go back to the old login.** If a server says that it does not know your login any more, the app stops and asks you. That is right only when the server's admin put back a backup from before 6.0; then choose **Register again**. If nobody did, choose **Cancel**.
- **Behind a reverse proxy** the server's admin enters the address you use, once. Until then the app shows what the server says about it.
- **Use https.** On a plain `http://` address there is no certificate to sign, so this protection works there only when the server's admin entered its address (`public-urls`).

No change to the vault format or its encryption.

**Works with** SecretSpace server 6.0.0 and newer, and every 6.x app. Update the server first, then every device.

## [5.4.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.4.0) - 2026-12-28

**SecretSpace for Android 5.4.0:** security fixes.

- **Autofill:** a web site is believed only from a known browser, checked by its signing certificate. The window always names the app that asks. Login fields of different sites, or in a frame of another site, get nothing. On an http page the search no longer fills a login saved for https.
- **Master password again** before a plain-text export, the Emergency Kit and a new recovery phrase.
- **Lock and wrong-password delay** go by the phone's running time, not by the date. A file picker holds the lock off for three minutes at most.
- **Keyboards** are asked not to learn from any field and to suggest nothing.
- **Sharing:** a new vault key goes only to members you confirmed for that vault on this phone (*Check the members of this vault*). A vault shared before 5.4.0 needs this check once.
- **Your own vaults are never deleted because of what the server says.** One that is no longer there stays, marked; put it on the server again or delete it here.
- **Old vault keys are refused**, answers about another name too, and vault ids that are not written as one.
- **Entries:** a version replaced by a sync stays in the entry's history.
- **Recovery copy:** signed by the account; one without a signature no longer replaces the copy on the phone, both are kept.
- **The fingerprint is asked for only when you press *Unlock with fingerprint*.** Until now the app asked at once, before you could pick the account.
- **Server replies** have a size limit and redirects are not followed.
- **Corrected in the README:** from Android 11 on, a fingerprint added to the phone later opens SecretSpace too.

No change to the vault format or the encryption.

**Works with** SecretSpace server 5.0, 5.1 and 5.4, and every 5.x app. Update the server to 5.4.0 too: some of the fixes are there.

## [5.1.12](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.12) - 2026-12-27

**SecretSpace for Android 5.1.12:** one vault that cannot be synced no longer stops the others.

- **The problem:** when one vault could not be synced, for example because the app does not trust the key the server offers for it, the sync ended there. The vaults after it were not synced.
- **Now** that vault is left as it is, and all the others are synced. Nothing of the vault with the problem is sent.
- **You see which one and why:** a message names each vault that was not synced, with the reason, and stays until you close it. *Try again* is right there. It also comes after the sync at unlock.
- **The line under your name** keeps the time of the last complete sync when a vault was left out.
- **As before,** a server that does not answer or refuses the login ends the sync.

No change to the vault format, the account on the server or the sync protocol.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.x app.

## [5.1.11](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.11) - 2026-12-27

**SecretSpace for Android 5.1.11:** the buttons at the top stay free while the app syncs, and a clear message when your server cannot be reached.

- **The problem:** while the app synced, the *Syncing…* bar lay over the top of the screen. On the vault screen it covered Sync, Lock and the menu with Settings until the sync was done.
- **Now** the vault screen says *Syncing…* in the line under your name. Nothing is covered and nothing moves. The other screens show it at the bottom, in a place of its own.
- **You can go on while it syncs:** open entries, Settings, Vaults and Archive, or lock the app. Import and Export wait until the sync is done. Members and the Server log load when it is done. Anything else that has to wait now says so; before, it did nothing.
- **When your server can't be reached,** pressing Sync now says so in plain words: your vaults keep working and your changes go to the server at the next sync. *Try again* is right there, and the technical part is a small line below.
- **No message at every unlock:** with *Sync when I unlock* on and the server away, the line under your name says *Offline* and nothing pops up.
- **The line under your name tells the truth:** it said *Synced with your server* even after a sync that failed. Now it says when the last sync went through, for example *Synced 14:05* or *Offline · synced 14:05*.
- **Faster to know:** the app waits 10 seconds for a server that does not answer, not 20.
- **A connection that breaks off** half-way is called that, and no longer a rejected certificate or an unexpected reply.
- **Locking during a sync:** the sync still finishes. If it has a question or a result, nothing of that appears over the lock screen any more. The question comes at the next Sync.

No change to the vault format, the account on the server or the sync protocol.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.x app.

## [5.1.10](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.10) - 2026-12-26

**SecretSpace for Android 5.1.10:** the app reaches a server on your own network again on Android 17, and says what is wrong if it may not.

- **The problem:** from Android 17 on, an app may connect to devices on your local network only if you allow it. SecretSpace did not ask, so on Android 17 signing in and syncing with a server at home (for example `https://192.168.1.10:59872`) ended after 20 seconds with *Could not reach…*.
- **Now it asks,** just before the first contact with such a server: first in its own words, then Android asks. Android calls this permission *Nearby devices*. SecretSpace uses it for your server only.
- **After this update,** an account that already syncs with a server at home is asked about once, right after you unlock. Choose *Allow* and syncing works again.
- **Who is not asked:** phones with Android 16 or older, accounts on this phone only, and accounts on a server with a public internet address.
- **If you say no,** your vaults on the phone keep working. Sync and everything else that needs the server then says so at once, with a button to Android's settings: **Apps → SecretSpace → Permissions → Nearby devices**.
- **Settings has a link to the privacy policy.**
- **Devices without a back camera** can install the app from an app store. Scanning a QR code is optional, as before.

No change to the vault format, the account on the server or the sync protocol.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.x app.

## [5.1.9](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.9) - 2026-12-24

**SecretSpace for Android 5.1.9:** autofill no longer offers a login saved for https on an unencrypted page.

- **Autofill, the new rule:** on an unencrypted page (`http://`) the app offered logins saved for the `https://` address of the same site. It no longer does. This is the rule the PC apps already have.
- **What counts as https:** an Address that starts with `https://`, or with no scheme at all (`bank.example`). A login saved with `http://` is offered on both kinds of page.
- **What changes for you:** a router, NAS or other device with only an `http://` page is no longer offered a login saved with `https://` or without a scheme. **To fix it,** open the entry, press Edit and set **Address** to the `http://` address, for example `http://router.example`. Local names and IP addresses follow the same rule.
- **The autofill window says so** when a page is not encrypted. Its search still finds every login, so you can fill one yourself.
- **When it is not known:** Android 8.0 and 8.1 never tell an autofill app if the page is encrypted, and on newer versions a browser can leave it out. The app then goes by the site's name as before and tells you to look at the address bar. It never claims the page is encrypted.

No change to the vault format, the account on the server or the sync protocol.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.x app.

## [5.1.8](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.8) - 2026-12-24

**SecretSpace for Android 5.1.8:** the names of your vaults and contacts are sealed on the phone, and autofill is stricter about which site a login belongs to.

- **Autofill, the new rule:** a login is offered on the site of its Address and on that site's subdomains, never the other way round. A `www.` in front of the Address does not count.
- **Autofill, what changes for you:** a login saved for a subdomain (for example `login.example.com`) may no longer be offered on the parent site (`example.com`) or on its other subdomains. **To fix it,** open the entry, press Edit and set **Address** to the parent site, for example `https://example.com`: it is then offered there and on every subdomain. The search in the autofill window still finds every login.
- **Shared hosting:** names under which anyone can have a site (`github.io`, `co.uk`, `herokuapp.com` and about 10,000 more, from the Public Suffix List) are never taken for one site. An entry for `github.io` itself is offered on exactly that address only.
- Apps are matched by name as before.
- **Names are sealed:** a settings file of the app (`account.json`) held the names of your vaults and the usernames and fingerprints of the people you share with in clear text. Someone with a copy of the app's files could read them, but no passwords. They are now encrypted and open only when the account is unlocked.
- **By itself:** an account already on the phone is changed at its next unlock. If that fails, the old file stays and the unlock goes on.
- **If that list is ever damaged or changed by someone,** the app now says so and does not sync until you decide. It never quietly starts again with "nobody known yet".
- **Older versions cannot open the new file.** After this update, SecretSpace for Android 5.1.7 or older says the account was made by a newer version. A PC app older than 5.3.7 says the same about a copy of the phone's account folder. A copy of the app's files made before this update still holds the names in clear text.

No change to the vault format, the account on the server or the sync protocol.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.x app.

## [5.1.7](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.7) - 2026-12-23

**SecretSpace for Android 5.1.7:** the Secret Key is now locked to your phone too.

- **Before:** the phone kept your account's Secret Key sealed under the master password only. Someone with a copy of the app's files could try passwords on them, on their own computer.
- **Now** the stored Secret Key opens only with the master password **and** a key kept by the phone's own key store (Android Keystore), which cannot be copied out. A copy of the files alone is no longer enough to try passwords.
- **Nothing to do:** an account already on the phone is changed at its next unlock, and the app says so once. Unlocking, fingerprint and autofill work as before; a changed screen lock or fingerprint does not matter.
- **Keep your Emergency Kit.** You need it on a new phone, or if this phone is reset or its key store loses the key. *Settings → Emergency Kit → Save kit…* makes the file again.
- On a phone whose key store does not work, the Secret Key stays under the master password as before.

A copy of the app's files made before this update can still be attacked the old way. If you think someone has one, change the master password and the passwords kept in the vault. No change to the vault format, the sync protocol or the other apps.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.x app.

## [5.1.6](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.6) - 2026-12-18

**SecretSpace for Android 5.1.6:** the 2FA secret is hidden in the edit screen.

- **2FA secret:** the edit screen showed an entry's 2FA secret in clear text. It is now hidden like the password, with **Show** / **Hide**.
- **A saved secret** is shown only after the master password, asked every time, as the entry's 2FA code. The fingerprint does not count. **Hide** never asks.
- **A secret you are typing** (a new entry, an entry without one, the field emptied first, or one scanned from the site's QR code) is your own and shows at once.

The same rule is in the PC apps since 5.3.0 and in the iPhone app 5.1.6. Nothing else changes: no change to the look, the vault format, the encryption or the sync protocol.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.x app.

## [5.1.5](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.5) - 2026-12-16

**SecretSpace for Android 5.1.5:** the Address field takes ssh://, sftp:// and rdp://, and an IP address autofills only on itself.

- **Address:** the entry field "Web address" is now **Address**. Besides web addresses it also takes the address of an SSH, SFTP or remote-desktop login, for example `ssh://192.168.222.133` or `rdp://10.0.0.5`, stored as you typed it. Such an address is shown with Copy and is never opened; only http:// and https:// addresses get an Open button. Other kinds of address are still refused, and a bare host or IP address still becomes https://.
- **Autofill:** an entry with an ssh://, sftp:// or rdp:// address is never suggested. An IP address now matches only itself: an entry for `10.3` is no longer offered on `10.10.10.3`.
- Imported ssh://, sftp:// and rdp:// addresses are kept.

The same change is in the PC apps 5.2.1 and the iPhone app 5.1.5. Nothing else changes: no change to the vault format, the encryption or the sync protocol.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.0, 5.1 and 5.2 app.

## [5.1.4](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.4) - 2026-12-11

**SecretSpace for Android 5.1.4:** faster sync.

- **One login per sync.** Before, every vault logged in again, which cost a password check on the server and left a session open for each vault. If the session ends half-way through, the app logs in once more and carries on.
- **Unchanged vaults are not downloaded.** A vault that nothing has changed since the last sync (on this phone or anywhere else) is skipped. Anything else downloads as before.
- **Each member list is asked for once per sync.** The membership check after unlocking still asks the server every time.
- **One connection per sync.** The app now keeps its connection to the server open between requests instead of opening a new one each time. This needs server 5.1.7 or later; older servers work as before.

A sync with nothing new (4 vaults) now makes 7 requests over 1 connection, instead of about 20 requests over 20 connections. Nothing in the app looks or works differently.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.0 and 5.1 app.

## [5.1.3](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.3) - 2026-12-10

**SecretSpace for Android 5.1.3:** fingerprint unlock right after the app starts.

- With unlocking by fingerprint (face or PIN) on, the app no longer asks for the master password the first time after it starts (or after Android closed it in the background). The fingerprint is asked for at once; cancel it to type the password instead. The AutoFill screen in other apps works the same way.
- How: the master password, sealed to the app's Android Keystore key, is kept in the app's private storage on this phone. It is never backed up or copied to another phone, and only your fingerprint, face or PIN opens it.
- It is deleted when you turn fingerprint unlock off for the account, remove the account, or add a new fingerprint. If the master password was changed on another device, the app asks for the new one once, then the fingerprint works again.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.0 and 5.1 app.

## [5.1.2](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.2) - 2026-12-10

**SecretSpace for Android 5.1.2:** open the server's admin page from the phone.

- **Open server admin page** in *Settings → Sync server*, like the PC apps: it opens `https://<your server>/admin` in the browser, on the port the server says (server 5.1.6; 443 with an older server). When the server's admin page is off it says so. It shows only for an account on a server that has the admin page (server 5.1 or newer).

**Works with** SecretSpace server 5.0 and 5.1, and every 5.0 and 5.1 app.

## [5.1.1](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.1.1) - 2026-12-10

**SecretSpace for Android 5.1.1:** each vault's short id.

- **Vault ID:** *Vaults* now shows each vault that is on your server with its short id, e.g. **Vault ID 4c7f7ed9**. Tap it to copy the whole id. It is the id the server's admin page lists the vault by: a vault's name is encrypted, so the server never sees it, and server 5.1.5 lets the admin give each vault a label there. Vaults only on this phone show no id.
- The version goes from 5.0.0 to 5.1.1, to match the Windows and Linux apps. There was no Android 5.1.0; nothing else changes.

**Works with** SecretSpace server 5.0 and 5.1, and every 5.0 and 5.1 app.

## [5.0.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v5.0.0) - 2026-12-06

**SecretSpace for Android 5.0.0:** post-quantum only. The version jumps from 1.3 to 5.0 to match every other SecretSpace app.

**SecretSpace 5.0 is post-quantum only**, and every SecretSpace app and server now has the same version number: the same 5.x works together.

- **Always on:** no switch any more. Each account's post-quantum keys (ML-KEM-768, ML-DSA-65) are published at the first sync.
- **Only post-quantum from now on:** vault keys are wrapped with X25519 + ML-KEM-768 and signed with Ed25519 + ML-DSA-65; every batch of change-log lines gets an ML-DSA-65 seal.
- **Old vaults upgrade by themselves:** an owner's device gives every vault still protected the classic way a new key at sync, once every member is on 5.0.
- **New fingerprint:** it now covers the post-quantum keys too, so the number you compare has changed. People you already checked stay checked; compare once more when you can.
- **Sharing** needs the other account to be on 5.0 (it must have post-quantum keys).
- **Activity** marks each line *post-quantum*, *not sealed yet* or *classic*.

**Update everything together:** server 5.0.0 refuses apps older than 5.0 (they say so and change nothing), and 5.0 apps need server 5.0.0. Update the server first, then every device. Each device can go straight to 5.0 from the version it has now.

## [1.3.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v1.3.0) - 2026-12-06

**SecretSpace for Android 1.3.0:** post-quantum seals on the change log (step 2), the same as Windows 4.17.0 and Linux 2.15.0.

Every change in a shared vault is written to its change log, and each line is signed by its author (Ed25519). 1.3 adds a quantum-safe layer without making vaults heavy: each author adds one **ML-DSA-65 seal** per sync, covering all of that author's new lines.

- **Nothing to turn on:** it follows *Settings → Post-quantum protection*. Seals are made at Sync.
- **Activity** marks a line *post-quantum* when a valid seal from its own author covers it. A seal that does not check out is noted under the list and ignored; it never marks a line as bad.
- **Small:** about 4.4 KB per seal, at most 200 kept per vault. Older versions keep the seals untouched.

No server update needed.

## [1.2.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v1.2.0) - 2026-12-05

**SecretSpace for Android 1.2.0:** post-quantum signatures on vault keys (step 2), the same as Windows 4.16.0 and Linux 2.14.0.

Each vault key that reaches a member carries the signature of the account that handed it out, so a dishonest server cannot slip in a key of its own. That signature was Ed25519 alone; 1.2 adds an **ML-DSA-65** signature next to it.

- **Nothing to turn on:** it follows *Settings → Post-quantum protection*. With the switch on and SecretSpace Server 2.7.0 (Linux) / 2.6.0 (Windows), new vaults, sharing and *Change key* are signed both ways.
- **Existing vaults get it at the next Sync:** the phone adds the post-quantum signature to every copy of a vault key you signed, after checking each one's classic signature. No new key is needed.
- **Checking:** a key that carries a post-quantum signature is accepted only when it checks out against the signer's verified post-quantum key. Keys from before keep working with their classic signature.

## [1.1.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v1.1.0) - 2026-12-05

**SecretSpace for Android 1.1.0:** post-quantum protection (step 1), the same as Windows 4.15.0 and Linux 2.13.0.

A vault's key travels to its members wrapped to each member's public key. Until now that was X25519 alone, which a future quantum computer could break: whoever copies the server's store today could open those vault keys later. 1.1 adds a quantum-safe layer.

- **Settings → Post-quantum → Post-quantum protection**, **off** by default. Turn it on once **every device of the account** has a version with it (Windows 4.15, Linux 2.13, Android 1.1; iPhone follows): an older app cannot open a key wrapped the new way. It needs SecretSpace Server 2.6.0 (Linux) / 2.5.0 (Windows); with an older server it says so and stays off.
- **Hybrid:** vault keys are wrapped with **X25519 + ML-KEM-768** together, secret as long as either holds. Your new vaults, sharing and *Change key* use it when the member is ready too; otherwise the classic wrap, as before.
- **Your fingerprint does not change.** The post-quantum keys come from your keyset (the same on every device) and are vouched for by your signing key and an **ML-DSA-65** signature; keys whose signatures don't check out are ignored.
- **Members** shows each member's copy as *post-quantum* or *classic*; for a vault you own whose members are all ready, **Upgrade to post-quantum** gives it a new key with every copy post-quantum. Never done by itself.

Nothing changes until you turn the switch on; older vaults and apps keep working.

## [1.0.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v1.0.0) - 2026-11-30

**SecretSpace for Android 1.0.0:** the first stable release. It is 0.13.3, tested on a real phone, with the version number changed: nothing else is new. Installs over 0.13.3 (or any earlier version) and keeps your account.

**What the app does**
The same accounts and vaults as SecretSpace on Windows and Linux, side by side with them, with everything the PC app does with your vaults that makes sense on a phone:
- an account on the phone only, or on your own SecretSpace Server (made there with its sign-up code, or signed in to one you already have); a phone-only account can be put on a server later;
- sync with the PC's three-way merge and the same questions when both sides changed an entry;
- entries with the password generator, earlier versions, archive, and 2FA codes (typed or scanned from the site's QR code, shown only after your master password);
- vaults: make, rename, delete, leave, put back, move entries between them, and all vaults in one list;
- sharing: members and roles, the fingerprint check, removing someone with a new key; whether you are still in each shared vault is checked at every unlock, and one you were removed from is deleted from the phone;
- the signed change log of each vault, and the server's log for owners;
- a new master password, recovery with the 12-word phrase, a new phrase;
- import from other password managers (CSV or JSON) and plain export;
- unlock with your fingerprint, face or PIN, and autofill in other apps;
- the desktop's look, light and dark;
- settings as on the PC, including the update check.

## [0.13.3](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.13.3) - 2026-11-30 (pre-release)

**New in 0.13.3:** removed from a shared vault? It now goes from the phone right after you unlock, not at the next Sync.

- After every unlock the app asks the server which shared vaults you are still in. It is not a setting: it happens whether **Sync when I unlock** is on or off.
- A vault you were removed from, or whose owner deleted it, is deleted from the phone at once, and the app says *No longer shared with you, so removed from this device*. A vault you own is kept, as before.
- Nothing else is synced by this check: entries, names and keys still wait for Sync (or for **Sync when I unlock**, which still decides whether a full sync runs too). If the server cannot be reached, nothing changes and nothing is said.

## [0.13.2](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.13.2) - 2026-11-29 (pre-release)

**Fixed in 0.13.2:** a shared vault you were removed from, and that was put back on 0.12, made every Sync fail with *The server already has another vault with the id of …*.

- At the next Sync that copy is now deleted, as a removed member's copy is (*no longer shared with you, so removed from this phone*), and the Sync goes on.
- **Put back** (Vaults) is offered only for a vault you own.

## [0.13.1](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.13.1) - 2026-11-29 (pre-release)

**New in 0.13.1:** *Settings → Updates* now downloads the new version instead of opening the GitHub page (which on a phone looks like the source code).

- When a newer version is found, **Download 0.x.y** opens its APK file in your browser, which downloads it. Open it from the notification or from Downloads to install: it updates SecretSpace and keeps your accounts. Android may ask once to allow installs from your browser.
- Only a file from this app's own GitHub releases is offered; anything else falls back to the release page.
- *What is new* still opens the release page.

On 0.13.0 or older the button still opens the page: to get 0.13.1, use the link below once.

## [0.13.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.13.0) - 2026-11-28 (pre-release)

**New in 0.13.0:** two changes from the first real-phone test. Installs over 0.12.0 and keeps your account.

**Sharing is easier to find**
- The vault menu (⋮) now has **Share “…”** for a vault you own, or **Members of “…”** for one shared with you.
- On the Vaults screen the Share / Members link is always there; if the vault cannot be shared yet (for example it was never synced), it says why.

**A removed member keeps no copy**
- When an owner removes you from a shared vault, or deletes it, the phone deletes its copy at the next sync and says so: *no longer shared with you, so removed from this phone*. Same on the PC from Windows 4.13.0 / Linux 2.11.0.
- A vault you **own** is kept when it disappears from the server, so you can put it back.
- After Sync the message now also names vaults that arrived from the server.

No app can take back what a removed member already saw or wrote down, and a device that never syncs again keeps its copy: change the passwords that matter.

## [0.12.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.12.0) - 2026-11-28 (pre-release)

**New in 0.12.0:** the finishing round before 1.0. Installs over 0.11.0 (tested from 0.4.0) and keeps your account.

**2FA codes, as on the PC**
- An entry's 2FA code is hidden until you press **Show**, which asks for your master password every time. Copy works only while the code is shown. Leaving the entry or locking hides it again.

**The list**
- A row in a vault someone else is in says **shared**, as on the PC.

**Fixed**
- Two code-check warnings in the fingerprint and settings screens.

With this release the Android app has every feature of SecretSpace on the PC that makes sense on a phone:
- accounts on the phone or a server;
- vaults, sharing and the change log;
- password change and recovery;
- import and export;
- settings;
- fingerprint unlock and autofill.

1.0.0 follows after a test on a real phone.

## [0.11.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.11.0) - 2026-11-28 (pre-release)

**New in 0.11.0:** all your vaults in one list. Installs over 0.10.0 and keeps your account. Still an early version.

**All vaults**
- The vault menu above the list has **All vaults** (when you have more than one): every vault's entries together, searched and sorted as one list, each row naming its vault, as on the PC.
- A **new entry asks which vault** it goes to, as the PC's *Add an entry* window does.

## [0.10.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.10.0) - 2026-11-28 (pre-release)

**New in 0.10.0:** the PC's settings on the phone. Installs over 0.9.0 and keeps your account. Still an early version.

**Settings**
- **Appearance**: as the phone is set, light or dark. The status and navigation bars follow.
- **Lock** (Security): as soon as SecretSpace leaves the screen, or after 1, 5, 10, 30 or 60 minutes away. It stays 1 minute unless you change it.
- **Sync when I unlock** (Sync server): off until you turn it on. After an unlock the account syncs by itself, and questions wait until you press Sync.
- **Change address or certificate** of your server, without a sign-up code. The server's version is shown once a sync has asked.
- **Save kit**: your Emergency Kit again.
- **Updates**: *Check for a new version*, and a check when SecretSpace starts (off until you turn it on). It is one request to GitHub for this app's releases and sends nothing about you or your vaults. A newer version opens its page; nothing is downloaded.

**The list**
- **Sort** above the list: recently or oldest modified, name A → Z or Z → A, remembered.
- Search finds an entry by its name, username or web address, as on the PC. It no longer looks inside notes.

## [0.9.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.9.0) - 2026-11-28 (pre-release)

**New in 0.9.0:** bring your logins in from another password manager, take them out again, and safer web addresses. Installs over 0.8.0 and keeps your account. Still an early version.

**Import** (menu → Import into “…”)
- Reads a CSV or JSON export from Chrome, Firefox, Bitwarden, LastPass, KeePass and others, exactly as SecretSpace on the PC reads it, with notes and 2FA secrets.
- Before anything is added it says:
  - how many entries are new, and how many duplicates it skips;
  - what the file holds that SecretSpace cannot store (custom fields, cards, attachments), so you keep the original until you have checked.
- A password with a quote in it (Chrome writes `"a""b"`) is read correctly.

**Export** (menu → Export “…”)
- After a warning: **CSV** for another password manager or a browser (archived entries left out), or **JSON** with everything, the archive included.
- The files are the same as the PC writes. They are not protected: delete them once you are done.

**Web addresses**
- Checked as on the PC: only http and https, and a bare `github.com/login` gets `https://`. A `javascript:` or `file:` address is refused.
- An entry's web address has an **Open** button that shows it in the browser.

## [0.8.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.8.0) - 2026-11-28 (pre-release)

**New in 0.8.0:** your master password and recovery phrase, as on the PC. Installs over 0.7.0 and keeps your account. Still an early version.

**Master password** (Settings)
- **Change master password**: the current one, then the new one twice, with the strength meter. For an account on a server, the server gets the new one first. If it cannot be reached, nothing changes anywhere. Your other devices then sign in again with the new password. Fingerprint unlock keeps working.

**Recovery phrase** (Settings)
- **New phrase**: 12 new words, saved (on the server first) only after you tick "I wrote them down". The old words then open nothing.

**Forgot your master password?** (unlock and sign-in screens)
- Your username and the 12 words open the account: from this phone, or from its server on a phone that does not have it.
- You choose a new master password and get a new recovery phrase and a new Emergency Kit. The phone keeps the old Secret Key sealed under the forgotten password, so a new one is made.
- Nothing is written until you press **Recover**, and the server is changed first.

**Wrong passwords**
- After three wrong master passwords, each further try waits longer: 5 seconds, 15 seconds, 1 minute, 5 minutes. This is a speed bump against someone holding the phone, as on the PC.

## [0.7.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.7.0) - 2026-11-28 (pre-release)

**New in 0.7.0:** who changed what, as in the PC's Activity window. Installs over 0.6.0 and keeps your account. Still an early version.

**Activity** (menu → Activity, or Vaults → Activity)
- The vault's change log, newest first, in the same words as on the PC, for example *dave changed the username and password of “Mail”*.
- Each line's signature is checked against its author's key. A line that does not match is shown in red. An author this phone has not met yet is shown in amber: **Check signatures** fetches their keys.
- Values are never recorded, and neither is who looked at an entry or copied a password.
- **Server log** (owners of a vault on the server): what the server noted, meaning uploads, members added, roles changed and key changes, with the address each request came from.
- An entry's "Changes" now read the same way.

## [0.6.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.6.0) - 2026-11-28 (pre-release)

**New in 0.6.0:** sharing a vault, as in the PC's Members window. Installs over 0.5.0 and keeps your account. Still an early version.

**Sharing** (Vaults → Share, once the vault is on your server)
- **Your fingerprint**, to read out to someone who is sharing a vault with you.
- **Add a person** with an account on the same server, as editor, reader or owner. First the app shows the fingerprint they must read to you, in person or on the phone. Only when it matches does the vault's key go to them, wrapped to their own key and signed by yours. So a dishonest server cannot slip in a key of its own.
- **Change role** of a member.
- **Remove** someone. The vault gets a new key in the same step, so they can open nothing written afterwards. The vault is synced first.
- **Change key** without removing anyone, for example after a lost device.
- **Check** a member whose fingerprint this phone has not compared yet.
- On a vault someone shared with you, **Members** shows who is in it and as what.

## [0.5.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.5.0) - 2026-11-28 (pre-release)

**New in 0.5.0:** vaults, as in the PC's Vaults window. Installs over 0.4.0 and keeps your account. Still an early version; sharing, the change log, password change and recovery, import and export follow on the way to 1.0.

**Vaults** (menu → Vaults)
- Every vault of the account, with where it lives: on this phone, on the server, shared with you (and as what), or deleted on another device.
- **New vault**: on the phone at once, and on your server at the next Sync.
- **Rename** a vault you own. The new name reaches the server and the other members at the next Sync.
- **Delete** a vault, confirmed with your master password. On a server it is deleted there first, so it disappears from your other devices too, and for every member if it is shared. If the server cannot be reached, nothing is deleted.
- **Leave** a vault someone shared with you: you are taken out, and the vault stays for the others.
- **Put back** a vault that was deleted on another device. It is kept on the phone, marked and not synced, until you delete it here too or put it back.

## [0.4.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.4.0) - 2026-11-26 (pre-release)

**New in 0.4.0:** the app now looks like SecretSpace on the PC. Installs over 0.3.0 and keeps your account. Still an early version.

**The desktop's look**
- The same colours as the PC in light and dark, following the phone's setting.
- The same typeface (Manrope), cards without borders, and one green button per screen for its main action.
- Each site's letter on the same pastel tile as on the PC.
- The unlock screen is the PC's "Welcome back" card, with your accounts as tiles.
- The list shows each entry as a card with its tile, username and time.
- An open entry has the PC's coloured header with "Last changed 26 Nov 2026, 22:59".
- Settings is grouped into cards: account, sync server, security, archive.

**Fixed**
- Recovery words no longer break in the middle ("bachelo/r"): two columns, 1–6 and 7–12.
- The Secret Key breaks only between its groups.
- Button labels no longer wrap ("Arch/ive").
- The "I have saved my Emergency Kit" box no longer overlaps its label.
- Dates are written as on the PC, in your time zone, instead of "2026-11-26T20:20:38Z".

## [0.3.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.3.0) - 2026-11-26 (pre-release)

**New in 0.3.0:** an account on the phone only, with no server needed. You can put it on your server later. Installs over 0.2.0 and keeps your account. Still an early version.

**An account on this phone only**
- "Create a new account" now asks where the account is kept. *On this phone only* needs just a username and master password.
- As on the PC: save the Emergency Kit (a text file with the Secret Key), write down the 12-word recovery phrase, and type three of its words back.
- The phone holds the only copy: if it is lost, broken or reset, the passwords are gone. The 12 words open the account if you forget the master password; they do not bring back a lost phone's passwords.
- *On my SecretSpace server* works as in 0.2.0.

**Settings → Sync server**
- **Connect to a server…** puts a phone-only account on your server with everything in it: the server address, its certificate file and the server's sign-up code (`sudo secretspace-setup show-token` on the server). Your PCs can then sign in to it.
- If the account is on that server already, leave the sign-up code empty.
- **Stop syncing on this phone**: the entries stay on the phone and the server keeps its copy. You can connect again later.

## [0.2.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.2.0) - 2026-11-26 (pre-release)

**New in 0.2.0:** create an account on the phone, unlock with your fingerprint, and fill in logins in other apps. Installs over 0.1.0 and keeps your account. Still an early version.

**Create an account on the phone**
- "Create a new account" on the first screen: the server address, its certificate file and the server's sign-up code (its token: `sudo secretspace-setup show-token` on the server), then a username and master password.
- As on the PC: save the Emergency Kit (a text file with the Secret Key), write down the 12-word recovery phrase, and type three of its words back.
- Nothing is written on the phone until the server has the account. A wrong sign-up code can be corrected and tried again; the Secret Key and words stay the same. Your PCs can then sign in to the account.

**Unlock with fingerprint** (Settings → Security)
- Off until you turn it on, with your master password.
- After a lock, your fingerprint, face or (Android 11 and newer) the phone's PIN opens the account again. The master password is still needed each time the app starts, as with Windows Hello on the PC.
- The password is kept only in the app's memory, sealed to a key in the phone's secure hardware. Adding a fingerprint to the phone turns this off.

**Autofill** (Settings → Security → Autofill → Turn on, then choose SecretSpace)
- Login forms in apps and browsers that use Android's autofill offer "Fill from SecretSpace".
- Nothing leaves the vault until you tap it, unlock and pick the entry. Entries whose web address is that site come first; apps are matched by name; a search finds any entry.
- New logins are not saved from other apps; add them in SecretSpace.

**Fixed**
- The app now always locks itself after a minute in the background, also after a visit to Android's autofill settings.

## [0.1.0](https://github.com/usermaneGermane/SecretSpace-Android/releases/tag/v0.1.0) - 2026-11-26 (pre-release)

The first version of SecretSpace for Android. **Early version:** it works with an account that already exists on your SecretSpace server. Fingerprint/face unlock and autofill come next.

**What it does**
- Sign in to your server with the server's certificate file, your username, master password and the Secret Key from the Emergency Kit. After that the master password alone opens the account on the phone.
- Every vault of the account, shared ones included (read only where you are a reader), with search.
- An entry: copy the username or password, the current 2FA code, the web address and notes; earlier versions, which can be put back.
- Add and edit entries, with the password generator and the strength meter; a 2FA secret typed in or scanned from the site's QR code.
- Archive, restore, delete for good, and the archive's keep-for setting; move an entry to another vault.
- Sync, merging exactly as the PC does; when both sides changed an entry it asks which to keep.

**Safety**
- Locks after a minute in the background.
- Blocks screenshots.
- Clears a copied password after 30 seconds.
- Nothing goes into Android's cloud backup.
- Only the server's own certificate is trusted.
