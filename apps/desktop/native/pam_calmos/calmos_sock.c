#ifndef __APPLE__
#define _GNU_SOURCE /* struct ucred */
#endif
#include "calmos_sock.h"

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/types.h>
#include <sys/un.h>
#include <unistd.h>

#ifndef __APPLE__
#include <sys/random.h>
#endif

int calmos_load_conf(const char *path, struct calmos_conf *conf) {
    memset(conf, 0, sizeof(*conf));
    int fd = open(path, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return 0;
    struct stat st;
    char text[4096];
    ssize_t n = -1;
    if (fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && st.st_uid == 0 && (st.st_mode & 022) == 0 && st.st_size < (off_t)sizeof(text)) {
        n = read(fd, text, sizeof(text) - 1);
    }
    close(fd);
    if (n <= 0) return 0;
    text[n] = '\0';
    return calmos_conf_parse(text, conf);
}

int calmos_random(unsigned char *out, size_t len) {
#ifdef __APPLE__
    arc4random_buf(out, len);
    return 1;
#else
    return getrandom(out, len, 0) == (ssize_t)len;
#endif
}

/* Where the CalmOS app of [pw] listens. */
static int socket_path(const struct passwd *pw, char *out, size_t cap) {
#ifdef __APPLE__
    int n = snprintf(out, cap, "%s/Library/Application Support/CalmOS/%s", pw->pw_dir, CALMOS_SOCKET_NAME);
#else
    int n = snprintf(out, cap, "/run/user/%u/%s", (unsigned)pw->pw_uid, CALMOS_SOCKET_NAME);
#endif
    return n > 0 && (size_t)n < cap;
}

static uid_t peer_uid(int fd) {
#ifdef __APPLE__
    uid_t uid;
    gid_t gid;
    if (getpeereid(fd, &uid, &gid) != 0) return (uid_t)-1;
    return uid;
#else
    struct ucred cred;
    socklen_t len = sizeof(cred);
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &len) != 0) return (uid_t)-1;
    return cred.uid;
#endif
}

static long long now_ms(void) {
    struct timeval tv;
    gettimeofday(&tv, NULL);
    return (long long)tv.tv_sec * 1000 + tv.tv_usec / 1000;
}

int calmos_connect_app(const struct passwd *pw) {
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    if (!socket_path(pw, addr.sun_path, sizeof(addr.sun_path))) return -1;
    struct stat st;
    if (lstat(addr.sun_path, &st) != 0 || !S_ISSOCK(st.st_mode) || st.st_uid != pw->pw_uid) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;
#ifdef SO_NOSIGPIPE
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
#endif
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0 || peer_uid(fd) != pw->pw_uid) {
        close(fd);
        return -1;
    }
    return fd;
}

int calmos_send_all(int fd, const char *data, size_t len) {
    while (len > 0) {
#ifdef MSG_NOSIGNAL
        ssize_t n = send(fd, data, len, MSG_NOSIGNAL);
#else
        ssize_t n = send(fd, data, len, 0);
#endif
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return 0;
        data += n;
        len -= (size_t)n;
    }
    return 1;
}

int calmos_read_line(int fd, char *out, size_t cap, int timeout_s) {
    size_t n = 0;
    long long deadline = now_ms() + (long long)timeout_s * 1000;
    while (n + 1 < cap) {
        long long left = deadline - now_ms();
        if (left <= 0) return 0;
        struct pollfd p = {fd, POLLIN, 0};
        int r = poll(&p, 1, (int)left);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) return 0;
        ssize_t got = recv(fd, out + n, 1, 0);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) return 0;
        if (out[n] == '\n') {
            out[n] = '\0';
            return 1;
        }
        n++;
    }
    return 0;
}
