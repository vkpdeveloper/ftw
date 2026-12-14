#include "calmos_core.h"

#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "calmos_verify.h"

static const char *skip_space(const char *p) {
    while (*p == ' ' || *p == '\t') p++;
    return p;
}

/* The word at [p] into [out]; returns a pointer after it. */
static const char *word(const char *p, const char *end, char *out, size_t cap) {
    size_t n = 0;
    while (p < end && *p != ' ' && *p != '\t') {
        if (n + 1 < cap) out[n++] = *p;
        p++;
    }
    out[n] = '\0';
    return p;
}

int calmos_conf_parse(const char *text, struct calmos_conf *conf) {
    memset(conf, 0, sizeof(*conf));
    conf->timeout_s = CALMOS_DEFAULT_TIMEOUT_S;
    const char *line = text;
    while (line && *line) {
        const char *end = strchr(line, '\n');
        if (!end) end = line + strlen(line);
        const char *p = skip_space(line);
        if (p < end && *p != '#') {
            char name[16];
            char value[CALMOS_KEY_B64_MAX + 8];
            p = word(p, end, name, sizeof(name));
            p = skip_space(p);
            word(p, end, value, sizeof(value));
            /* Strip a carriage return left by an edited file. */
            size_t vl = strlen(value);
            if (vl > 0 && value[vl - 1] == '\r') value[vl - 1] = '\0';
            if (strcmp(name, "key") == 0) {
                unsigned char spki[128];
                unsigned char point[CALMOS_P256_POINT_LEN];
                long len = calmos_b64_decode(value, spki, sizeof(spki));
                if (conf->nkeys < CALMOS_MAX_KEYS && strlen(value) < CALMOS_KEY_B64_MAX && len > 0 &&
                    calmos_spki_point(spki, (size_t)len, point)) {
                    strcpy(conf->keys[conf->nkeys++], value);
                }
            } else if (strcmp(name, "timeout") == 0) {
                char *rest = NULL;
                long t = strtol(value, &rest, 10);
                if (rest && *rest == '\0' && t >= 1 && t <= 60) conf->timeout_s = (int)t;
            } else if (strcmp(name, "remote") == 0) {
                conf->allow_remote = strcmp(value, "yes") == 0;
            }
        }
        line = *end ? end + 1 : end;
    }
    return conf->nkeys;
}

size_t calmos_clean(const char *in, char *out, size_t cap) {
    if (cap == 0) return 0;
    size_t n = 0;
    for (const unsigned char *p = (const unsigned char *)in; *p && n + 1 < cap; p++) {
        out[n++] = (*p < 0x20 || *p == 0x7f) ? '?' : (char)*p;
    }
    /* Never end inside a UTF-8 sequence. */
    if (n + 1 >= cap && in[n]) {
        while (n > 0 && ((unsigned char)out[n - 1] & 0xc0) == 0x80) n--;
        if (n > 0 && ((unsigned char)out[n - 1] & 0xc0) == 0xc0) n--;
    }
    out[n] = '\0';
    return n;
}

long calmos_sudo_payload(const char *nonce_b64, const char *user, const char *host, const char *command, char *out, size_t cap) {
    int n = snprintf(out, cap, "%s\n%s\n%s\n%s\n%s", CALMOS_SUDO_CONTEXT, nonce_b64, user, host, command);
    if (n < 0 || (size_t)n >= cap) return -1;
    return n;
}

long calmos_auth_payload(const char *nonce_b64, const char *user, const char *host, const char *right, const char *client, char *out, size_t cap) {
    int n = snprintf(out, cap, "%s\n%s\n%s\n%s\n%s\n%s", CALMOS_AUTH_CONTEXT, nonce_b64, user, host, right, client);
    if (n < 0 || (size_t)n >= cap) return -1;
    return n;
}

static long put_b64(const char *field, char *out, size_t cap) {
    return calmos_b64_encode((const unsigned char *)field, strlen(field), out, cap);
}

long calmos_request_line(const char *kind, const char *nonce_b64, const char *user, const char *host, const char *command, char *out, size_t cap) {
    char u[CALMOS_MAX_FIELD * 2], h[CALMOS_MAX_FIELD * 2], c[CALMOS_MAX_FIELD * 2];
    if (put_b64(user, u, sizeof(u)) < 0 || put_b64(host, h, sizeof(h)) < 0 || put_b64(command, c, sizeof(c)) < 0) return -1;
    int n = snprintf(out, cap, "CALMOS1 %s %s %s %s %s\n", kind, nonce_b64, u, h, c);
    if (n < 0 || (size_t)n >= cap) return -1;
    return n;
}

long calmos_parse_reply(const char *line, unsigned char *sig, size_t cap) {
    if (strncmp(line, "OK ", 3) != 0) return -1;
    char b64[512];
    size_t n = 0;
    for (const char *p = line + 3; *p && *p != '\n' && *p != '\r'; p++) {
        if (n + 1 >= sizeof(b64)) return -1;
        b64[n++] = *p;
    }
    b64[n] = '\0';
    if (n == 0) return -1;
    return calmos_b64_decode(b64, sig, cap);
}

void calmos_wipe(void *p, size_t len) {
    volatile unsigned char *v = p;
    while (len--) *v++ = 0;
}

long calmos_parse_auth_reply(const char *line, unsigned char *sig, size_t sig_cap, char *password, size_t password_cap) {
    if (strncmp(line, "OK ", 3) != 0 || password_cap == 0) return -1;
    const char *p = line + 3;
    const char *space = strchr(p, ' ');
    if (!space || space == p) return -1;
    char sig_b64[512];
    size_t sig_n = (size_t)(space - p);
    if (sig_n >= sizeof(sig_b64)) return -1;
    memcpy(sig_b64, p, sig_n);
    sig_b64[sig_n] = '\0';
    long sig_len = calmos_b64_decode(sig_b64, sig, sig_cap);
    if (sig_len <= 0) return -1;

    const char *q = space + 1;
    size_t pw_n = 0;
    while (q[pw_n] && q[pw_n] != '\n' && q[pw_n] != '\r') pw_n++;
    if (pw_n == 0 || pw_n >= (CALMOS_MAX_PASSWORD * 4) / 3 + 8) return -1;
    char pw_b64[(CALMOS_MAX_PASSWORD * 4) / 3 + 8];
    memcpy(pw_b64, q, pw_n);
    pw_b64[pw_n] = '\0';
    unsigned char raw[CALMOS_MAX_PASSWORD + 4];
    long raw_len = calmos_b64_decode(pw_b64, raw, sizeof(raw));
    calmos_wipe(pw_b64, sizeof(pw_b64));
    long result = -1;
    if (raw_len > 0 && (size_t)raw_len < password_cap && (size_t)raw_len <= CALMOS_MAX_PASSWORD && memchr(raw, 0, (size_t)raw_len) == NULL) {
        memcpy(password, raw, (size_t)raw_len);
        password[raw_len] = '\0';
        result = sig_len;
    }
    calmos_wipe(raw, sizeof(raw));
    return result;
}
