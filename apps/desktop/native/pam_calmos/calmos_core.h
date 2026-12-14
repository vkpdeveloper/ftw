/*
 * The parts of pam_calmos that touch no PAM and no socket, so they can be
 * tested on their own: the settings file, the line sent to the CalmOS app,
 * its reply, and the exact bytes the phone signs.
 *
 * Wire (one line each way, over the CalmOS app's Unix socket):
 *   module -> app:  CALMOS1 <kind> <nonce> <user> <host> <command>\n
 *                   every field after <kind> is base64; <kind> is "sudo"
 *   app -> module:  OK <signature base64>\n   or   NO <words>\n
 *
 * What the phone signs (UTF-8, fields joined by \n, no trailing newline):
 *   calmos-sudo-v1, the nonce as base64, user, host, command
 * The app is only a courier: the module builds these bytes itself and checks
 * the signature against keys pinned in a root-owned file.
 *
 * The CalmOSAuth plugin (calmos_auth.c) uses the same line with <kind> "auth"
 * and <command> "<right>\n<client>", for one of macOS's own administrator
 * prompts. The app answers with the login password too:
 *   app -> plugin:  OK <signature base64> <password base64>\n   or   NO <words>\n
 * and the phone signs
 *   calmos-auth-v1, the nonce as base64, user, host, right, client
 */
#ifndef CALMOS_CORE_H
#define CALMOS_CORE_H

#include <stddef.h>

#define CALMOS_MAX_KEYS 4
#define CALMOS_KEY_B64_MAX 160
#define CALMOS_DEFAULT_TIMEOUT_S 20
#define CALMOS_MAX_FIELD 1024
#define CALMOS_NONCE_LEN 32
#define CALMOS_SUDO_CONTEXT "calmos-sudo-v1"
#define CALMOS_AUTH_CONTEXT "calmos-auth-v1"
/* The longest login password the plugin takes from the app. */
#define CALMOS_MAX_PASSWORD 1024

struct calmos_conf {
    char keys[CALMOS_MAX_KEYS][CALMOS_KEY_B64_MAX];
    int nkeys;
    /* Seconds to wait for the phone, 1 to 60. */
    int timeout_s;
    /* Ask the phone for sessions that came in over SSH too. Off unless the file says "remote yes". */
    int allow_remote;
};

/*
 * Reads the settings file's text:
 *   key <base64 SubjectPublicKeyInfo>   (one per phone, up to CALMOS_MAX_KEYS)
 *   timeout <seconds>
 *   remote yes|no
 * Blank lines and lines starting with # are skipped; unknown lines are ignored.
 * Returns the number of keys read.
 */
int calmos_conf_parse(const char *text, struct calmos_conf *conf);

/*
 * Copies [in] into [out] with every control character as '?', cut to fit
 * [cap] - 1 bytes on a UTF-8 boundary. Returns the length written.
 */
size_t calmos_clean(const char *in, char *out, size_t cap);

/* The bytes the phone signs for a sudo approval. Returns the length, or -1 when [out] is too small. */
long calmos_sudo_payload(const char *nonce_b64, const char *user, const char *host, const char *command, char *out, size_t cap);

/* The bytes the phone signs for one of macOS's administrator prompts. Returns the length, or -1 when [out] is too small. */
long calmos_auth_payload(const char *nonce_b64, const char *user, const char *host, const char *right, const char *client, char *out, size_t cap);

/* The request line for [kind], newline included. Returns the length, or -1 when [out] is too small. */
long calmos_request_line(const char *kind, const char *nonce_b64, const char *user, const char *host, const char *command, char *out, size_t cap);

/* The signature from an "OK <base64>" reply into [sig]. Returns its length, or -1 for "NO", junk or a signature that does not fit. */
long calmos_parse_reply(const char *line, unsigned char *sig, size_t cap);

/*
 * An "OK <signature> <password>" reply to an "auth" request: the signature
 * into [sig], returning its length, and the password into [password] with a
 * NUL after it. -1 for "NO", junk, a missing or empty password, a password
 * holding a NUL, or anything that does not fit.
 */
long calmos_parse_auth_reply(const char *line, unsigned char *sig, size_t sig_cap, char *password, size_t password_cap);

/* Overwrites [len] bytes at [p] with zeros in a way the compiler keeps. */
void calmos_wipe(void *p, size_t len);

#endif
