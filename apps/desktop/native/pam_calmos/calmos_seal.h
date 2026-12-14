/*
 * The login password travels from the CalmOS app to the CalmOSAuth plugin
 * sealed to a P-256 key that only root can read (/etc/calmos/auth.key,
 * made by calmos-auth-key when the plugin is installed). Any process running
 * as the user can talk to the app's socket, so the app never hands the
 * password out in the clear: whoever asks gets bytes only the plugin, as
 * root, can open.
 *
 * calmos-seal-v1, for recipient point R, associated data A (the request's
 * nonce as base64) and password P:
 *   E, e      a fresh P-256 key pair; E is its uncompressed point (65 bytes)
 *   Z         the x coordinate of ECDH(e, R) (32 bytes)
 *   k_enc     SHA-256("calmos-seal-v1 enc" 0x00 Z E)
 *   k_mac     SHA-256("calmos-seal-v1 mac" 0x00 Z E)
 *   C         AES-256-CBC with PKCS#7 padding of P, key k_enc, random IV (16)
 *   T         HMAC-SHA-256(k_mac, len(A) as 4 bytes big-endian, A, E, IV, C)
 *   sealed    E IV C T
 * The app's side is sealForPlugin in apps/desktop/src/main/unlockcore.ts.
 *
 * macOS uses the Security framework and CommonCrypto, everything else
 * OpenSSL (only the tests build it there).
 */
#ifndef CALMOS_SEAL_H
#define CALMOS_SEAL_H

#include <stddef.h>

#define CALMOS_SEAL_CONTEXT "calmos-seal-v1"
/* A P-256 private key as macOS exports it: 0x04, X, Y, then the scalar D. */
#define CALMOS_SEAL_KEY_LEN 97

/*
 * Reads the root-only key at [path] into [key]: a regular file, owned by
 * root, readable by nobody else, exactly CALMOS_SEAL_KEY_LEN bytes.
 * 1 when it is all that, 0 otherwise.
 */
int calmos_load_seal_key(const char *path, unsigned char key[CALMOS_SEAL_KEY_LEN]);

/*
 * Opens [sealed] with [key] and associated data [aad], into [password] with a
 * NUL after it. 1 on success; 0 when the bytes were changed or sealed to
 * another key or for another request, or the password is empty, longer than
 * CALMOS_MAX_PASSWORD, holds a NUL, or does not fit [cap]. [password] is
 * wiped on failure.
 */
int calmos_open_password(const unsigned char key[CALMOS_SEAL_KEY_LEN], const char *aad, const unsigned char *sealed, size_t sealed_len, char *password, size_t cap);

#endif
