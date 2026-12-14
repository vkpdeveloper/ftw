#include "calmos_seal.h"

#include <fcntl.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "calmos_core.h"

#ifdef __APPLE__
#include <CommonCrypto/CommonCrypto.h>
#include <CoreFoundation/CoreFoundation.h>
#include <Security/Security.h>
#else
#include <openssl/core_names.h>
#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <openssl/param_build.h>
#endif

#define SECRET_LEN 32
#define KEY_LEN 32

int calmos_load_seal_key(const char *path, unsigned char key[CALMOS_SEAL_KEY_LEN]) {
    int fd = open(path, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return 0;
    struct stat st;
    int ok = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_uid == 0 && (st.st_mode & 077) == 0 &&
             st.st_size == CALMOS_SEAL_KEY_LEN && read(fd, key, CALMOS_SEAL_KEY_LEN) == CALMOS_SEAL_KEY_LEN && key[0] == 0x04;
    close(fd);
    if (!ok) calmos_wipe(key, CALMOS_SEAL_KEY_LEN);
    return ok;
}

#ifdef __APPLE__

static SecKeyRef ec_key(const unsigned char *data, size_t len, CFStringRef key_class) {
    CFDataRef bytes = CFDataCreate(NULL, data, (CFIndex)len);
    int bits = 256;
    CFNumberRef size = CFNumberCreate(NULL, kCFNumberIntType, &bits);
    const void *keys[] = {kSecAttrKeyType, kSecAttrKeyClass, kSecAttrKeySizeInBits};
    const void *values[] = {kSecAttrKeyTypeECSECPrimeRandom, key_class, size};
    CFDictionaryRef attrs = (bytes && size) ? CFDictionaryCreate(NULL, keys, values, 3, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks) : NULL;
    SecKeyRef key = attrs ? SecKeyCreateWithData(bytes, attrs, NULL) : NULL;
    if (attrs) CFRelease(attrs);
    if (size) CFRelease(size);
    if (bytes) CFRelease(bytes);
    return key;
}

/* The x coordinate of ECDH between the private [key] and [point]. */
static int ecdh(const unsigned char key[CALMOS_SEAL_KEY_LEN], const unsigned char point[CALMOS_SEAL_POINT_LEN], unsigned char out[SECRET_LEN]) {
    SecKeyRef priv = ec_key(key, CALMOS_SEAL_KEY_LEN, kSecAttrKeyClassPrivate);
    SecKeyRef pub = ec_key(point, CALMOS_SEAL_POINT_LEN, kSecAttrKeyClassPublic);
    CFDictionaryRef params = CFDictionaryCreate(NULL, NULL, NULL, 0, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    CFDataRef secret = (priv && pub && params) ? SecKeyCopyKeyExchangeResult(priv, kSecKeyAlgorithmECDHKeyExchangeStandard, pub, params, NULL) : NULL;
    int ok = secret && CFDataGetLength(secret) == SECRET_LEN;
    if (ok) memcpy(out, CFDataGetBytePtr(secret), SECRET_LEN);
    if (secret) CFRelease(secret);
    if (params) CFRelease(params);
    if (pub) CFRelease(pub);
    if (priv) CFRelease(priv);
    return ok;
}

static void sha256_parts(const char *label, const unsigned char *z, const unsigned char *point, unsigned char out[KEY_LEN]) {
    CC_SHA256_CTX ctx;
    CC_SHA256_Init(&ctx);
    CC_SHA256_Update(&ctx, label, (CC_LONG)strlen(label) + 1); /* the label's NUL is the 0x00 */
    CC_SHA256_Update(&ctx, z, SECRET_LEN);
    CC_SHA256_Update(&ctx, point, CALMOS_SEAL_POINT_LEN);
    CC_SHA256_Final(out, &ctx);
}

static void hmac(const unsigned char key[KEY_LEN], const unsigned char *data, size_t len, unsigned char out[CALMOS_SEAL_MAC_LEN]) {
    CCHmac(kCCHmacAlgSHA256, key, KEY_LEN, data, len, out);
}

static long aes_decrypt(const unsigned char key[KEY_LEN], const unsigned char *iv, const unsigned char *in, size_t len, unsigned char *out, size_t cap) {
    size_t moved = 0;
    if (CCCrypt(kCCDecrypt, kCCAlgorithmAES, kCCOptionPKCS7Padding, key, KEY_LEN, iv, in, len, out, cap, &moved) != kCCSuccess) return -1;
    return (long)moved;
}

#else

static EVP_PKEY *ec_key(const unsigned char *point, const unsigned char *scalar) {
    OSSL_PARAM_BLD *bld = OSSL_PARAM_BLD_new();
    BIGNUM *d = scalar ? BN_bin2bn(scalar, 32, NULL) : NULL;
    OSSL_PARAM *params = NULL;
    EVP_PKEY *key = NULL;
    EVP_PKEY_CTX *ctx = EVP_PKEY_CTX_new_from_name(NULL, "EC", NULL);
    if (bld && ctx && (!scalar || d) && OSSL_PARAM_BLD_push_utf8_string(bld, OSSL_PKEY_PARAM_GROUP_NAME, "prime256v1", 0) &&
        OSSL_PARAM_BLD_push_octet_string(bld, OSSL_PKEY_PARAM_PUB_KEY, point, CALMOS_SEAL_POINT_LEN) &&
        (!d || OSSL_PARAM_BLD_push_BN(bld, OSSL_PKEY_PARAM_PRIV_KEY, d)) && (params = OSSL_PARAM_BLD_to_param(bld)) != NULL &&
        EVP_PKEY_fromdata_init(ctx) > 0) {
        if (EVP_PKEY_fromdata(ctx, &key, d ? EVP_PKEY_KEYPAIR : EVP_PKEY_PUBLIC_KEY, params) <= 0) key = NULL;
    }
    OSSL_PARAM_free(params);
    EVP_PKEY_CTX_free(ctx);
    BN_clear_free(d);
    OSSL_PARAM_BLD_free(bld);
    return key;
}

static int ecdh(const unsigned char key[CALMOS_SEAL_KEY_LEN], const unsigned char point[CALMOS_SEAL_POINT_LEN], unsigned char out[SECRET_LEN]) {
    EVP_PKEY *priv = ec_key(key, key + CALMOS_SEAL_POINT_LEN);
    EVP_PKEY *pub = ec_key(point, NULL);
    EVP_PKEY_CTX *ctx = priv ? EVP_PKEY_CTX_new(priv, NULL) : NULL;
    size_t len = SECRET_LEN;
    int ok = ctx && pub && EVP_PKEY_derive_init(ctx) > 0 && EVP_PKEY_derive_set_peer(ctx, pub) > 0 && EVP_PKEY_derive(ctx, out, &len) > 0 && len == SECRET_LEN;
    EVP_PKEY_CTX_free(ctx);
    EVP_PKEY_free(pub);
    EVP_PKEY_free(priv);
    return ok;
}

static void sha256_parts(const char *label, const unsigned char *z, const unsigned char *point, unsigned char out[KEY_LEN]) {
    EVP_MD_CTX *ctx = EVP_MD_CTX_new();
    unsigned int n = KEY_LEN;
    EVP_DigestInit_ex(ctx, EVP_sha256(), NULL);
    EVP_DigestUpdate(ctx, label, strlen(label) + 1);
    EVP_DigestUpdate(ctx, z, SECRET_LEN);
    EVP_DigestUpdate(ctx, point, CALMOS_SEAL_POINT_LEN);
    EVP_DigestFinal_ex(ctx, out, &n);
    EVP_MD_CTX_free(ctx);
}

static void hmac(const unsigned char key[KEY_LEN], const unsigned char *data, size_t len, unsigned char out[CALMOS_SEAL_MAC_LEN]) {
    unsigned int n = CALMOS_SEAL_MAC_LEN;
    HMAC(EVP_sha256(), key, KEY_LEN, data, len, out, &n);
}

static long aes_decrypt(const unsigned char key[KEY_LEN], const unsigned char *iv, const unsigned char *in, size_t len, unsigned char *out, size_t cap) {
    if (cap < len) return -1;
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    int n1 = 0, n2 = 0;
    int ok = ctx && EVP_DecryptInit_ex(ctx, EVP_aes_256_cbc(), NULL, key, iv) == 1 && EVP_DecryptUpdate(ctx, out, &n1, in, (int)len) == 1 &&
             EVP_DecryptFinal_ex(ctx, out + n1, &n2) == 1;
    EVP_CIPHER_CTX_free(ctx);
    return ok ? (long)(n1 + n2) : -1;
}

#endif

int calmos_open_password(const unsigned char key[CALMOS_SEAL_KEY_LEN], const char *aad, const unsigned char *sealed, size_t sealed_len, char *password, size_t cap) {
    const size_t fixed = CALMOS_SEAL_POINT_LEN + CALMOS_SEAL_IV_LEN + CALMOS_SEAL_MAC_LEN;
    if (cap > 0) password[0] = '\0';
    if (sealed_len < fixed + 16 || sealed_len > CALMOS_MAX_SEALED || (sealed_len - fixed) % 16 != 0 || sealed[0] != 0x04) return 0;
    const unsigned char *point = sealed;
    const unsigned char *iv = sealed + CALMOS_SEAL_POINT_LEN;
    const unsigned char *ct = iv + CALMOS_SEAL_IV_LEN;
    size_t ct_len = sealed_len - fixed;
    const unsigned char *tag = ct + ct_len;

    unsigned char z[SECRET_LEN], k_enc[KEY_LEN], k_mac[KEY_LEN], mac[CALMOS_SEAL_MAC_LEN];
    unsigned char plain[CALMOS_MAX_PASSWORD + 16];
    unsigned char data[4 + CALMOS_MAX_FIELD + CALMOS_MAX_SEALED];
    int ok = 0;
    size_t aad_len = strlen(aad);
    if (aad_len > CALMOS_MAX_FIELD || !ecdh(key, point, z)) goto done;
    sha256_parts(CALMOS_SEAL_CONTEXT " enc", z, point, k_enc);
    sha256_parts(CALMOS_SEAL_CONTEXT " mac", z, point, k_mac);

    data[0] = (unsigned char)(aad_len >> 24);
    data[1] = (unsigned char)(aad_len >> 16);
    data[2] = (unsigned char)(aad_len >> 8);
    data[3] = (unsigned char)aad_len;
    memcpy(data + 4, aad, aad_len);
    memcpy(data + 4 + aad_len, sealed, sealed_len - CALMOS_SEAL_MAC_LEN);
    hmac(k_mac, data, 4 + aad_len + sealed_len - CALMOS_SEAL_MAC_LEN, mac);
    unsigned char diff = 0;
    for (size_t i = 0; i < CALMOS_SEAL_MAC_LEN; i++) diff |= (unsigned char)(mac[i] ^ tag[i]);
    if (diff != 0) goto done;

    long n = aes_decrypt(k_enc, iv, ct, ct_len, plain, sizeof(plain));
    if (n <= 0 || n > CALMOS_MAX_PASSWORD || (size_t)n >= cap || memchr(plain, 0, (size_t)n) != NULL) goto done;
    memcpy(password, plain, (size_t)n);
    password[n] = '\0';
    ok = 1;
done:
    calmos_wipe(z, sizeof(z));
    calmos_wipe(k_enc, sizeof(k_enc));
    calmos_wipe(k_mac, sizeof(k_mac));
    calmos_wipe(plain, sizeof(plain));
    calmos_wipe(data, sizeof(data));
    if (!ok && cap > 0) calmos_wipe(password, cap);
    return ok;
}
