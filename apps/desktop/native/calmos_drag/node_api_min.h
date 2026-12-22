// The part of Node-API this addon calls, declared here so that building it
// needs no Node headers. Node-API is a stable C ABI: these are as node_api.h
// has them, and Electron provides them when it loads the addon.
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef struct napi_env__ *napi_env;
typedef struct napi_value__ *napi_value;
typedef struct napi_callback_info__ *napi_callback_info;
typedef struct napi_threadsafe_function__ *napi_threadsafe_function;
typedef int napi_status; // 0 is napi_ok
typedef napi_value (*napi_callback)(napi_env env, napi_callback_info info);
typedef void (*napi_finalize)(napi_env env, void *data, void *hint);
typedef void (*napi_threadsafe_function_call_js)(napi_env env, napi_value js, void *context, void *data);

#define NAPI_AUTO_LENGTH SIZE_MAX
enum { napi_tsfn_release = 0 };
enum { napi_tsfn_nonblocking = 0 };

extern napi_status napi_get_cb_info(napi_env, napi_callback_info, size_t *argc, napi_value *argv, napi_value *self, void **data);
extern napi_status napi_get_buffer_info(napi_env, napi_value, void **data, size_t *length);
extern napi_status napi_get_array_length(napi_env, napi_value, uint32_t *length);
extern napi_status napi_get_element(napi_env, napi_value, uint32_t index, napi_value *out);
extern napi_status napi_get_named_property(napi_env, napi_value, const char *name, napi_value *out);
extern napi_status napi_set_named_property(napi_env, napi_value, const char *name, napi_value value);
extern napi_status napi_get_value_string_utf8(napi_env, napi_value, char *buffer, size_t size, size_t *length);
extern napi_status napi_get_value_bool(napi_env, napi_value, bool *out);
extern napi_status napi_get_value_uint32(napi_env, napi_value, uint32_t *out);
extern napi_status napi_get_boolean(napi_env, bool value, napi_value *out);
extern napi_status napi_get_undefined(napi_env, napi_value *out);
extern napi_status napi_create_uint32(napi_env, uint32_t value, napi_value *out);
extern napi_status napi_create_string_utf8(napi_env, const char *text, size_t length, napi_value *out);
extern napi_status napi_create_function(napi_env, const char *name, size_t length, napi_callback, void *data, napi_value *out);
extern napi_status napi_call_function(napi_env, napi_value self, napi_value function, size_t argc, const napi_value *argv, napi_value *out);
extern napi_status napi_create_threadsafe_function(napi_env, napi_value function, napi_value resource, napi_value name, size_t max_queue, size_t threads, void *finalize_data, napi_finalize, void *context, napi_threadsafe_function_call_js, napi_threadsafe_function *out);
extern napi_status napi_call_threadsafe_function(napi_threadsafe_function, void *data, int mode);
extern napi_status napi_release_threadsafe_function(napi_threadsafe_function, int mode);
extern napi_status napi_unref_threadsafe_function(napi_env, napi_threadsafe_function);
