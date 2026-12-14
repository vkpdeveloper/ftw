/*
 * calmos-keys (macOS): types the text on stdin, then Return, as keyboard
 * events, the way unlock with phone fills in the lock screen's password.
 *
 * Each character goes as its own key down and up carrying the character
 * itself (CGEventKeyboardSetUnicodeString), so it works with any keyboard
 * layout, with a short pause between characters: the lock screen has been
 * seen to drop keys typed too fast. The text never touches argv, the
 * environment or disk, and is wiped from memory once typed.
 *
 * Exit codes: 0 typed, 1 nothing to type, 2 macOS would not make the events.
 */
#include <ApplicationServices/ApplicationServices.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

#define MAX_BYTES 1024
#define KEY_RETURN 36
#define PAUSE_US 35000

static void wipe(void *p, size_t len) {
    volatile unsigned char *v = p;
    while (len--) *v++ = 0;
}

/* UTF-8 to UTF-16 code units; returns the count, or -1 on a bad sequence. */
static long to_utf16(const unsigned char *in, size_t len, UniChar *out, size_t cap) {
    size_t n = 0;
    for (size_t i = 0; i < len;) {
        unsigned int c = in[i];
        size_t extra;
        if (c < 0x80) extra = 0;
        else if ((c & 0xe0) == 0xc0) { c &= 0x1f; extra = 1; }
        else if ((c & 0xf0) == 0xe0) { c &= 0x0f; extra = 2; }
        else if ((c & 0xf8) == 0xf0) { c &= 0x07; extra = 3; }
        else return -1;
        if (extra && i + extra >= len) return -1;
        for (size_t k = 1; k <= extra; k++) {
            if ((in[i + k] & 0xc0) != 0x80) return -1;
            c = (c << 6) | (in[i + k] & 0x3f);
        }
        i += extra + 1;
        if (c >= 0x10000) {
            if (n + 2 > cap) return -1;
            c -= 0x10000;
            out[n++] = (UniChar)(0xd800 + (c >> 10));
            out[n++] = (UniChar)(0xdc00 + (c & 0x3ff));
        } else {
            if (n + 1 > cap) return -1;
            out[n++] = (UniChar)c;
        }
    }
    return (long)n;
}

static int post_unit(CGEventSourceRef source, const UniChar *units, UniCharCount count) {
    CGEventRef down = CGEventCreateKeyboardEvent(source, 0, true);
    CGEventRef up = CGEventCreateKeyboardEvent(source, 0, false);
    if (!down || !up) {
        if (down) CFRelease(down);
        if (up) CFRelease(up);
        return 0;
    }
    CGEventKeyboardSetUnicodeString(down, count, units);
    CGEventKeyboardSetUnicodeString(up, count, units);
    CGEventPost(kCGHIDEventTap, down);
    CGEventPost(kCGHIDEventTap, up);
    CFRelease(down);
    CFRelease(up);
    return 1;
}

int main(void) {
    unsigned char text[MAX_BYTES];
    UniChar units[MAX_BYTES];
    size_t len = 0;
    ssize_t got;
    while (len < sizeof(text) && (got = read(STDIN_FILENO, text + len, sizeof(text) - len)) > 0) len += (size_t)got;
    while (len > 0 && (text[len - 1] == '\n' || text[len - 1] == '\r')) len--;
    if (len == 0) return 1;
    long count = to_utf16(text, len, units, sizeof(units) / sizeof(units[0]));
    wipe(text, sizeof(text));
    if (count <= 0) return 1;

    CGEventSourceRef source = CGEventSourceCreate(kCGEventSourceStateHIDSystemState);
    int ok = 1;
    for (long i = 0; i < count && ok; i++) {
        /* A surrogate pair is one character. */
        UniCharCount step = (units[i] >= 0xd800 && units[i] < 0xdc00 && i + 1 < count) ? 2 : 1;
        ok = post_unit(source, units + i, step);
        i += (long)step - 1;
        usleep(PAUSE_US);
    }
    wipe(units, sizeof(units));
    if (ok) {
        CGEventRef down = CGEventCreateKeyboardEvent(source, KEY_RETURN, true);
        CGEventRef up = CGEventCreateKeyboardEvent(source, KEY_RETURN, false);
        if (down && up) {
            CGEventPost(kCGHIDEventTap, down);
            CGEventPost(kCGHIDEventTap, up);
        } else {
            ok = 0;
        }
        if (down) CFRelease(down);
        if (up) CFRelease(up);
    }
    if (source) CFRelease(source);
    return ok ? 0 : 2;
}
