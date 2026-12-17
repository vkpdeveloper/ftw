/*
 * macOS login keychain only. Watch reports one byte per state change,
 * L (locked) or U (unlocked). Unlock takes one password on stdin.
 * Never fall back to the default keychain, which can be a different one.
 */
#include <Security/Security.h>
#include <dispatch/dispatch.h>
#include <limits.h>
#include <pwd.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static int state(SecKeychainRef keychain) {
    SecKeychainStatus status;
    if (SecKeychainGetStatus(keychain, &status) != errSecSuccess) return -1;
    return (status & kSecUnlockStateStatus) ? 'U' : 'L';
}

static OSStatus report(SecKeychainEvent event, SecKeychainCallbackInfo *info, void *context) {
    static int previous;
    int current = state(context);
    if (current < 0) exit(1);
    if (current != previous) {
        char byte = (char)current;
        if (write(STDOUT_FILENO, &byte, 1) != 1) exit(1);
        previous = current;
    }
    return errSecSuccess;
}

static int watch(SecKeychainRef keychain) {
    if (SecKeychainAddCallback(report, kSecLockEventMask | kSecUnlockEventMask, keychain) != errSecSuccess)
        return 1;
    // The parent keeps stdin open while watching. Exit even if it crashes.
    dispatch_source_t input = dispatch_source_create(DISPATCH_SOURCE_TYPE_READ, STDIN_FILENO, 0, dispatch_get_main_queue());
    if (!input) return 1;
    dispatch_source_set_event_handler(input, ^{ exit(0); });
    dispatch_resume(input);
    report(0, NULL, keychain);
    CFRunLoopRun();
    return 0;
}

static int unlock(SecKeychainRef keychain) {
    unsigned char password[4097];
    setvbuf(stdin, NULL, _IONBF, 0);
    size_t length = fread(password, 1, sizeof(password), stdin);
    int ok = length > 0 && length < sizeof(password) && feof(stdin) && !ferror(stdin) &&
             state(keychain) == 'L' &&
             SecKeychainUnlock(keychain, (UInt32)length, password, true) == errSecSuccess;
    memset_s(password, sizeof(password), 0, sizeof(password));
    return ok && state(keychain) == 'U' ? 0 : 1;
}

int main(int argc, char **argv) {
    if (argc != 2 || SecKeychainSetUserInteractionAllowed(false) != errSecSuccess) return 1;
    struct passwd *user = getpwuid(getuid());
    char path[PATH_MAX];
    if (!user || snprintf(path, sizeof(path), "%s/Library/Keychains/login.keychain-db", user->pw_dir) >= (int)sizeof(path))
        return 1;
    struct stat file;
    if (lstat(path, &file) || !S_ISREG(file.st_mode) || file.st_uid != getuid()) return 1;
    SecKeychainRef keychain = NULL;
    if (SecKeychainOpen(path, &keychain) != errSecSuccess || !keychain) return 1;
    int result = 1;
    if (!strcmp(argv[1], "watch")) result = watch(keychain);
    if (!strcmp(argv[1], "unlock")) result = unlock(keychain);
    CFRelease(keychain);
    return result;
}
