/*
 * Tests for calmos_core, calmos_verify and calmos_seal. With no arguments it runs the unit
 * tests; `test_core verify <spki base64> <message file> <signature file>`
 * prints OK or BAD, for test.sh to check against a key OpenSSL made.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "calmos_core.h"
#include "calmos_seal.h"
#include "calmos_verify.h"

static int failures = 0;

#define CHECK(cond)                                                    \
    do {                                                               \
        if (!(cond)) {                                                 \
            fprintf(stderr, "%s:%d: failed: %s\n", __FILE__, __LINE__, #cond); \
            failures++;                                                \
        }                                                              \
    } while (0)

/* A real P-256 SubjectPublicKeyInfo, from `openssl ec -pubout -outform DER`. */
static const char *KEY =
    "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE1sITlAFwYxhjeaE0R6q4UVZprNlyFpr/Ot2Z2MmHotA0RveaBCu4STwdSdMvFvb1Fmnfd7mPWL4fBSPJEcopzg==";

static void base64(void) {
    unsigned char out[16];
    char text[32];
    CHECK(calmos_b64_decode("aGVsbG8=", out, sizeof(out)) == 5 && memcmp(out, "hello", 5) == 0);
    CHECK(calmos_b64_decode("aGVsbG8", out, sizeof(out)) == 5);
    CHECK(calmos_b64_decode("aGV$bG8=", out, sizeof(out)) == -1);
    CHECK(calmos_b64_decode("aGVsbG8=aa", out, sizeof(out)) == -1);
    CHECK(calmos_b64_decode("aGVsbG8gd29ybGQgdGhpcyBpcyBsb25n", out, 4) == -1);
    CHECK(calmos_b64_encode((const unsigned char *)"hello", 5, text, sizeof(text)) == 8 && strcmp(text, "aGVsbG8=") == 0);
    CHECK(calmos_b64_encode((const unsigned char *)"hi", 2, text, sizeof(text)) == 4 && strcmp(text, "aGk=") == 0);
    CHECK(calmos_b64_encode((const unsigned char *)"hello", 5, text, 8) == -1);
}

static void spki(void) {
    unsigned char der[128];
    unsigned char point[CALMOS_P256_POINT_LEN];
    long len = calmos_b64_decode(KEY, der, sizeof(der));
    CHECK(len == CALMOS_P256_SPKI_LEN);
    CHECK(calmos_spki_point(der, (size_t)len, point) && point[0] == 0x04);
    der[5] ^= 1; /* another algorithm */
    CHECK(!calmos_spki_point(der, (size_t)len, point));
    CHECK(!calmos_spki_point(der, 64, point));
}

static void conf(void) {
    struct calmos_conf c;
    char text[1024];
    snprintf(text, sizeof(text), "# CalmOS\nkey %s\n\n  timeout 7\r\nremote yes\nkey not-a-key\nkey %s\nother line\n", KEY, KEY);
    CHECK(calmos_conf_parse(text, &c) == 2);
    CHECK(strcmp(c.keys[0], KEY) == 0);
    CHECK(c.timeout_s == 7);
    CHECK(c.allow_remote == 1);

    CHECK(calmos_conf_parse("timeout 999\nremote maybe\n", &c) == 0);
    CHECK(c.timeout_s == CALMOS_DEFAULT_TIMEOUT_S);
    CHECK(c.allow_remote == 0);

    snprintf(text, sizeof(text), "key %s\nkey %s\nkey %s\nkey %s\nkey %s", KEY, KEY, KEY, KEY, KEY);
    CHECK(calmos_conf_parse(text, &c) == CALMOS_MAX_KEYS);
}

static void clean(void) {
    char out[16];
    CHECK(calmos_clean("rm -rf\n/tmp\x1b[2J", out, sizeof(out)) == 15);
    CHECK(strcmp(out, "rm -rf?/tmp?[2J") == 0);
    /* "é" is two bytes; a cut never leaves half of it. */
    CHECK(calmos_clean("abcdé", out, 6) == 4);
    CHECK(strcmp(out, "abcd") == 0);
    CHECK(calmos_clean("", out, sizeof(out)) == 0);
}

static void wire(void) {
    char out[512];
    CHECK(calmos_sudo_payload("Tm9uY2U=", "vaibhav", "mac", "sudo ls", out, sizeof(out)) > 0);
    CHECK(strcmp(out, "calmos-sudo-v1\nTm9uY2U=\nvaibhav\nmac\nsudo ls") == 0);
    CHECK(calmos_sudo_payload("n", "u", "h", "c", out, 8) == -1);

    CHECK(calmos_request_line("sudo", "Tm9uY2U=", "vaibhav", "mac", "sudo ls", out, sizeof(out)) > 0);
    CHECK(strcmp(out, "CALMOS1 sudo Tm9uY2U= dmFpYmhhdg== bWFj c3VkbyBscw==\n") == 0);

    unsigned char sig[64];
    CHECK(calmos_parse_reply("OK aGVsbG8=", sig, sizeof(sig)) == 5);
    CHECK(calmos_parse_reply("OK aGVsbG8=\r", sig, sizeof(sig)) == 5);
    CHECK(calmos_parse_reply("NO phone said no", sig, sizeof(sig)) == -1);
    CHECK(calmos_parse_reply("OK ", sig, sizeof(sig)) == -1);
    CHECK(calmos_parse_reply("OK !!", sig, sizeof(sig)) == -1);
}

static void auth(void) {
    char out[512];
    CHECK(calmos_auth_payload("Tm9uY2U=", "vaibhav", "mac", "system.preferences.sharing", "/System/Applications/System Settings.app", out, sizeof(out)) > 0);
    CHECK(strcmp(out, "calmos-auth-v1\nTm9uY2U=\nvaibhav\nmac\nsystem.preferences.sharing\n/System/Applications/System Settings.app") == 0);
    CHECK(calmos_auth_payload("n", "u", "h", "r", "c", out, 8) == -1);

    unsigned char sig[64];
    unsigned char sealed[64];
    size_t sealed_len = 0;
    /* "hello" signs, "pa ss" stands in for the sealed bytes. */
    CHECK(calmos_parse_auth_reply("OK aGVsbG8= cGEgc3M=", sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len) == 5);
    CHECK(sealed_len == 5 && memcmp(sealed, "pa ss", 5) == 0);
    CHECK(calmos_parse_auth_reply("OK aGVsbG8= cGEgc3M=\r", sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len) == 5);
    /* A sudo-style reply has no password. */
    CHECK(calmos_parse_auth_reply("OK aGVsbG8=", sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len) == -1);
    CHECK(calmos_parse_auth_reply("OK aGVsbG8= ", sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len) == -1);
    CHECK(calmos_parse_auth_reply("NO not now", sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len) == -1);
    CHECK(calmos_parse_auth_reply("OK  cGEgc3M=", sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len) == -1);
    CHECK(calmos_parse_auth_reply("OK aGVsbG8= !!", sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len) == -1);
    /* Sealed bytes that do not fit. */
    CHECK(calmos_parse_auth_reply("OK aGVsbG8= cGEgc3M=", sig, sizeof(sig), sealed, 4, &sealed_len) == -1);

    char secret[] = "secret";
    calmos_wipe(secret, sizeof(secret));
    CHECK(secret[0] == 0 && secret[5] == 0);
}

static size_t from_hex(const char *hex, unsigned char *out) {
    size_t n = strlen(hex) / 2;
    for (size_t i = 0; i < n; i++) {
        unsigned int v;
        sscanf(hex + 2 * i, "%2x", &v);
        out[i] = (unsigned char)v;
    }
    return n;
}

/* A password sealed by sealForPlugin in apps/desktop/src/main/unlockcore.ts (test/unlock.test.ts holds the same one). */
#define SEAL_KEY "046bf85d5fe84598b10ca6199ec09ccd7d35dcd7195fdd1dc7737a0c67006ef251b952f25eec1deed1fca191838990466357d314adfb7e9760b8d9afc8f39a95ad1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f"
#define SEAL_SEALED "BAObhS22IkCKvlihjA8FZjGmykss/uwZiq4lAXytCdTo4gi2FuDcV3Wl2EB3XTja/UZ22jQQAhXovoV77SukrDAAESIzRFVmd4iZqrvM3e7/pCsqAD4Mu3O+1GfE1+XdUsmHkAPgj6PCGFpTCwd/WWekdTbAIJKBCUB64sFj/Sdh"

static void seal(void) {
    unsigned char key[CALMOS_SEAL_KEY_LEN];
    CHECK(from_hex(SEAL_KEY, key) == CALMOS_SEAL_KEY_LEN);
    unsigned char sealed[CALMOS_MAX_SEALED];
    long len = calmos_b64_decode(SEAL_SEALED, sealed, sizeof(sealed));
    CHECK(len > 0);
    char password[64];
    CHECK(calmos_open_password(key, "Tm9uY2U=", sealed, (size_t)len, password, sizeof(password)) == 1);
    CHECK(strcmp(password, "correct horse") == 0);
    /* Sealed for another request. */
    CHECK(calmos_open_password(key, "T3RoZXI=", sealed, (size_t)len, password, sizeof(password)) == 0);
    CHECK(password[0] == '\0');
    /* Too small to hold it. */
    CHECK(calmos_open_password(key, "Tm9uY2U=", sealed, (size_t)len, password, 13) == 0);
    /* Any changed byte: the point, the IV, the text, the tag. */
    size_t at[] = {10, 70, 90, (size_t)len - 1};
    for (size_t i = 0; i < sizeof(at) / sizeof(at[0]); i++) {
        sealed[at[i]] ^= 1;
        CHECK(calmos_open_password(key, "Tm9uY2U=", sealed, (size_t)len, password, sizeof(password)) == 0);
        sealed[at[i]] ^= 1;
    }
    /* Cut short, or not a whole block. */
    CHECK(calmos_open_password(key, "Tm9uY2U=", sealed, (size_t)len - 16, password, sizeof(password)) == 0);
    CHECK(calmos_open_password(key, "Tm9uY2U=", sealed, (size_t)len - 1, password, sizeof(password)) == 0);
    /* Another key. */
    key[CALMOS_SEAL_KEY_LEN - 1] ^= 1;
    CHECK(calmos_open_password(key, "Tm9uY2U=", sealed, (size_t)len, password, sizeof(password)) == 0);
}

static long read_file(const char *path, unsigned char *out, size_t cap) {
    FILE *f = fopen(path, "rb");
    if (!f) return -1;
    size_t n = fread(out, 1, cap, f);
    fclose(f);
    return (long)n;
}

int main(int argc, char **argv) {
    if (argc == 5 && strcmp(argv[1], "verify") == 0) {
        unsigned char message[4096], sig[256];
        long m = read_file(argv[3], message, sizeof(message));
        long s = read_file(argv[4], sig, sizeof(sig));
        if (m < 0 || s < 0) return 2;
        int ok = calmos_verify(argv[2], message, (size_t)m, sig, (size_t)s);
        puts(ok ? "OK" : "BAD");
        return 0;
    }
    base64();
    spki();
    conf();
    clean();
    wire();
    auth();
    seal();
    /* Junk never verifies. */
    CHECK(!calmos_verify(KEY, (const unsigned char *)"x", 1, (const unsigned char *)"\x30\x00", 2));
    CHECK(!calmos_verify("not base64!", (const unsigned char *)"x", 1, (const unsigned char *)"\x30\x00", 2));
    if (failures) {
        fprintf(stderr, "%d failed\n", failures);
        return 1;
    }
    puts("core tests passed");
    return 0;
}
