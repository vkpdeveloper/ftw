/*
 * CalmOSAuth: a macOS authorization plugin that lets the phone answer the
 * Mac's own administrator prompts ("System Settings is trying to modify
 * system settings", "... wants to make changes"), the ones authd asks for.
 *
 * It does not draw anything and it never replaces the password prompt. The
 * installer (install-mac-auth.sh) wraps each chosen right as
 *
 *   class rule, k-of-n 1, rule [is-root?, <phone rule>, <copy of the original right>]
 *
 * and the phone rule is
 *
 *   class user, group admin, shared false, tries 1,
 *   mechanisms [CalmOSAuth:approve,privileged, builtin:authenticate,privileged,
 *               CalmOSAuth:done,privileged]
 *
 * authd tries the phone rule first. CalmOSAuth:approve asks the signed-in
 * user's CalmOS app over its Unix socket; the app asks the phone, the phone
 * signs what it showed with a key from its Keystore, and the app sends back
 * that signature plus the login password it keeps sealed under a key only
 * the phone holds. The app seals that password again, to this plugin's own
 * key in the root-only /etc/calmos/auth.key (calmos_seal.h), because any
 * process running as the user can ask the app: only root can open the
 * reply. This plugin checks the signature against keys pinned in the
 * root-owned /etc/calmos/auth.conf, opens the password, then puts the user
 * name and password
 * in the context, and Apple's own builtin:authenticate checks them against
 * the directory exactly as if they had been typed. authd then checks the
 * admin group itself.
 *
 * Anything else (no app, no phone, a timeout, a bad signature, a wrong
 * password) is Deny. Deny on one delegate of a k-of-n rule makes authd try
 * the next one, the untouched original right, which shows the normal
 * password prompt. The plugin never returns Undefined or UserCanceled on
 * purpose, because either of those would stop the whole right.
 *
 * CalmOSAuth:done runs only when builtin:authenticate took the password, so
 * the record of the last prompt says "approved" only then. Until it runs,
 * approve leaves that record at "checking": when builtin:authenticate turns
 * the saved password down (it changed since Unlock with phone was set up),
 * the record stays "checking" and the app can say so.
 *
 * CalmOSAuth:selftest allows only the installer's own test right, so the
 * installer can prove the bundle loads before it touches any real right.
 *
 * Runs as root inside authorizationhost (privileged mechanisms, TN2228).
 */
#include <Security/AuthorizationPlugin.h>
#include <Security/AuthorizationTags.h>
#include <fcntl.h>
#include <os/log.h>
#include <pwd.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include "calmos_core.h"
#include "calmos_seal.h"
#include "calmos_sock.h"
#include "calmos_verify.h"

#define CALMOS_AUTH_CONF_PATH "/etc/calmos/auth.conf"
#define CALMOS_AUTH_KEY_PATH "/etc/calmos/auth.key"
#define CALMOS_SELFTEST_RIGHT "com.vkpdeveloper.calmos.selftest"
/* The installer's root-owned folder; "last" there is how the CalmOS app learns how the last prompt went. */
#define CALMOS_AUTH_STATE_DIR "/Library/Application Support/CalmOS/auth"
#define CALMOS_ADMIN_GID 80

#define HINT_SUGGESTED_USER "suggested-user"
#define HINT_AUTHORIZE_RIGHT "authorize-right"
#define HINT_CLIENT_PATH "client-path"

enum calmos_mech_kind { CALMOS_MECH_APPROVE, CALMOS_MECH_DONE, CALMOS_MECH_SELFTEST, CALMOS_MECH_UNKNOWN };

struct calmos_plugin {
    const AuthorizationCallbacks *callbacks;
};

struct calmos_mechanism {
    struct calmos_plugin *plugin;
    AuthorizationEngineRef engine;
    enum calmos_mech_kind kind;
};

static os_log_t calmos_log(void) {
    static os_log_t log;
    if (!log) log = os_log_create("com.vkpdeveloper.calmos", "auth");
    return log;
}

/* A hint as a C string in [out], cleaned of control characters; 0 when it is missing or empty. */
static int hint_string(struct calmos_mechanism *mech, const char *key, char *out, size_t cap) {
    const AuthorizationValue *value = NULL;
    if (mech->plugin->callbacks->GetHintValue(mech->engine, key, &value) != errAuthorizationSuccess || !value || !value->data || value->length == 0) return 0;
    char raw[CALMOS_MAX_FIELD];
    size_t n = value->length < sizeof(raw) - 1 ? value->length : sizeof(raw) - 1;
    memcpy(raw, value->data, n);
    raw[n] = '\0';
    return calmos_clean(raw, out, cap) > 0;
}

static OSStatus set_context_string(struct calmos_mechanism *mech, const char *key, const char *text) {
    /* authd keeps context strings with their NUL, as engine.m does for the password. */
    AuthorizationValue value = {strlen(text) + 1, (void *)text};
    return mech->plugin->callbacks->SetContextValue(mech->engine, key, kAuthorizationContextFlagExtractable, &value);
}

/*
 * Writes how the last prompt went to CALMOS_AUTH_STATE_DIR/last, one line:
 *   <unix time>\t<right>\t<client>\t<approved|checking|password>\t<why>
 * root-owned, readable by admins only (0640 root:admin), so the CalmOS app can
 * say why a prompt asked for the password. Best effort: only into the
 * installer's own root-owned folder, never following a link.
 */
static void record(const char *right, const char *client, const char *outcome, const char *why) {
    struct stat st;
    if (lstat(CALMOS_AUTH_STATE_DIR, &st) != 0 || !S_ISDIR(st.st_mode) || st.st_uid != 0 || (st.st_mode & 022) != 0) return;
    char tmp[256];
    snprintf(tmp, sizeof(tmp), "%s/.last.%d", CALMOS_AUTH_STATE_DIR, (int)getpid());
    unlink(tmp);
    int fd = open(tmp, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd < 0) return;
    char a[CALMOS_MAX_FIELD / 2], b[CALMOS_MAX_FIELD / 2], c[256];
    calmos_clean(right, a, sizeof(a));
    calmos_clean(client, b, sizeof(b));
    calmos_clean(why, c, sizeof(c));
    char line[CALMOS_MAX_FIELD + 512];
    int n = snprintf(line, sizeof(line), "%lld\t%s\t%s\t%s\t%s\n", (long long)time(NULL), a, b, outcome, c);
    int ok = n > 0 && (size_t)n < sizeof(line) && fchown(fd, 0, CALMOS_ADMIN_GID) == 0 && fchmod(fd, 0640) == 0 && write(fd, line, (size_t)n) == n;
    close(fd);
    if (!ok || rename(tmp, CALMOS_AUTH_STATE_DIR "/last") != 0) unlink(tmp);
}

static AuthorizationResult deny(const char *why, const char *right, const char *client) {
    os_log(calmos_log(), "%{public}s for %{public}s, falling back to the password", why, right);
    record(right, client, "password", why);
    return kAuthorizationResultDeny;
}

/*
 * The person signed in at this Mac's screen, when authd gave no
 * suggested-user hint: the owner of /dev/console. Their password is only
 * used if the phone approves, and builtin:authenticate and the rule's admin
 * group still check it as if it had been typed.
 */
static int console_user(char *out, size_t cap) {
    struct stat st;
    if (stat("/dev/console", &st) != 0 || st.st_uid == 0) return 0;
    struct passwd *pw = getpwuid(st.st_uid);
    if (!pw || !pw->pw_name) return 0;
    return calmos_clean(pw->pw_name, out, cap) > 0;
}

static AuthorizationResult approve(struct calmos_mechanism *mech) {
    char right[CALMOS_MAX_FIELD / 2];
    char client[CALMOS_MAX_FIELD / 2];
    if (!hint_string(mech, HINT_AUTHORIZE_RIGHT, right, sizeof(right))) strcpy(right, "?");
    if (!hint_string(mech, HINT_CLIENT_PATH, client, sizeof(client))) strcpy(client, "?");

    struct calmos_conf conf;
    if (!calmos_load_conf(CALMOS_AUTH_CONF_PATH, &conf)) return deny("no usable " CALMOS_AUTH_CONF_PATH, right, client);
    unsigned char key[CALMOS_SEAL_KEY_LEN];
    if (!calmos_load_seal_key(CALMOS_AUTH_KEY_PATH, key)) return deny("no usable " CALMOS_AUTH_KEY_PATH, right, client);

    /* authd sets this when the user of the asking session is in the rule's group (admin); else whoever is at the screen. */
    char user[256];
    struct passwd *pw = NULL;
    if (!hint_string(mech, HINT_SUGGESTED_USER, user, sizeof(user)) && !console_user(user, sizeof(user))) user[0] = '\0';
    if (!user[0] || !(pw = getpwnam(user))) {
        calmos_wipe(key, sizeof(key));
        return deny("no signed-in admin user", right, client);
    }

    unsigned char nonce[CALMOS_NONCE_LEN];
    char nonce_b64[64];
    char host_raw[256] = "";
    char host[256];
    gethostname(host_raw, sizeof(host_raw) - 1);
    calmos_clean(host_raw, host, sizeof(host));

    /* The command field carries "<right>\n<client>"; each half was cleaned of newlines above. */
    char command[CALMOS_MAX_FIELD + 2];
    snprintf(command, sizeof(command), "%s\n%s", right, client);

    char line[CALMOS_MAX_FIELD * 8];
    long line_len = -1;
    if (calmos_random(nonce, sizeof(nonce)) && calmos_b64_encode(nonce, sizeof(nonce), nonce_b64, sizeof(nonce_b64)) > 0) {
        line_len = calmos_request_line("auth", nonce_b64, user, host, command, line, sizeof(line));
    }
    int fd = line_len > 0 ? calmos_connect_app(pw) : -1;
    if (fd < 0) {
        calmos_wipe(key, sizeof(key));
        return deny("no CalmOS app to ask", right, client);
    }

    const char *why = "no answer from the phone";
    AuthorizationResult result = kAuthorizationResultDeny;
    char reply[(CALMOS_MAX_SEALED * 4) / 3 + 512];
    unsigned char sig[256];
    unsigned char sealed[CALMOS_MAX_SEALED];
    size_t sealed_len = 0;
    char password[CALMOS_MAX_PASSWORD + 1];
    char payload[CALMOS_MAX_FIELD * 4];
    long sig_len = -1, payload_len = -1;
    char app_why[160] = "";
    if (calmos_send_all(fd, line, (size_t)line_len) && calmos_read_line(fd, reply, sizeof(reply), conf.timeout_s)) {
        why = "the phone said no";
        /* The app's own words for a NO (phone not connected, not approved, ...), for the record only. */
        if (strncmp(reply, "NO ", 3) == 0 && calmos_clean(reply + 3, app_why, sizeof(app_why)) > 0) why = app_why;
        if ((sig_len = calmos_parse_auth_reply(reply, sig, sizeof(sig), sealed, sizeof(sealed), &sealed_len)) > 0 &&
            (payload_len = calmos_auth_payload(nonce_b64, user, host, right, client, payload, sizeof(payload))) > 0) {
            why = "the phone's signature does not check out";
            for (int i = 0; i < conf.nkeys; i++) {
                if (!calmos_verify(conf.keys[i], (const unsigned char *)payload, (size_t)payload_len, sig, (size_t)sig_len)) continue;
                why = "the password could not be opened";
                if (calmos_open_password(key, nonce_b64, sealed, sealed_len, password, sizeof(password))) {
                    why = "authd would not take the password";
                    if (set_context_string(mech, kAuthorizationEnvironmentUsername, user) == errAuthorizationSuccess &&
                        set_context_string(mech, kAuthorizationEnvironmentPassword, password) == errAuthorizationSuccess) {
                        result = kAuthorizationResultAllow;
                    }
                }
                break;
            }
        }
    }
    close(fd);
    calmos_wipe(key, sizeof(key));
    calmos_wipe(reply, sizeof(reply));
    calmos_wipe(sealed, sizeof(sealed));
    calmos_wipe(password, sizeof(password));
    if (result != kAuthorizationResultAllow) return deny(why, right, client);
    /* builtin:authenticate, next in the rule, still checks the password itself; done records the outcome. */
    os_log(calmos_log(), "phone approved %{public}s for %{public}s", right, user);
    record(right, client, "checking", "approved on the phone, the Mac is checking the saved password");
    return result;
}

/* Runs after builtin:authenticate took the password: the prompt really was answered by the phone. */
static AuthorizationResult done(struct calmos_mechanism *mech) {
    char right[CALMOS_MAX_FIELD / 2];
    char client[CALMOS_MAX_FIELD / 2];
    if (!hint_string(mech, HINT_AUTHORIZE_RIGHT, right, sizeof(right))) strcpy(right, "?");
    if (!hint_string(mech, HINT_CLIENT_PATH, client, sizeof(client))) strcpy(client, "?");
    record(right, client, "approved", "approved on the phone");
    return kAuthorizationResultAllow;
}

static AuthorizationResult selftest(struct calmos_mechanism *mech) {
    char right[256];
    if (hint_string(mech, HINT_AUTHORIZE_RIGHT, right, sizeof(right)) && strcmp(right, CALMOS_SELFTEST_RIGHT) == 0) return kAuthorizationResultAllow;
    return kAuthorizationResultDeny;
}

static OSStatus plugin_destroy(AuthorizationPluginRef ref) {
    free(ref);
    return errAuthorizationSuccess;
}

static OSStatus mechanism_create(AuthorizationPluginRef ref, AuthorizationEngineRef engine, AuthorizationMechanismId mechanism_id, AuthorizationMechanismRef *out) {
    struct calmos_mechanism *mech = calloc(1, sizeof(*mech));
    if (!mech) return errAuthorizationInternal;
    mech->plugin = (struct calmos_plugin *)ref;
    mech->engine = engine;
    if (mechanism_id && strcmp(mechanism_id, "approve") == 0) {
        mech->kind = CALMOS_MECH_APPROVE;
    } else if (mechanism_id && strcmp(mechanism_id, "done") == 0) {
        mech->kind = CALMOS_MECH_DONE;
    } else if (mechanism_id && strcmp(mechanism_id, "selftest") == 0) {
        mech->kind = CALMOS_MECH_SELFTEST;
    } else {
        mech->kind = CALMOS_MECH_UNKNOWN;
    }
    *out = mech;
    return errAuthorizationSuccess;
}

static OSStatus mechanism_invoke(AuthorizationMechanismRef ref) {
    struct calmos_mechanism *mech = ref;
    AuthorizationResult result = kAuthorizationResultDeny;
    switch (mech->kind) {
    case CALMOS_MECH_APPROVE:
        result = approve(mech);
        break;
    case CALMOS_MECH_DONE:
        result = done(mech);
        break;
    case CALMOS_MECH_SELFTEST:
        result = selftest(mech);
        break;
    default:
        break;
    }
    return mech->plugin->callbacks->SetResult(mech->engine, result);
}

static OSStatus mechanism_deactivate(AuthorizationMechanismRef ref) {
    struct calmos_mechanism *mech = ref;
    return mech->plugin->callbacks->DidDeactivate(mech->engine);
}

static OSStatus mechanism_destroy(AuthorizationMechanismRef ref) {
    free(ref);
    return errAuthorizationSuccess;
}

static const AuthorizationPluginInterface calmos_interface = {
    kAuthorizationPluginInterfaceVersion,
    plugin_destroy,
    mechanism_create,
    mechanism_invoke,
    mechanism_deactivate,
    mechanism_destroy,
};

__attribute__((visibility("default")))
OSStatus AuthorizationPluginCreate(const AuthorizationCallbacks *callbacks, AuthorizationPluginRef *out, const AuthorizationPluginInterface **interface) {
    struct calmos_plugin *plugin = calloc(1, sizeof(*plugin));
    if (!plugin) return errAuthorizationInternal;
    plugin->callbacks = callbacks;
    *out = plugin;
    *interface = &calmos_interface;
    return errAuthorizationSuccess;
}
