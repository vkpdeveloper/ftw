# CalmOS companion protocol: unlock with phone and sudo with phone

Additions to [companion-protocol.md](companion-protocol.md), kept in their own file. Both are off until the person turns them on twice: on the phone for that one computer (Settings > Computers > the computer > **Unlock this computer** / **Approve admin commands**, both off by default), and on the computer (Settings > Phone as a remote > **Unlock with phone**). Everything rides the same Noise session; older peers never see a feature they do not list.

Unlock is macOS only; sudo with phone works on macOS and Linux (sudo and polkit). The phone never sees the computer's password.

## Keys on the phone

All in the Android Keystore (StrongBox where the phone has one) and never leave it (`ApproveKeys.kt`):

| Alias | Kind | Use |
|---|---|---|
| `calmos_unlock` | P-256, no prompt | Signs `unlock.ask` answers while the phone is unlocked and was unlocked by hand in the last 5 minutes |
| `calmos_approve` | P-256, a strong biometric for every signature | Signs `sudo.ask`, `unlock.auth`, `unlock.keychain` and, in Ask on phone first, `unlock.ask`. New fingerprints void it: set up again |
| `calmos_unlock_wrap` | AES-256-GCM | Seals each computer's K at rest (`link_unlock` prefs, excluded from backup) |

Public keys travel as base64 SubjectPublicKeyInfo DER. Signatures are ECDSA with SHA-256, DER, base64.

## `unlock`: the phone unlocks the computer

The phone lists `unlock` while it has a screen lock and the switch is on for that computer.

| t | From | Fields |
|---|---|---|
| `unlock.setup` | computer, request | `k` (32 bytes, base64) -> `unlockKey`, `approveKey?` |
| `unlock.ping` | computer, request | -> nothing; the computer times the round trip |
| `unlock.ask` | computer, request | `nonce` (32 bytes, base64), `t` (unix ms), `askFirst` -> `sig`, `key` (`unlock` or `approve`), `k` |
| `unlock.forget` | computer, request | -> nothing; the phone drops K |
| `unlock.result` | computer, event | `ok`, `reason?`; the phone says a failure in a notification |

Set-up: the computer checks the login password (OpenDirectory, password on stdin), seals it with AES-256-GCM under a fresh random K, keeps the sealed copy encrypted again by `safeStorage` in `unlock.json`, and sends K to the phone, which keeps it sealed by `calmos_unlock_wrap`. The computer then forgets K. Neither side alone can open the password.

Unlocking, at most once per lock and 30 s apart:

1. The screen is locked and there was keyboard or mouse input in the last second.
2. The phone's Nearby beacon was heard at Close by strength (-65 dBm) in the last 10 s. So Nearby has to be on on the phone too. Unlock with phone only needs continuous beacon scanning while the screen is locked.
3. The session runs over USB or the same Wi-Fi, never Tailscale or the relay, and `unlock.ping` comes back in under 50 ms.
4. `unlock.ask`. The phone refuses over Tailscale or the relay, and in quiet mode unless it is unlocked now and was unlocked by hand (`ACTION_USER_PRESENT`) in the last 5 minutes. In Ask on phone first it shows a fingerprint prompt first.
5. The phone signs `calmos-unlock-v1\n<nonce>\n<computer fingerprint>\n<t>` and answers with K. The computer checks the signature with the key from set-up (only `approve` in Ask on phone first), opens the password, wakes the display, and `calmos-keys` types it into the lock screen, then Return. The password goes to `calmos-keys` on stdin, never on a command line.
6. The screen has to unlock within 3 s. Otherwise, and on any failure above, the computer sends `unlock.result` with `ok: false` and does not try again for that lock.

Turning the switch off on the phone, or unpairing, drops K, so the sealed copy on the computer opens no more.

## `unlock.keychain` for the Mac login keychain

This uses the existing **Unlock this computer** permission and the password already stored by **Unlock this Mac with my phone**. The phone lists `loginKeychain` when it can request a strong biometric and this computer has permission. The Mac needs both `unlock` and `loginKeychain`.

While CalmOS is running, `calmos-keychain watch` observes the current user's file-based login keychain through Security.framework. It reports the initial state and changes with one byte, `L` or `U`. A lock can trigger one request while the Mac session is active and unlocked, including when the phone reconnects over USB or the same Wi-Fi. The request is for the keychain as a whole. It does not identify a requesting app.

The Mac sends `unlock.keychain` with a fresh 32-byte base64 `nonce`. The phone always asks for a fingerprint, even in quiet mode. It signs `calmos-keychain-v1\n<nonce>\n<computer fingerprint>` with `calmos_approve` and returns `sig` and `k`. The Mac checks the signature, session and current lock before opening the password. Denial or timeout leaves the normal password prompt available. A new lock needs a new approval.

CalmOS removes the outer `safeStorage` encryption in memory at startup, while it can access the keychain. The password remains encrypted under K until approval. The Mac passes the password on stdin to `calmos-keychain unlock`, which calls `SecKeychainUnlock` and verifies the resulting status. If CalmOS starts with the keychain already locked, or the keychain password differs from the Mac login password, macOS may still need the password. An app already waiting on a sheet may need to retry. App-specific item access, including **Always Allow**, stays under macOS control.

### Check a phone approval without locking the keychain

With the login keychain open, start CalmOS with `--check-login-keychain`. The first local connection to the configured phone requests the usual fingerprint approval. The Mac checks the signature and key length, clears the decoded key and stops before decrypting the password or calling the unlock helper. This checks the phone approval path only. A real keychain lock ends check mode.

Help > Copy diagnostics includes the last login keychain result. The features list alone does not confirm the phone still has K for this Mac. If the phone reports a missing key, leave **Unlock this computer** enabled on the phone and set up **Unlock this Mac with my phone** again on the Mac. Setup creates a fresh K. Disabling the phone permission or unpairing deletes it.

## `sudo`: the phone approves sudo

The phone lists `sudo` while a strong biometric is enrolled and the switch is on for that computer.

| t | From | Fields |
|---|---|---|
| `sudo.key` | computer, request | -> `key` (the `calmos_approve` public key) |
| `sudo.ask` | computer, request | `nonce`, `user`, `host`, `command` (each up to 1024 bytes) -> `sig` |

`pam_calmos` (apps/desktop/native/pam_calmos) is a PAM module. Set-up on the computer runs `install-mac.sh` behind macOS's administrator prompt: the module goes to `/usr/local/lib/pam/pam_calmos.so.2`, the phone's key to `/etc/calmos/pam_calmos.conf` (root-owned; the module ignores it otherwise), and one line `auth sufficient pam_calmos.so` to `/etc/pam.d/sudo_local`. `uninstall-mac.sh` takes back exactly that.

On Linux, set-up runs `install-linux.sh` through `pkexec`: the module goes to `/usr/local/lib/security/pam_calmos.so`, the key to the same conf, and one line `auth sufficient /usr/local/lib/security/pam_calmos.so   # calmos` before the first auth line of `/etc/pam.d/sudo` and `/etc/pam.d/polkit-1` (and of any extra service named, such as `gdm-password`). Outside sudo the command the phone shows starts with the PAM service, as `[polkit-1] ...`. `uninstall-linux.sh` removes every such line under `/etc/pam.d`. A lock screen approved this way never sees the password, so a login keyring that opens with it (GNOME Keyring, KWallet) stays locked and asks on its own.

When sudo asks, the module:

1. Gives up straight away (PAM_IGNORE, so the password prompt follows) over SSH, unless the conf says `remote yes`.
2. Connects to `~/Library/Application Support/CalmOS/calmos-pam.sock` (Linux: `/run/user/<uid>/calmos-pam.sock`), which must be a socket owned by the user, served by a process of that user.
3. Sends `CALMOS1 sudo <nonce> <user> <host> <command>\n`, the last three base64, with a fresh 32-byte nonce and the full command line, control characters replaced.
4. Waits up to 20 s for `OK <sig>\n` or `NO <why>\n`.
5. Checks the signature over `calmos-sudo-v1\n<nonce>\n<user>\n<host>\n<command>` against the pinned key itself, so the app is only a courier. Only a good signature returns PAM_SUCCESS; anything else is PAM_IGNORE and sudo asks for the password as before.

The phone shows "Run as admin on <computer>?" with the user, host and full command in a heads-up notification; Approve opens the fingerprint prompt, and Deny, swiping it away or 20 s passing is a no. There is no "remember".

## `unlock.auth`: the phone answers macOS's own administrator prompts

macOS only, and only with Unlock with phone set up, since that is where the sealed password and K live. Off until turned on in Settings > Phone as a remote > **Admin prompts with my phone**. It rides the `unlock` feature and the phone's **Unlock this computer** switch; no new feature is listed.

| t | From | Fields |
|---|---|---|
| `unlock.auth` | computer, request | `nonce`, `user`, `host`, `right`, `client` -> `sig` (by `calmos_approve`), `k` |

What it covers: prompts that go through `authd` and the authorization database, such as "System Settings is trying to modify system settings" (Sharing, Network, Security, Date & Time, Energy, Printers, Software Update, Startup Disk, Time Machine), `system.services.systemconfiguration.network`, `system.privilege.admin` and `system.install.software`. Users & Groups (`system.preferences.accounts`) is left alone, since it can need the typed password for secure tokens.

The admin plugin does not handle keychain access. Login keychain unlock uses the separate `unlock.keychain` request above.

Set-up runs `install-mac-auth.sh` behind macOS's administrator prompt:

1. `CalmOSAuth.bundle` (native/pam_calmos/calmos_auth.c) goes to `/Library/Security/SecurityAgentPlugins`, root-owned, and the phone's `calmos_approve` key to `/etc/calmos/auth.conf` (root-owned; the plugin ignores it otherwise).
   `calmos-auth-key` then makes a fresh P-256 key pair for the plugin: the private half to `/etc/calmos/auth.key` (root, 0600, 97 bytes `04‖X‖Y‖D`; the plugin ignores it otherwise), the public half as base64 SPKI to `/etc/calmos/auth.pub` (root, 0644). The app reads `auth.pub` only when `/etc/calmos` and the file are root-owned and not writable by anyone else.
2. A self-test right, `com.vkpdeveloper.calmos.selftest`, proves `authd` loads the plugin. If it does not, nothing else changes.
3. For each right R: R as it was is backed up under `/Library/Application Support/CalmOS/auth/backup`, copied to `com.vkpdeveloper.calmos.orig.R`, and R's own user rule (same group, timeout and sharing) is copied to `com.vkpdeveloper.calmos.phone.R` with the mechanisms `CalmOSAuth:approve,privileged` then `builtin:authenticate,privileged` and one try.
4. R becomes a rule-of-rules, any one of: `is-root` (when R allowed root), `entitled` (when R listed it), the phone rule, the copy of R. R keeps its `version`, so a macOS update that ships a newer R replaces the wrapper and the normal prompt comes back.

When an app asks for R, `authd` tries the phone rule first. The plugin takes the user signed in at the screen (`suggested-user`, set only when that user is in R's group), connects to that user's `calmos-pam.sock` as sudo does, and sends `CALMOS1 auth <nonce> <user> <host> <right\nclient>`. The computer shows a notification and asks the phone, which shows "<app> wants to change system settings on <computer>" with the right; Approve opens the fingerprint prompt. The phone signs `calmos-auth-v1\n<nonce>\n<user>\n<host>\n<right>\n<client>` and answers with K. The computer opens the sealed password, seals it again to `auth.pub` and answers `OK <sig> <sealed base64>\n`, so the plain password never crosses the socket and no other process of the same user that asks the socket can read it. The plugin checks the signature against the pinned key, opens the password with `auth.key`, puts the user name and password in the authorization context, and Apple's `builtin:authenticate` checks them against the directory exactly as if typed; `authd` then checks the group.

Sealing to the plugin (`calmos-seal-v1`, native/pam_calmos/calmos_seal.c and `sealForPlugin` in unlockcore.ts): a fresh P-256 key pair (E, e) per answer, Z the x coordinate of the ECDH of e with the plugin's key, `k_enc = SHA-256("calmos-seal-v1 enc\0" ‖ Z ‖ E)`, `k_mac = SHA-256("calmos-seal-v1 mac\0" ‖ Z ‖ E)`, C = AES-256-CBC (PKCS#7, random 16-byte IV) of the password, T = HMAC-SHA-256 under `k_mac` of `u32be(len A) ‖ A ‖ E ‖ IV ‖ C` with A the request's nonce. The sealed bytes are `E ‖ IV ‖ C ‖ T`. The plugin checks T in constant time before it decrypts, so an answer made for another request does not open.

Who asks: the right shown on the phone is the one `authd` is evaluating. The app name ("<app> wants to…") comes from the caller's own environment, so a local app can make it read as another app; it cannot change the right.

If Unlock with phone is turned off, or moved to another phone, after admin prompts were set up, the switch shows as on but stale with a line saying admin prompts ask for the password; the phone rule just falls through. Turning the switch off and on again sets it up for the current phone.

Any failure (no app, phone not connected, no answer in 20 s, Deny, a bad signature, a password that changed) is a Deny from the phone rule, and `authd` moves on to the copy of R, which shows the normal password prompt. The plugin never returns the results that would stop the whole right.

`uninstall-mac-auth.sh` (also copied to `/Library/Application Support/CalmOS/auth`, so `sudo` can run it with CalmOS gone) writes each backup back where R is still the wrapper, leaves R alone where macOS has replaced it, removes the copies, and only then removes the plugin, the conf and `auth.key`/`auth.pub`. Where R cannot be read or written back, it keeps that R's phone rule and copy and the backup, so R never points at a rule that no longer exists, and says which R to look at. Install does the same if it has to roll back.

Saved passwords and SSH keys (`secrets`, `ssh`, `secret.*`, `ssh.*`) were taken out. Phones and computers no longer list or answer them; on start, the phone drops its `link_secrets` prefs, its `calmos_ssh` key and the per-computer switch, and the computer removes `calmos-secret.sock`, `calmos-ssh.sock` and `secrets.json`.
