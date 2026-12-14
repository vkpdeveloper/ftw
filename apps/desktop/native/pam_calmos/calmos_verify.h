/*
 * Checks a phone's approval: an ECDSA P-256 signature over SHA-256, in DER,
 * made by a key that lives in the phone's Android Keystore. The public key
 * arrives as base64 SubjectPublicKeyInfo DER, the way Android exports it.
 *
 * macOS uses the Security framework, everything else OpenSSL's libcrypto.
 */
#ifndef CALMOS_VERIFY_H
#define CALMOS_VERIFY_H

#include <stddef.h>

/* An uncompressed P-256 point: 0x04, X, Y. */
#define CALMOS_P256_POINT_LEN 65
/* SubjectPublicKeyInfo for a P-256 key: a fixed 26-byte header, then the point. */
#define CALMOS_P256_SPKI_LEN 91

/* Decodes standard base64 (padding optional). Returns the length, or -1 when [in] is not base64 or [out] is too small. */
long calmos_b64_decode(const char *in, unsigned char *out, size_t out_cap);

/* Encodes [len] bytes as standard base64 with padding into [out]. Returns the length, or -1 when [out] is too small. */
long calmos_b64_encode(const unsigned char *in, size_t len, char *out, size_t out_cap);

/* The 65-byte point inside a P-256 SubjectPublicKeyInfo, or 0 when [spki] is anything else. */
int calmos_spki_point(const unsigned char *spki, size_t spki_len, unsigned char point[CALMOS_P256_POINT_LEN]);

/* 1 when [sig] (DER) is a valid signature by [spki_b64] over [message]; 0 otherwise, for any reason. */
int calmos_verify(const char *spki_b64, const unsigned char *message, size_t message_len, const unsigned char *sig, size_t sig_len);

#endif
