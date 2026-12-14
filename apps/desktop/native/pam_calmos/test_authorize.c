/*
 * For the CI test only (test-mac-auth.sh): asks authd for one right with a
 * user name and password in the environment and no user interaction, and
 * prints authd's status. With credentials given, authd runs the right's
 * mechanisms rather than failing straight away for want of interaction.
 *
 *   test-authorize <right> <user> <password file>
 */
#include <Security/Authorization.h>
#include <stdio.h>
#include <string.h>

int main(int argc, char **argv) {
    if (argc != 4) {
        fprintf(stderr, "usage: test-authorize <right> <user> <password file>\n");
        return 2;
    }
    char password[256] = "";
    FILE *f = fopen(argv[3], "r");
    if (!f || !fgets(password, sizeof(password), f)) {
        fprintf(stderr, "cannot read %s\n", argv[3]);
        return 2;
    }
    fclose(f);
    password[strcspn(password, "\r\n")] = '\0';

    AuthorizationItem right = {argv[1], 0, NULL, 0};
    AuthorizationRights rights = {1, &right};
    AuthorizationItem env_items[2] = {
        {kAuthorizationEnvironmentUsername, strlen(argv[2]), argv[2], 0},
        {kAuthorizationEnvironmentPassword, strlen(password), password, 0},
    };
    AuthorizationEnvironment env = {2, env_items};
    AuthorizationRef ref = NULL;
    OSStatus status = AuthorizationCreate(NULL, kAuthorizationEmptyEnvironment, kAuthorizationFlagDefaults, &ref);
    if (status == errAuthorizationSuccess) {
        status = AuthorizationCopyRights(ref, &rights, &env, kAuthorizationFlagExtendRights, NULL);
        AuthorizationFree(ref, kAuthorizationFlagDestroyRights);
    }
    memset(password, 0, sizeof(password));
    printf("%d\n", (int)status);
    return status == errAuthorizationSuccess ? 0 : 1;
}
