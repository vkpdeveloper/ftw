/*
 * For the CI test only (test-mac-auth.sh): run as root, it starts a login
 * session of its own for <user> (authd takes the signed-in user from the
 * caller's session), becomes that user, asks authd for one right with the
 * user name and password in the environment and no user interaction, and
 * prints authd's status. With credentials given, authd runs the right's
 * mechanisms rather than failing straight away for want of interaction.
 *
 *   test-authorize <right> <user> <password file>
 */
#include <Security/Authorization.h>
#include <Security/AuthorizationTags.h>
#include <bsm/audit.h>
#include <grp.h>
#include <pwd.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

/* A new audit session whose user is [pw], then that user's ids. */
static int become(const char *name, const struct passwd *pw) {
    struct auditinfo_addr info;
    memset(&info, 0, sizeof(info));
    info.ai_auid = pw->pw_uid;
    info.ai_asid = AU_ASSIGN_ASID;
    info.ai_termid.at_type = AU_IPv4;
    if (setaudit_addr(&info, sizeof(info)) != 0) {
        perror("setaudit_addr");
        return 0;
    }
    if (initgroups(name, (int)pw->pw_gid) != 0 || setgid(pw->pw_gid) != 0 || setuid(pw->pw_uid) != 0) {
        perror("dropping to the user");
        return 0;
    }
    return 1;
}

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
    struct passwd *pw = getpwnam(argv[2]);
    if (!pw || !become(argv[2], pw)) return 2;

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
