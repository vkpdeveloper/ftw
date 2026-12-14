#include "calmos_verify.h"

#include <string.h>

#ifdef __APPLE__
#include <CoreFoundation/CoreFoundation.h>
#include <Security/Security.h>
#else
#include <openssl/evp.h>
#include <openssl/x509.h>
#endif

static const unsigned char SPKI_P256_HEADER[26] = {
    0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
    0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
};

static int b64_value(int c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '+') return 62;
    if (c == '/') return 63;
    return -1;
}

long calmos_b64_decode(const char *in, unsigned char *out, size_t out_cap) {
    size_t n = 0;
    unsigned int acc = 0;
    int bits = 0;
    int padding = 0;
    for (const char *p = in; *p; p++) {
        if (*p == '=') {
            padding++;
            continue;
        }
        if (padding) return -1; /* data after padding */
        int v = b64_value((unsigned char)*p);
        if (v < 0) return -1;
        acc = (acc << 6) | (unsigned int)v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (n >= out_cap) return -1;
            out[n++] = (unsigned char)((acc >> bits) & 0xff);
        }
    }
    if (padding > 2) return -1;
    return (long)n;
}

long calmos_b64_encode(const unsigned char *in, size_t len, char *out, size_t out_cap) {
    static const char table[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    size_t need = ((len + 2) / 3) * 4;
    if (need + 1 > out_cap) return -1;
    size_t o = 0;
    for (size_t i = 0; i < len; i += 3) {
        unsigned int v = (unsigned int)in[i] << 16;
        if (i + 1 < len) v |= (unsigned int)in[i + 1] << 8;
        if (i + 2 < len) v |= in[i + 2];
        out[o++] = table[(v >> 18) & 63];
        out[o++] = table[(v >> 12) & 63];
        out[o++] = i + 1 < len ? table[(v >> 6) & 63] : '=';
        out[o++] = i + 2 < len ? table[v & 63] : '=';
    }
    out[o] = '\0';
    return (long)o;
}

int calmos_spki_point(const unsigned char *spki, size_t spki_len, unsigned char point[CALMOS_P256_POINT_LEN]) {
    if (spki_len != CALMOS_P256_SPKI_LEN) return 0;
    if (memcmp(spki, SPKI_P256_HEADER, sizeof(SPKI_P256_HEADER)) != 0) return 0;
    if (spki[sizeof(SPKI_P256_HEADER)] != 0x04) return 0;
    memcpy(point, spki + sizeof(SPKI_P256_HEADER), CALMOS_P256_POINT_LEN);
    return 1;
}

#ifdef __APPLE__

int calmos_verify(const char *spki_b64, const unsigned char *message, size_t message_len, const unsigned char *sig, size_t sig_len) {
    unsigned char spki[128];
    unsigned char point[CALMOS_P256_POINT_LEN];
    long spki_len = calmos_b64_decode(spki_b64, spki, sizeof(spki));
    if (spki_len < 0 || !calmos_spki_point(spki, (size_t)spki_len, point)) return 0;

    int ok = 0;
    CFDataRef key_data = CFDataCreate(NULL, point, sizeof(point));
    CFDataRef msg = CFDataCreate(NULL, message, (CFIndex)message_len);
    CFDataRef signature = CFDataCreate(NULL, sig, (CFIndex)sig_len);
    int bits = 256;
    CFNumberRef size = CFNumberCreate(NULL, kCFNumberIntType, &bits);
    const void *keys[] = {kSecAttrKeyType, kSecAttrKeyClass, kSecAttrKeySizeInBits};
    const void *values[] = {kSecAttrKeyTypeECSECPrimeRandom, kSecAttrKeyClassPublic, size};
    CFDictionaryRef attrs = CFDictionaryCreate(NULL, keys, values, 3, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    SecKeyRef key = (key_data && attrs) ? SecKeyCreateWithData(key_data, attrs, NULL) : NULL;
    if (key && msg && signature) {
        ok = SecKeyVerifySignature(key, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, msg, signature, NULL) ? 1 : 0;
    }
    if (key) CFRelease(key);
    if (attrs) CFRelease(attrs);
    if (size) CFRelease(size);
    if (signature) CFRelease(signature);
    if (msg) CFRelease(msg);
    if (key_data) CFRelease(key_data);
    return ok;
}

#else

int calmos_verify(const char *spki_b64, const unsigned char *message, size_t message_len, const unsigned char *sig, size_t sig_len) {
    unsigned char spki[128];
    unsigned char point[CALMOS_P256_POINT_LEN];
    long spki_len = calmos_b64_decode(spki_b64, spki, sizeof(spki));
    /* Only a P-256 key counts, whatever else d2i_PUBKEY could read. */
    if (spki_len < 0 || !calmos_spki_point(spki, (size_t)spki_len, point)) return 0;

    const unsigned char *p = spki;
    EVP_PKEY *key = d2i_PUBKEY(NULL, &p, spki_len);
    if (!key) return 0;
    int ok = 0;
    EVP_MD_CTX *ctx = EVP_MD_CTX_new();
    if (ctx && EVP_DigestVerifyInit(ctx, NULL, EVP_sha256(), NULL, key) == 1) {
        ok = EVP_DigestVerify(ctx, sig, sig_len, message, message_len) == 1;
    }
    EVP_MD_CTX_free(ctx);
    EVP_PKEY_free(key);
    return ok;
}

#endif
