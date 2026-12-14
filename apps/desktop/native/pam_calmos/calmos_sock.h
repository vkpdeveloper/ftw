/*
 * What pam_calmos and the CalmOSAuth plugin share around the CalmOS app's
 * Unix socket: the root-owned settings file, a nonce, and one request and
 * one reply line, only with the app of the user being asked about.
 */
#ifndef CALMOS_SOCK_H
#define CALMOS_SOCK_H

#include <pwd.h>
#include <stddef.h>

#include "calmos_core.h"

#define CALMOS_SOCKET_NAME "calmos-pam.sock"

/* Reads the settings file at [path], only when root owns it and nobody else can write it. Returns the number of keys. */
int calmos_load_conf(const char *path, struct calmos_conf *conf);

/* Fills [out] with random bytes. 1 on success. */
int calmos_random(unsigned char *out, size_t len);

/* Connects to the CalmOS app of [pw], only when that user owns both the socket file and the process on the other end. -1 otherwise. */
int calmos_connect_app(const struct passwd *pw);

/* 1 when all of [data] went out. */
int calmos_send_all(int fd, const char *data, size_t len);

/* One reply line within [timeout_s], newline dropped; 0 on silence, a closed socket or a line too long. */
int calmos_read_line(int fd, char *out, size_t cap, int timeout_s);

#endif
