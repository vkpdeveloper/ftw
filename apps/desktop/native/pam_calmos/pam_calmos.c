/*
 * pam_calmos: approve sudo with a fingerprint on your phone.
 *
 *   auth  sufficient  pam_calmos.so
 *
 * When sudo asks who you are, this module asks the CalmOS app running in
 * your own login session, over its Unix socket, to have your paired phone
 * approve the exact command. The phone signs a fresh nonce, the user, the
 * host and the command with a Keystore key that needs your fingerprint; the
 * module checks that signature itself against the phone keys pinned in
 * /etc/calmos/pam_calmos.conf, a root-owned file written at install. The app
 * only carries messages and cannot approve anything on its own.
 *
 * Any doubt, error or silence ends in PAM_IGNORE, so sudo goes on to the
 * next line, usually your password. It never returns a failure.
 *
 * Sessions that came in over SSH are left alone unless the file says
 * "remote yes".
 */
#ifndef __APPLE__
#define _GNU_SOURCE /* struct ucred */
#endif
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pwd.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/types.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#ifdef __APPLE__
#include <sys/sysctl.h>
#include <security/pam_appl.h>
#include <security/pam_modules.h>
#else
#include <security/pam_appl.h>
#include <security/pam_modules.h>
#endif

#include "calmos_core.h"
#include "calmos_sock.h"
#include "calmos_verify.h"

#ifndef CALMOS_CONF_PATH
#define CALMOS_CONF_PATH "/etc/calmos/pam_calmos.conf"
#endif

/* Whether this sudo runs in a session that came in over SSH. */
static int remote_session(pam_handle_t *pamh) {
    const void *rhost = NULL;
    if (pam_get_item(pamh, PAM_RHOST, &rhost) == PAM_SUCCESS && rhost && *(const char *)rhost) return 1;
    return getenv("SSH_CONNECTION") != NULL || getenv("SSH_CLIENT") != NULL || getenv("SSH_TTY") != NULL;
}

/* This process's command line (sudo's own: "sudo brew services restart postgres"), spaces between arguments. */
static void own_command(char *out, size_t cap) {
    char raw[CALMOS_MAX_FIELD];
    size_t used = 0;
    raw[0] = '\0';
#ifdef __APPLE__
    int mib[3] = {CTL_KERN, KERN_PROCARGS2, getpid()};
    char buf[16384];
    size_t size = sizeof(buf);
    if (sysctl(mib, 3, buf, &size, NULL, 0) == 0 && size > sizeof(int)) {
        int argc;
        memcpy(&argc, buf, sizeof(argc));
        char *p = buf + sizeof(int);
        char *end = buf + size;
        /* The executable path, then padding. */
        while (p < end && *p) p++;
        while (p < end && !*p) p++;
        for (int i = 0; i < argc && p < end; i++) {
            size_t len = strnlen(p, (size_t)(end - p));
            if (used && used + 1 < sizeof(raw)) raw[used++] = ' ';
            size_t take = len < sizeof(raw) - 1 - used ? len : sizeof(raw) - 1 - used;
            memcpy(raw + used, p, take);
            used += take;
            p += len + 1;
        }
    }
#else
    int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        ssize_t n = read(fd, raw, sizeof(raw) - 1);
        close(fd);
        if (n > 0) {
            used = (size_t)n;
            while (used > 0 && raw[used - 1] == '\0') used--;
            for (size_t i = 0; i < used; i++) if (raw[i] == '\0') raw[i] = ' ';
        }
    }
#endif
    raw[used] = '\0';
    calmos_clean(raw, out, cap);
}

static void say(pam_handle_t *pamh, const char *text) {
    const void *item = NULL;
    if (pam_get_item(pamh, PAM_CONV, &item) != PAM_SUCCESS || !item) return;
    const struct pam_conv *conv = item;
    if (!conv->conv) return;
    /* msg is char * on macOS and const char * on Linux; void * fits both. */
    struct pam_message message = {PAM_TEXT_INFO, (void *)text};
    const struct pam_message *messages[1] = {&message};
    struct pam_response *response = NULL;
    conv->conv(1, (void *)messages, &response, conv->appdata_ptr);
    if (response) {
        free(response->resp);
        free(response);
    }
}

PAM_EXTERN int pam_sm_authenticate(pam_handle_t *pamh, int flags, int argc, const char **argv) {
    (void)flags;
    (void)argc;
    (void)argv;
    struct calmos_conf conf;
    if (!calmos_load_conf(CALMOS_CONF_PATH, &conf)) return PAM_IGNORE;
    if (!conf.allow_remote && remote_session(pamh)) return PAM_IGNORE;

    const char *user = NULL;
    if (pam_get_user(pamh, &user, NULL) != PAM_SUCCESS || !user || !*user) return PAM_IGNORE;
    struct passwd *pw = getpwnam(user);
    if (!pw) return PAM_IGNORE;

    unsigned char nonce[CALMOS_NONCE_LEN];
    char nonce_b64[64];
    if (!calmos_random(nonce, sizeof(nonce)) || calmos_b64_encode(nonce, sizeof(nonce), nonce_b64, sizeof(nonce_b64)) < 0) return PAM_IGNORE;

    char host_raw[256] = "";
    char host[256];
    char clean_user[256];
    char command[CALMOS_MAX_FIELD];
    gethostname(host_raw, sizeof(host_raw) - 1);
    calmos_clean(host_raw, host, sizeof(host));
    calmos_clean(user, clean_user, sizeof(clean_user));
    own_command(command, sizeof(command));
    /* Outside sudo (polkit, pkexec, a lock screen on Linux) the phone shows which service asks first. */
    const void *service = NULL;
    if (pam_get_item(pamh, PAM_SERVICE, &service) == PAM_SUCCESS && service && strcmp(service, "sudo") != 0 && strcmp(service, "sudo-i") != 0) {
        char named[CALMOS_MAX_FIELD + 128];
        snprintf(named, sizeof(named), "[%.64s] %s", (const char *)service, command);
        calmos_clean(named, command, sizeof(command));
    }

    char line[CALMOS_MAX_FIELD * 8];
    long line_len = calmos_request_line("sudo", nonce_b64, clean_user, host, command, line, sizeof(line));
    if (line_len < 0) return PAM_IGNORE;

    int fd = calmos_connect_app(pw);
    if (fd < 0) return PAM_IGNORE;
    int result = PAM_IGNORE;
    if (calmos_send_all(fd, line, (size_t)line_len)) {
        say(pamh, "Approve on your phone, or wait to type your password.");
        char reply[1024];
        unsigned char sig[256];
        char payload[CALMOS_MAX_FIELD * 4];
        long sig_len, payload_len;
        if (calmos_read_line(fd, reply, sizeof(reply), conf.timeout_s) &&
            (sig_len = calmos_parse_reply(reply, sig, sizeof(sig))) > 0 &&
            (payload_len = calmos_sudo_payload(nonce_b64, clean_user, host, command, payload, sizeof(payload))) > 0) {
            for (int i = 0; i < conf.nkeys; i++) {
                if (calmos_verify(conf.keys[i], (const unsigned char *)payload, (size_t)payload_len, sig, (size_t)sig_len)) {
                    result = PAM_SUCCESS;
                    break;
                }
            }
        }
    }
    close(fd);
    if (result == PAM_SUCCESS) say(pamh, "Approved on your phone.");
    return result;
}

PAM_EXTERN int pam_sm_setcred(pam_handle_t *pamh, int flags, int argc, const char **argv) {
    (void)pamh;
    (void)flags;
    (void)argc;
    (void)argv;
    return PAM_SUCCESS;
}
