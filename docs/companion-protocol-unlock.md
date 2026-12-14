# CalmOS companion protocol: unlock with phone, sudo with phone, saved passwords and SSH keys

Additions to [companion-protocol.md](companion-protocol.md), kept in their own file. Both are off until the person turns them on twice: on the phone for that one computer (Settings > Computers > the computer > **Unlock this computer** / **Approve admin commands**, both off by default), and on the computer (Settings > Phone as a remote > **Unlock with phone**). Everything rides the same Noise session; older peers never see a feature they do not list.

Unlock is macOS only; sudo with phone works on macOS and Linux (sudo and polkit); saved passwords and SSH keys work on any Mac and on Linux. The phone never sees the computer's password.

## Keys on the phone

All in the Android Keystore (StrongBox where the phone has one) and never leave it (`ApproveKeys.kt`):

| Alias | Kind | Use |
|---|---|---|
| `calmos_unlock` | P-256, no prompt | Signs `unlock.ask` answers while the phone is unlocked and was unlocked by hand in the last 5 minutes |
| `calmos_approve` | P-256, a strong biometric for every signature | Signs `sudo.ask` answers, and `unlock.ask` answers in Ask on phone first. New fingerprints void it: set up again |
| `calmos_ssh` | P-256, a strong biometric for every signature | The SSH key the computer's agent offers (`ssh.sign`). New fingerprints void it: add the new public key where you sign in |
| `calmos_unlock_wrap` | AES-256-GCM | Seals each computer's K at rest (`link_unlock` and `link_secrets` prefs, excluded from backup) |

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
2. The phone's Nearby beacon was heard at Close by strength (-65 dBm) in the last 10 s. So Nearby has to be on on the phone too. The Mac listens for the beacon all the time only while it is locked; once unlocked, Unlock with phone keeps nothing running.
3. The session runs over USB or the same Wi-Fi, never Tailscale, and `unlock.ping` comes back in under 50 ms.
4. `unlock.ask`. The phone refuses over Tailscale, and in quiet mode unless it is unlocked now and was unlocked by hand (`ACTION_USER_PRESENT`) in the last 5 minutes. In Ask on phone first it shows a fingerprint prompt first.
5. The phone signs `calmos-unlock-v1\n<nonce>\n<computer fingerprint>\n<t>` and answers with K. The computer checks the signature with the key from set-up (only `approve` in Ask on phone first), opens the password, wakes the display, and `calmos-keys` types it into the lock screen, then Return. The password goes to `calmos-keys` on stdin, never on a command line.
6. The screen has to unlock within 3 s. Otherwise, and on any failure above, the computer sends `unlock.result` with `ok: false` and does not try again for that lock.

Turning the switch off on the phone, or unpairing, drops K, so the sealed copy on the computer opens no more.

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

## `secrets`: saved passwords that open after a yes

The phone lists `secrets` (and `ssh`) while a strong biometric is enrolled and **Passwords and SSH keys** is on for that computer. On the computer it is Settings > Phone as a remote > **Saved passwords**, with who approves each use: the phone, Touch ID, or either (the phone when it is connected, Touch ID otherwise). Touch ID and Either work on any Mac with Touch ID; Phone works on any Mac or Linux computer, with Touch ID or without.

| t | From | Fields |
|---|---|---|
| `secret.key` | computer, request | -> `key` (the `calmos_approve` public key) |
| `secret.seal` | computer, request | `id`, `k` (32 bytes, base64) -> {} |
| `secret.ask` | computer, request | `id`, `label`, `who`, `nonce` -> `sig`, `k` |
| `secret.forget` | computer, request | `id` -> {} |

Each secret is sealed on the computer (AES-256-GCM, its own random K) and the sealed copy is kept inside safeStorage. `id` is a random `s_` + 24 hex characters, so the phone never learns a secret's name; the phone keeps K under `<computer fingerprint>|<id>`, sealed by `calmos_unlock_wrap`. With Touch ID as approver, K is kept on the computer instead, inside safeStorage, and `systemPreferences.promptTouchID` gates each use; that gate is the app's own, so Touch ID mode is only as strong as the Mac's login keychain. Either keeps K in both places.

To use one, the phone shows "Use <label>?" with who asked, and after a fingerprint signs `calmos-secret-v1\n<nonce>\n<computer fingerprint>\n<id>` and answers with K. The computer checks the signature against the key from set-up before opening anything. Turning the switch off on the phone, or unpairing, drops every K that computer gave; turning Saved passwords off on the computer forgets every secret in both places.

`calmos` (apps/desktop/native/calmos-cli, shipped in the app's Resources/native) talks to the computer over `~/Library/Application Support/CalmOS/calmos-secret.sock` (Linux: `/run/user/<uid>/calmos-secret.sock`, mode 600), one JSON line each way:

| Request | Approval | Answer |
|---|---|---|
| `{"op":"get","name","who"}` | yes | `{"ok":true,"value"}` |
| `{"op":"set","name","value"}` | no | `{"ok":true}` |
| `{"op":"rm","name"}` | no | `{"ok":true}` |
| `{"op":"ls"}` | no | `{"ok":true,"names":[...]}` |

Failures are `{"ok":false,"error"}`. Any process of the same user can reach the socket; only `get` hands a value out, and only after the approval. `who` comes from the caller and is shown as it says. `calmos git-credential` is a Git credential helper on top: secrets named `git:<protocol>://<host>`, holding `{"username","password"}`; `store` saves only when none is saved yet, `erase` removes it.

This does not answer macOS's own Keychain or administrator prompts (Keychain Access, System Settings, installers): those take only the login password or Touch ID, and no app can answer them.

## `ssh`: an SSH key that lives on the phone

| t | From | Fields |
|---|---|---|
| `ssh.key` | computer, request | -> `key` (the `calmos_ssh` public key) |
| `ssh.sign` | computer, request | `data` (base64, up to 8 KB), `user` -> `sig` (DER) |

The computer runs an SSH agent (draft-miller-ssh-agent) on `calmos-ssh.sock` beside the secrets socket, for `IdentityAgent` in `~/.ssh/config` or `SSH_AUTH_SOCK`. It offers one `ecdsa-sha2-nistp256` key, the phone's, and only while the phone is connected and lists `ssh`, so ssh moves on to other keys otherwise. A sign request goes to the phone as it is; the phone shows "Use your SSH key?" with the user from the userauth request, and after a fingerprint signs the data with `calmos_ssh`. The computer checks the signature, turns DER into SSH's `mpint r, mpint s`, and answers. Every other agent request gets `SSH_AGENT_FAILURE`.
