/*
 * calmos-auth-key (macOS): makes the CalmOSAuth plugin's own P-256 key when
 * the plugin is installed. `calmos-auth-key <path>` writes the private key
 * to <path> (mode 0600; install-mac-auth.sh runs it as root, so only root
 * can read it) and prints the public key as base64 SubjectPublicKeyInfo.
 * The CalmOS app seals the login password to that public key
 * (calmos_seal.h), so only the plugin can open it.
 *
 * Exit codes: 0 written, 1 bad arguments or the file exists, 2 no key.
 */
#include <CoreFoundation/CoreFoundation.h>
#include <Security/Security.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "calmos_core.h"
#include "calmos_verify.h"

#define KEY_LEN 97

static const unsigned char SPKI_P256_HEADER[26] = {
    0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
    0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
};

int main(int argc, char **argv) {
    if (argc != 2) {
        fprintf(stderr, "usage: calmos-auth-key <private key path>\n");
        return 1;
    }
    int bits = 256;
    CFNumberRef size = CFNumberCreate(NULL, kCFNumberIntType, &bits);
    const void *keys[] = {kSecAttrKeyType, kSecAttrKeySizeInBits, kSecAttrIsPermanent};
    const void *values[] = {kSecAttrKeyTypeECSECPrimeRandom, size, kCFBooleanFalse};
    CFDictionaryRef attrs = CFDictionaryCreate(NULL, keys, values, 3, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    SecKeyRef key = attrs ? SecKeyCreateRandomKey(attrs, NULL) : NULL;
    CFDataRef data = key ? SecKeyCopyExternalRepresentation(key, NULL) : NULL;
    int status = 2;
    unsigned char raw[KEY_LEN];
    if (data && CFDataGetLength(data) == KEY_LEN) {
        memcpy(raw, CFDataGetBytePtr(data), KEY_LEN);
        umask(077);
        int fd = open(argv[1], O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
        if (fd < 0) {
            fprintf(stderr, "calmos-auth-key: %s: %s\n", argv[1], strerror(errno));
            status = 1;
        } else {
            int ok = write(fd, raw, KEY_LEN) == KEY_LEN && fsync(fd) == 0;
            close(fd);
            if (ok) {
                unsigned char spki[sizeof(SPKI_P256_HEADER) + CALMOS_P256_POINT_LEN];
                memcpy(spki, SPKI_P256_HEADER, sizeof(SPKI_P256_HEADER));
                memcpy(spki + sizeof(SPKI_P256_HEADER), raw, CALMOS_P256_POINT_LEN);
                char b64[160];
                if (calmos_b64_encode(spki, sizeof(spki), b64, sizeof(b64)) > 0) {
                    printf("%s\n", b64);
                    status = 0;
                }
            }
            if (status != 0) unlink(argv[1]);
        }
    }
    calmos_wipe(raw, sizeof(raw));
    if (data) CFRelease(data);
    if (key) CFRelease(key);
    if (attrs) CFRelease(attrs);
    if (size) CFRelease(size);
    return status;
}
