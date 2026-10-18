#define _GNU_SOURCE 1
#define _DARWIN_C_SOURCE 1
#define _POSIX_C_SOURCE 200809L

#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>

#if defined(__APPLE__)
#include <sys/acl.h>
#include <mach-o/dyld.h>
#endif
#if defined(__linux__)
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/xattr.h>
#ifndef SYS_pidfd_open
#ifdef __NR_pidfd_open
#define SYS_pidfd_open __NR_pidfd_open
#else
#error "BIM-LW2 E1 launcher requires pidfd_open"
#endif
#endif
#ifndef SYS_pidfd_send_signal
#ifdef __NR_pidfd_send_signal
#define SYS_pidfd_send_signal __NR_pidfd_send_signal
#else
#error "BIM-LW2 E1 launcher requires pidfd_send_signal"
#endif
#endif
#endif

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <limits.h>
#include <pwd.h>
#include <stdbool.h>
#include <stdint.h>
#include <signal.h>
#include <stdio.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#ifndef O_DIRECTORY
#error "BIM-LW2 E1 launcher requires O_DIRECTORY"
#endif
#ifndef O_NOFOLLOW
#error "BIM-LW2 E1 launcher requires O_NOFOLLOW"
#endif
#ifndef AT_SYMLINK_NOFOLLOW
#error "BIM-LW2 E1 launcher requires AT_SYMLINK_NOFOLLOW"
#endif
#ifndef F_DUPFD_CLOEXEC
#error "BIM-LW2 E1 launcher requires F_DUPFD_CLOEXEC"
#endif

#ifndef E1_CONSUMPTION_HELPER_SHA256
#define E1_CONSUMPTION_HELPER_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_WRAPPER_SHA256
#define E1_WRAPPER_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_SOURCE_EXPORTER_SHA256
#define E1_SOURCE_EXPORTER_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_ROOTLESS_RUNTIME_SHA256
#define E1_ROOTLESS_RUNTIME_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_CANARY_EXECUTOR_SHA256
#define E1_CANARY_EXECUTOR_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_CANARY_SCRIPT_SHA256
#define E1_CANARY_SCRIPT_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_CANARY_RUNNER_SHA256
#define E1_CANARY_RUNNER_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_MYSQL_IMAGE
#define E1_MYSQL_IMAGE "UNCONFIGURED"
#endif
#ifndef E1_MINIO_IMAGE
#define E1_MINIO_IMAGE "UNCONFIGURED"
#endif
#ifndef E1_IFC_IMAGE
#define E1_IFC_IMAGE "UNCONFIGURED"
#endif
#ifndef E1_IFC_BUILD
#define E1_IFC_BUILD "UNCONFIGURED"
#endif
#ifndef E1_FRAGMENTS_IMAGE
#define E1_FRAGMENTS_IMAGE "UNCONFIGURED"
#endif
#ifndef E1_WORKER_ACCOUNT
#define E1_WORKER_ACCOUNT "UNCONFIGURED"
#endif
#ifndef E1_WORKER_UID
#define E1_WORKER_UID 0
#endif
#ifndef E1_WORKER_GID
#define E1_WORKER_GID 0
#endif
#ifndef E1_WORKER_HOME
#define E1_WORKER_HOME "UNCONFIGURED"
#endif
#ifndef E1_WORKER_SHELL
#define E1_WORKER_SHELL "UNCONFIGURED"
#endif
#ifndef E1_FORMAL_PYTHON_PATH
#define E1_FORMAL_PYTHON_PATH "/usr/bin/python3"
#endif
#ifndef E1_FORMAL_PYTHON_SHA256
#define E1_FORMAL_PYTHON_SHA256 \
    "12bed4523661307059b879b9b54e77a73176e9d27d27a0e40363271d8f0668ba"
#endif

#define E1_BASH_PATH "/bin/bash"
#define E1_NATIVE_LAUNCHER_PATH \
    "/usr/local/libexec/zhuoyu/bim-lw2-e1-launcher"
#define E1_CONSUMPTION_HELPER_PATH \
    "/usr/local/libexec/zhuoyu/bim-lw2-e1-consume-authorization"
#define E1_WRAPPER_PATH \
    "/usr/local/libexec/zhuoyu/check-bim-lw2-e1-ifc-regeneration.sh"
#define E1_SOURCE_EXPORTER_PATH \
    "/usr/local/libexec/zhuoyu/bim-lw2-export-exact-source-set"
#define E1_ROOTLESS_RUNTIME_PATH "/usr/local/bin/podman"
#define E1_CANARY_EXECUTOR_PATH \
    "/usr/local/libexec/zhuoyu/bim-lw2-e1-canary-executor"
#define E1_CANARY_SCRIPT_PATH \
    "/usr/local/libexec/zhuoyu/check-bim-lw-v2-two-ifc-e2e.sh"
#define E1_CANARY_RUNNER_PATH \
    "/usr/local/libexec/zhuoyu/bim-lw2-e1-two-ifc-test-runner"
#define E1_RECEIPT_ROOT \
    "/private/var/db/zhuoyu/acceptance/bim-lw2-e1-receipts"
#define E1_EXEC_SNAPSHOT_ROOT \
    "/private/var/db/zhuoyu/acceptance/bim-lw2-e1-exec-snapshots"
#define E1_PROC_ROOT "/proc"
#ifndef E1_FORMAL_STATE_ANCHOR
#define E1_FORMAL_STATE_ANCHOR \
    "/private/var/db/zhuoyu/acceptance/bim-lw2-e1-formal-state"
#endif
#ifndef E1_FORMAL_STATE_ANCHOR_OWNER
#define E1_FORMAL_STATE_ANCHOR_OWNER 0
#endif
#if defined(__APPLE__)
#define E1_TMP_ROOT "/private/tmp"
#else
#define E1_TMP_ROOT "/tmp"
#endif

#define E1_LAUNCH_RECEIPT_FD 7
#define E1_WRAPPER_FD 8
#define E1_EXPORTER_CAPABILITY_FD 9
#define E1_CANARY_CAPABILITY_FD 10
#define E1_RESULT_FD 11
#define E1_CANARY_SCRIPT_FD 12
#define E1_RUN_ROOT_FD 14
#define E1_MAX_RESPONSE (1024U * 1024U)
#define E1_ARTIFACT_COUNT 9U
#define E1_RESULT_PIPE_POST_EXIT_ROUNDS 10U
#define E1_GUARD_FAILURE_ROUNDS 20U

struct artifact_identity {
    const char *name;
    char sha256[65];
    unsigned long long size_bytes;
};

static const char *const E1_ARTIFACT_NAMES[E1_ARTIFACT_COUNT] = {
    "component-index.json",
    "manifest.json",
    "model-metadata.json",
    "model.frag",
    "preview.png",
    "properties.json",
    "quality-report.json",
    "relations.json",
    "thumbnail.png",
};

/*
 * The child receives an explicit allow-list. Caller supplied GIT_DIR,
 * GIT_WORK_TREE, JAVA_TOOL_OPTIONS, JDK_JAVA_OPTIONS and every MAVEN_* value
 * are never inherited. E1 never executes a checkout or Maven after dropping
 * privileges; it only executes the prebuilt, root-owned canary executor.
 */

struct sha256_context {
    uint32_t state[8];
    uint64_t bits;
    unsigned char block[64];
    size_t used;
};

struct file_binding {
    char path[PATH_MAX];
    char sha256[65];
    struct stat info;
    int descriptor;
};

struct executable_snapshot {
    char path[PATH_MAX];
    char sha256[65];
    struct stat info;
    int descriptor;
};

struct launch_options {
    const char *run_id;
    const char *authorization;
    const char *authorization_sha256;
    const char *signed_iam_receipt;
    const char *signed_iam_receipt_sha256;
    const char *e0_receipt;
    const char *e0_receipt_sha256;
    const char *formal_config;
    const char *formal_config_sha256;
    const char *formal_guard;
    const char *formal_guard_sha256;
    const char *formal_snapshot_helper;
    const char *formal_snapshot_helper_sha256;
    const char *expected_git_sha;
};

struct directory_binding {
    char path[PATH_MAX];
    struct stat info;
    int descriptor;
};

struct formal_guard_receipt {
    char receipt_sha256[65];
    char state_sha256[65];
    unsigned long long state_device;
    unsigned long long state_inode;
};

struct formal_guard_result_receipt {
    char receipt_sha256[65];
    char result_sha256[65];
    char status[5];
    char change_state[64];
    unsigned long long result_device;
    unsigned long long result_inode;
};

struct json_span {
    const char *start;
    size_t length;
};

struct formal_file_identity {
    char sha256[65];
    unsigned long long device;
    unsigned long long inode;
    unsigned long long mode;
};

struct descriptor_mapping {
    int source;
    int target;
};

struct worker_identity {
    uid_t uid;
    gid_t gid;
    int inherited_group_count;
};

enum process_scan_phase {
    PROCESS_SCAN_STARTUP,
    PROCESS_SCAN_EXECUTION,
    PROCESS_SCAN_QUIESCE,
    PROCESS_SCAN_POST_CLEANUP,
};

struct process_record {
    pid_t pid;
    pid_t parent_pid;
    uid_t real_uid;
    uid_t effective_uid;
    uid_t saved_uid;
    uid_t filesystem_uid;
    unsigned long long start_time;
};

struct process_scan_result {
    char sha256[65];
    unsigned long long launcher_start_time;
    size_t worker_process_count;
};

#define E1_MAX_REGISTERED_PROCESSES 8192U

struct registered_process_identity {
    pid_t pid;
    unsigned long long start_time;
};

struct process_registry {
    struct registered_process_identity items[E1_MAX_REGISTERED_PROCESSES];
    size_t count;
};

static volatile sig_atomic_t termination_signal = 0;
static volatile sig_atomic_t active_child_pid = -1;
static volatile sig_atomic_t active_child_pgid = -1;
static bool formal_guard_armed = false;
static bool formal_guard_after_attempted = false;
static char formal_guard_run_id[32];
static char formal_guard_bound_path[PATH_MAX];
static char formal_guard_config_path[PATH_MAX];
static char formal_guard_state_path[PATH_MAX];
static char formal_guard_state_sha256[65];
static unsigned long long formal_guard_state_device = 0U;
static unsigned long long formal_guard_state_inode = 0U;
static int formal_guard_descriptor = -1;
static int formal_guard_state_root_descriptor = -1;
static uid_t formal_guard_real_uid = 0;
static gid_t formal_guard_real_gid = 0;
static char formal_guard_expected_sha256[65];
static unsigned long long formal_guard_expected_device = 0U;
static unsigned long long formal_guard_expected_inode = 0U;
static unsigned int formal_guard_expected_mode = 0U;
static char formal_helper_expected_sha256[65];
static unsigned long long formal_helper_expected_device = 0U;
static unsigned long long formal_helper_expected_inode = 0U;
static unsigned int formal_helper_expected_mode = 0U;
static bool formal_guard_last_failure_canonical = false;
static bool run_root_cleanup_armed = false;
static char active_run_root_id[32];
static struct stat active_run_root_info;
static bool process_quiescence_armed = false;
static uid_t active_worker_uid = 0;
static pid_t active_launcher_pid = -1;
static unsigned long long active_launcher_start_time = 0U;
static struct process_registry *active_process_registry = NULL;
static const char *offline_snapshot_root = NULL;
static const char *offline_receipt_root = NULL;
static uid_t offline_root_owner = 0;

static bool run_formal_after(bool require_pass, char output_sha256[65]);
static void cleanup_active_run_root(void);
static bool reap_exited_descendants(void);
static bool quiesce_active_worker_processes(void);
static bool occurs_exactly_once(
    const char *payload,
    const char *fragment
);

static void finalize_armed_failure(void) {
    const bool quiesced = quiesce_active_worker_processes();
    if (quiesced) {
        cleanup_active_run_root();
    }
    if (quiesced && formal_guard_armed && !formal_guard_after_attempted) {
        char ignored_sha256[65];
        (void)run_formal_after(false, ignored_sha256);
    }
}

static const uint32_t SHA256_K[64] = {
    0x428a2f98U, 0x71374491U, 0xb5c0fbcfU, 0xe9b5dba5U,
    0x3956c25bU, 0x59f111f1U, 0x923f82a4U, 0xab1c5ed5U,
    0xd807aa98U, 0x12835b01U, 0x243185beU, 0x550c7dc3U,
    0x72be5d74U, 0x80deb1feU, 0x9bdc06a7U, 0xc19bf174U,
    0xe49b69c1U, 0xefbe4786U, 0x0fc19dc6U, 0x240ca1ccU,
    0x2de92c6fU, 0x4a7484aaU, 0x5cb0a9dcU, 0x76f988daU,
    0x983e5152U, 0xa831c66dU, 0xb00327c8U, 0xbf597fc7U,
    0xc6e00bf3U, 0xd5a79147U, 0x06ca6351U, 0x14292967U,
    0x27b70a85U, 0x2e1b2138U, 0x4d2c6dfcU, 0x53380d13U,
    0x650a7354U, 0x766a0abbU, 0x81c2c92eU, 0x92722c85U,
    0xa2bfe8a1U, 0xa81a664bU, 0xc24b8b70U, 0xc76c51a3U,
    0xd192e819U, 0xd6990624U, 0xf40e3585U, 0x106aa070U,
    0x19a4c116U, 0x1e376c08U, 0x2748774cU, 0x34b0bcb5U,
    0x391c0cb3U, 0x4ed8aa4aU, 0x5b9cca4fU, 0x682e6ff3U,
    0x748f82eeU, 0x78a5636fU, 0x84c87814U, 0x8cc70208U,
    0x90befffaU, 0xa4506cebU, 0xbef9a3f7U, 0xc67178f2U
};

static uint32_t rotate_right(uint32_t value, unsigned int bits) {
    return (value >> bits) | (value << (32U - bits));
}

static void sha256_transform(
    struct sha256_context *context,
    const unsigned char block[64]
) {
    uint32_t words[64];
    for (size_t index = 0; index < 16U; ++index) {
        words[index] = ((uint32_t)block[index * 4U] << 24U)
            | ((uint32_t)block[index * 4U + 1U] << 16U)
            | ((uint32_t)block[index * 4U + 2U] << 8U)
            | (uint32_t)block[index * 4U + 3U];
    }
    for (size_t index = 16U; index < 64U; ++index) {
        const uint32_t s0 = rotate_right(words[index - 15U], 7U)
            ^ rotate_right(words[index - 15U], 18U)
            ^ (words[index - 15U] >> 3U);
        const uint32_t s1 = rotate_right(words[index - 2U], 17U)
            ^ rotate_right(words[index - 2U], 19U)
            ^ (words[index - 2U] >> 10U);
        words[index] = words[index - 16U] + s0
            + words[index - 7U] + s1;
    }
    uint32_t a = context->state[0];
    uint32_t b = context->state[1];
    uint32_t c = context->state[2];
    uint32_t d = context->state[3];
    uint32_t e = context->state[4];
    uint32_t f = context->state[5];
    uint32_t g = context->state[6];
    uint32_t h = context->state[7];
    for (size_t index = 0; index < 64U; ++index) {
        const uint32_t sum1 = rotate_right(e, 6U) ^ rotate_right(e, 11U)
            ^ rotate_right(e, 25U);
        const uint32_t choice = (e & f) ^ ((~e) & g);
        const uint32_t temporary1 = h + sum1 + choice
            + SHA256_K[index] + words[index];
        const uint32_t sum0 = rotate_right(a, 2U) ^ rotate_right(a, 13U)
            ^ rotate_right(a, 22U);
        const uint32_t majority = (a & b) ^ (a & c) ^ (b & c);
        const uint32_t temporary2 = sum0 + majority;
        h = g;
        g = f;
        f = e;
        e = d + temporary1;
        d = c;
        c = b;
        b = a;
        a = temporary1 + temporary2;
    }
    context->state[0] += a;
    context->state[1] += b;
    context->state[2] += c;
    context->state[3] += d;
    context->state[4] += e;
    context->state[5] += f;
    context->state[6] += g;
    context->state[7] += h;
}

static void sha256_init(struct sha256_context *context) {
    static const uint32_t initial[8] = {
        0x6a09e667U, 0xbb67ae85U, 0x3c6ef372U, 0xa54ff53aU,
        0x510e527fU, 0x9b05688cU, 0x1f83d9abU, 0x5be0cd19U
    };
    (void)memcpy(context->state, initial, sizeof(initial));
    context->bits = 0U;
    context->used = 0U;
}

static void sha256_update(
    struct sha256_context *context,
    const void *payload,
    size_t length
) {
    const unsigned char *cursor = payload;
    context->bits += (uint64_t)length * 8U;
    while (length > 0U) {
        const size_t available = sizeof(context->block) - context->used;
        const size_t count = length < available ? length : available;
        (void)memcpy(context->block + context->used, cursor, count);
        context->used += count;
        cursor += count;
        length -= count;
        if (context->used == sizeof(context->block)) {
            sha256_transform(context, context->block);
            context->used = 0U;
        }
    }
}

static void bytes_to_hex(const unsigned char *bytes, size_t length, char *out) {
    static const char digits[] = "0123456789abcdef";
    for (size_t index = 0; index < length; ++index) {
        out[index * 2U] = digits[(bytes[index] >> 4U) & 0x0fU];
        out[index * 2U + 1U] = digits[bytes[index] & 0x0fU];
    }
    out[length * 2U] = '\0';
}

static void sha256_final(struct sha256_context *context, char output[65]) {
    context->block[context->used++] = 0x80U;
    if (context->used > 56U) {
        while (context->used < 64U) {
            context->block[context->used++] = 0U;
        }
        sha256_transform(context, context->block);
        context->used = 0U;
    }
    while (context->used < 56U) {
        context->block[context->used++] = 0U;
    }
    for (size_t index = 0; index < 8U; ++index) {
        context->block[63U - index] =
            (unsigned char)(context->bits >> (index * 8U));
    }
    sha256_transform(context, context->block);
    unsigned char digest[32];
    for (size_t index = 0; index < 8U; ++index) {
        digest[index * 4U] = (unsigned char)(context->state[index] >> 24U);
        digest[index * 4U + 1U] =
            (unsigned char)(context->state[index] >> 16U);
        digest[index * 4U + 2U] =
            (unsigned char)(context->state[index] >> 8U);
        digest[index * 4U + 3U] = (unsigned char)context->state[index];
    }
    bytes_to_hex(digest, sizeof(digest), output);
}

static void sha256_bytes(const void *payload, size_t length, char output[65]) {
    struct sha256_context context;
    sha256_init(&context);
    sha256_update(&context, payload, length);
    sha256_final(&context, output);
}

static bool sha256_fd(int descriptor, char output[65]) {
    unsigned char buffer[64U * 1024U];
    struct sha256_context context;
    if (lseek(descriptor, 0, SEEK_SET) < 0) {
        return false;
    }
    sha256_init(&context);
    for (;;) {
        const ssize_t count = read(descriptor, buffer, sizeof(buffer));
        if (count == 0) {
            break;
        }
        if (count < 0) {
            return false;
        }
        sha256_update(&context, buffer, (size_t)count);
    }
    sha256_final(&context, output);
    return lseek(descriptor, 0, SEEK_SET) >= 0;
}

static void fail_not_provisioned(const char *reason) {
    finalize_armed_failure();
    (void)fprintf(stderr,
        "NOT_PROVISIONED: %s worker=OFF release=NOT_RELEASED\n", reason);
    exit(1);
}

static void fail_closed(const char *reason) {
    finalize_armed_failure();
    (void)fprintf(stderr, "E1 native launcher refused: %s\n", reason);
    exit(1);
}

static void termination_handler(int signal_number) {
    termination_signal = signal_number;
    const pid_t child = (pid_t)active_child_pid;
    const pid_t group = (pid_t)active_child_pgid;
    if (group > 0) {
        (void)kill(-group, signal_number);
    }
    if (child > 0) {
        (void)kill(child, signal_number);
    }
}

static void install_termination_handlers(void) {
    struct sigaction action;
    (void)memset(&action, 0, sizeof(action));
    action.sa_handler = termination_handler;
    (void)sigemptyset(&action.sa_mask);
    action.sa_flags = 0;
    if (sigaction(SIGINT, &action, NULL) != 0
            || sigaction(SIGTERM, &action, NULL) != 0
            || sigaction(SIGHUP, &action, NULL) != 0) {
        fail_closed("termination handlers could not be installed");
    }
}

static bool is_lower_hex(const char *value, size_t length) {
    if (value == NULL || strlen(value) != length) {
        return false;
    }
    for (size_t index = 0; index < length; ++index) {
        const char character = value[index];
        if (!((character >= '0' && character <= '9')
                || (character >= 'a' && character <= 'f'))) {
            return false;
        }
    }
    return true;
}

static bool is_safe_token(const char *value, size_t maximum) {
    const size_t length = value == NULL ? 0U : strlen(value);
    if (length == 0U || length > maximum) {
        return false;
    }
    for (size_t index = 0; index < length; ++index) {
        const char character = value[index];
        if (!((character >= 'a' && character <= 'z')
                || (character >= '0' && character <= '9')
                || character == '-' || character == '_')) {
            return false;
        }
    }
    return true;
}

static bool exact_unique_json_string_field(
    const char *json,
    const char *key,
    const char *expected
) {
    char pattern[160];
    const int pattern_length = snprintf(
        pattern, sizeof(pattern), "\"%s\":\"", key
    );
    if (json == NULL || expected == NULL || pattern_length <= 0
            || (size_t)pattern_length >= sizeof(pattern)) {
        return false;
    }
    const char *field = strstr(json, pattern);
    if (field == NULL || (field != json + 1 && field[-1] != ',')) {
        return false;
    }
    const char *value = field + (size_t)pattern_length;
    const char *end = value;
    while (*end != '\0' && *end != '"') {
        if (*end == '\\' || (unsigned char)*end < 0x20U) {
            return false;
        }
        ++end;
    }
    const size_t expected_length = strlen(expected);
    if (*end != '"' || (size_t)(end - value) != expected_length
            || memcmp(value, expected, expected_length) != 0
            || !(end[1] == ',' || end[1] == '}')
            || strstr(end + 1, pattern) != NULL) {
        return false;
    }
    return true;
}

static bool unique_json_string_value(
    const char *json,
    const char *key,
    char *output,
    size_t capacity
) {
    char pattern[160];
    const int pattern_length = snprintf(
        pattern, sizeof(pattern), "\"%s\":\"", key
    );
    if (json == NULL || output == NULL || capacity == 0U
            || pattern_length <= 0
            || (size_t)pattern_length >= sizeof(pattern)) {
        return false;
    }
    const char *field = strstr(json, pattern);
    if (field == NULL || (field != json + 1 && field[-1] != ','
            && field[-1] != '{')) {
        return false;
    }
    const char *value = field + (size_t)pattern_length;
    const char *end = value;
    while (*end != '\0' && *end != '"') {
        if (*end == '\\' || (unsigned char)*end < 0x20U) {
            return false;
        }
        ++end;
    }
    const size_t length = (size_t)(end - value);
    if (*end != '"' || length == 0U || length >= capacity
            || !(end[1] == ',' || end[1] == '}')
            || strstr(end + 1, pattern) != NULL) {
        return false;
    }
    (void)memcpy(output, value, length);
    output[length] = '\0';
    return true;
}

static bool unique_json_unsigned_value(
    const char *json,
    const char *key,
    unsigned long long *output
) {
    char pattern[160];
    const int pattern_length = snprintf(
        pattern, sizeof(pattern), "\"%s\":", key
    );
    if (json == NULL || output == NULL || pattern_length <= 0
            || (size_t)pattern_length >= sizeof(pattern)) {
        return false;
    }
    const char *field = strstr(json, pattern);
    if (field == NULL || (field != json + 1 && field[-1] != ','
            && field[-1] != '{')) {
        return false;
    }
    const char *value = field + (size_t)pattern_length;
    if (*value < '0' || *value > '9'
            || (*value == '0' && value[1] >= '0' && value[1] <= '9')) {
        return false;
    }
    errno = 0;
    char *end = NULL;
    const unsigned long long parsed = strtoull(value, &end, 10);
    if (errno != 0 || end == value || !(*end == ',' || *end == '}')
            || strstr(end, pattern) != NULL) {
        return false;
    }
    *output = parsed;
    return true;
}

static bool exact_unique_json_unsigned_field(
    const char *json,
    const char *key,
    unsigned long long expected
) {
    unsigned long long actual = 0U;
    return unique_json_unsigned_value(json, key, &actual)
        && actual == expected;
}

static bool exact_unique_json_boolean_field(
    const char *json,
    const char *key,
    bool expected
) {
    char pattern[176];
    const int pattern_length = snprintf(
        pattern, sizeof(pattern), "\"%s\":%s",
        key, expected ? "true" : "false"
    );
    if (json == NULL || pattern_length <= 0
            || (size_t)pattern_length >= sizeof(pattern)) {
        return false;
    }
    const char *field = strstr(json, pattern);
    if (field == NULL || (field != json + 1 && field[-1] != ','
            && field[-1] != '{')) {
        return false;
    }
    const char *end = field + (size_t)pattern_length;
    return (*end == ',' || *end == '}')
        && strstr(end, pattern) == NULL;
}

static const char *skip_strict_json_value(const char *cursor, unsigned depth);

static const char *skip_strict_json_string(const char *cursor) {
    if (cursor == NULL || *cursor != '"') return NULL;
    ++cursor;
    while (*cursor != '\0') {
        const unsigned char value = (unsigned char)*cursor++;
        if (value == '"') return cursor;
        if (value < 0x20U) return NULL;
        if (value != '\\') continue;
        const char escape = *cursor++;
        if (escape == '"' || escape == '\\' || escape == '/'
                || escape == 'b' || escape == 'f' || escape == 'n'
                || escape == 'r' || escape == 't') {
            continue;
        }
        if (escape != 'u') return NULL;
        for (unsigned index = 0U; index < 4U; ++index) {
            const char digit = *cursor++;
            if (!((digit >= '0' && digit <= '9')
                    || (digit >= 'a' && digit <= 'f')
                    || (digit >= 'A' && digit <= 'F'))) {
                return NULL;
            }
        }
    }
    return NULL;
}

static const char *skip_strict_json_number(const char *cursor) {
    if (*cursor == '-') ++cursor;
    if (*cursor == '0') {
        ++cursor;
    } else {
        if (*cursor < '1' || *cursor > '9') return NULL;
        do { ++cursor; } while (*cursor >= '0' && *cursor <= '9');
    }
    if (*cursor == '.') {
        ++cursor;
        if (*cursor < '0' || *cursor > '9') return NULL;
        do { ++cursor; } while (*cursor >= '0' && *cursor <= '9');
    }
    if (*cursor == 'e' || *cursor == 'E') {
        ++cursor;
        if (*cursor == '+' || *cursor == '-') ++cursor;
        if (*cursor < '0' || *cursor > '9') return NULL;
        do { ++cursor; } while (*cursor >= '0' && *cursor <= '9');
    }
    return cursor;
}

static const char *skip_strict_json_value(const char *cursor, unsigned depth) {
    if (cursor == NULL || depth > 64U) return NULL;
    if (*cursor == '"') return skip_strict_json_string(cursor);
    if (*cursor == '-' || (*cursor >= '0' && *cursor <= '9')) {
        return skip_strict_json_number(cursor);
    }
    if (strncmp(cursor, "true", 4U) == 0) return cursor + 4U;
    if (strncmp(cursor, "false", 5U) == 0) return cursor + 5U;
    if (strncmp(cursor, "null", 4U) == 0) return cursor + 4U;
    if (*cursor == '[') {
        ++cursor;
        if (*cursor == ']') return cursor + 1U;
        for (;;) {
            cursor = skip_strict_json_value(cursor, depth + 1U);
            if (cursor == NULL) return NULL;
            if (*cursor == ']') return cursor + 1U;
            if (*cursor++ != ',') return NULL;
        }
    }
    if (*cursor == '{') {
        ++cursor;
        if (*cursor == '}') return cursor + 1U;
        for (;;) {
            cursor = skip_strict_json_string(cursor);
            if (cursor == NULL || *cursor++ != ':') return NULL;
            cursor = skip_strict_json_value(cursor, depth + 1U);
            if (cursor == NULL) return NULL;
            if (*cursor == '}') return cursor + 1U;
            if (*cursor++ != ',') return NULL;
        }
    }
    return NULL;
}

static bool exact_top_level_json_string_field(
    const char *json,
    const char *expected_key,
    const char *expected_value
) {
    char keys[64][96];
    size_t key_count = 0U;
    unsigned matches = 0U;
    const char *cursor = json;
    if (cursor == NULL || expected_key == NULL || expected_value == NULL
            || *cursor++ != '{' || *cursor == '}') {
        return false;
    }
    for (;;) {
        if (*cursor++ != '"') return false;
        const char *key_start = cursor;
        while (*cursor != '\0' && *cursor != '"') {
            if (*cursor == '\\' || (unsigned char)*cursor < 0x20U) {
                return false;
            }
            ++cursor;
        }
        const size_t key_length = (size_t)(cursor - key_start);
        if (*cursor++ != '"' || key_length == 0U
                || key_length >= sizeof(keys[0])
                || key_count >= sizeof(keys) / sizeof(keys[0])
                || *cursor++ != ':') {
            return false;
        }
        for (size_t index = 0U; index < key_count; ++index) {
            if (strlen(keys[index]) == key_length
                    && memcmp(keys[index], key_start, key_length) == 0) {
                return false;
            }
        }
        (void)memcpy(keys[key_count], key_start, key_length);
        keys[key_count++][key_length] = '\0';
        if (strlen(expected_key) == key_length
                && memcmp(expected_key, key_start, key_length) == 0) {
            const char *value_start = cursor;
            const char *value_end = skip_strict_json_string(value_start);
            if (value_end == NULL) return false;
            const size_t expected_length = strlen(expected_value);
            if (value_start[0] != '"'
                    || (size_t)(value_end - value_start) != expected_length + 2U
                    || memcmp(value_start + 1U, expected_value,
                        expected_length) != 0) {
                return false;
            }
            ++matches;
            cursor = value_end;
        } else {
            cursor = skip_strict_json_value(cursor, 1U);
            if (cursor == NULL) return false;
        }
        if (*cursor == '}') {
            ++cursor;
            return *cursor == '\0' && matches == 1U;
        }
        if (*cursor++ != ',') return false;
    }
}

static bool strict_top_level_json_field_span(
    const char *json,
    const char *expected_key,
    struct json_span *span,
    size_t *top_level_key_count
) {
    char keys[64][96];
    size_t key_count = 0U;
    unsigned matches = 0U;
    const char *cursor = json;
    struct json_span found = {0};
    if (cursor == NULL || expected_key == NULL || span == NULL
            || *cursor++ != '{' || *cursor == '}') {
        return false;
    }
    for (;;) {
        if (*cursor++ != '"') return false;
        const char *key_start = cursor;
        while (*cursor != '\0' && *cursor != '"') {
            if (*cursor == '\\' || (unsigned char)*cursor < 0x20U) {
                return false;
            }
            ++cursor;
        }
        const size_t key_length = (size_t)(cursor - key_start);
        if (*cursor++ != '"' || key_length == 0U
                || key_length >= sizeof(keys[0])
                || key_count >= sizeof(keys) / sizeof(keys[0])
                || *cursor++ != ':') {
            return false;
        }
        for (size_t index = 0U; index < key_count; ++index) {
            if (strlen(keys[index]) == key_length
                    && memcmp(keys[index], key_start, key_length) == 0) {
                return false;
            }
        }
        (void)memcpy(keys[key_count], key_start, key_length);
        keys[key_count++][key_length] = '\0';
        const char *value_start = cursor;
        cursor = skip_strict_json_value(cursor, 1U);
        if (cursor == NULL) return false;
        if (strlen(expected_key) == key_length
                && memcmp(expected_key, key_start, key_length) == 0) {
            found.start = value_start;
            found.length = (size_t)(cursor - value_start);
            ++matches;
        }
        if (*cursor == '}') {
            ++cursor;
            if (*cursor != '\0' || matches != 1U) return false;
            *span = found;
            if (top_level_key_count != NULL) {
                *top_level_key_count = key_count;
            }
            return true;
        }
        if (*cursor++ != ',') return false;
    }
}

static bool json_span_equals(
    const struct json_span *span,
    const char *literal
) {
    return span != NULL && literal != NULL
        && span->length == strlen(literal)
        && memcmp(span->start, literal, span->length) == 0;
}

static bool strict_top_level_json_string_value(
    const char *json,
    const char *key,
    char *output,
    size_t capacity,
    size_t *key_count
) {
    struct json_span span;
    if (!strict_top_level_json_field_span(json, key, &span, key_count)
            || span.length < 2U || span.start[0] != '"'
            || span.start[span.length - 1U] != '"'
            || span.length - 1U > capacity) {
        return false;
    }
    for (size_t index = 1U; index + 1U < span.length; ++index) {
        if (span.start[index] == '\\'
                || (unsigned char)span.start[index] < 0x20U) {
            return false;
        }
    }
    (void)memcpy(output, span.start + 1U, span.length - 2U);
    output[span.length - 2U] = '\0';
    return true;
}

static bool consume_span_literal(
    const char **cursor,
    const char *end,
    const char *literal
) {
    const size_t length = strlen(literal);
    if (cursor == NULL || *cursor == NULL
            || (size_t)(end - *cursor) < length
            || memcmp(*cursor, literal, length) != 0) {
        return false;
    }
    *cursor += length;
    return true;
}

static bool parse_span_unsigned(
    const char **cursor,
    const char *end,
    unsigned long long *output
) {
    if (cursor == NULL || *cursor == NULL || *cursor >= end
            || **cursor < '0' || **cursor > '9'
            || (**cursor == '0' && *cursor + 1U < end
                && (*cursor)[1] >= '0' && (*cursor)[1] <= '9')) {
        return false;
    }
    errno = 0;
    char *parsed_end = NULL;
    const unsigned long long value = strtoull(*cursor, &parsed_end, 10);
    if (errno != 0 || parsed_end == *cursor || parsed_end > end) {
        return false;
    }
    *cursor = parsed_end;
    *output = value;
    return true;
}

static bool parse_span_string(
    const char **cursor,
    const char *end,
    char *output,
    size_t capacity
) {
    if (cursor == NULL || *cursor == NULL || *cursor >= end
            || **cursor != '"') {
        return false;
    }
    const char *start = ++(*cursor);
    while (*cursor < end && **cursor != '"') {
        if (**cursor == '\\' || (unsigned char)**cursor < 0x20U) {
            return false;
        }
        ++(*cursor);
    }
    const size_t length = (size_t)(*cursor - start);
    if (*cursor >= end || length == 0U || length >= capacity) return false;
    (void)memcpy(output, start, length);
    output[length] = '\0';
    ++(*cursor);
    return true;
}

static bool parse_formal_file_identity(
    const struct json_span *span,
    struct formal_file_identity *identity
) {
    if (span == NULL || identity == NULL) return false;
    const char *cursor = span->start;
    const char *end = span->start + span->length;
    return consume_span_literal(&cursor, end, "{\"device\":")
        && parse_span_unsigned(&cursor, end, &identity->device)
        && consume_span_literal(&cursor, end, ",\"inode\":")
        && parse_span_unsigned(&cursor, end, &identity->inode)
        && consume_span_literal(&cursor, end, ",\"mode\":")
        && parse_span_unsigned(&cursor, end, &identity->mode)
        && consume_span_literal(&cursor, end, ",\"sha256\":")
        && parse_span_string(
            &cursor, end, identity->sha256, sizeof(identity->sha256))
        && consume_span_literal(&cursor, end, "}")
        && cursor == end
        && identity->device > 0U && identity->inode > 0U
        && identity->mode > 0U && identity->mode <= 07777U
        && is_lower_hex(identity->sha256, 64U);
}

static bool validate_changed_scopes(
    const struct json_span *span,
    bool expect_empty
) {
    static const char *const allowed[] = {
        "APP", "DATABASE", "MINIO", "WORKER", "PYTHON_RUNTIME",
        "GUARD", "SNAPSHOT_HELPER", "SNAPSHOT_CONFIG",
        "SNAPSHOT_CAPTURE", "SNAPSHOT_HELPER_OR_CONFIG"
    };
    if (span == NULL || span->length < 2U || span->start[0] != '['
            || span->start[span->length - 1U] != ']') {
        return false;
    }
    const char *cursor = span->start + 1U;
    const char *end = span->start + span->length - 1U;
    if (cursor == end) return expect_empty;
    if (expect_empty) return false;
    bool seen[sizeof(allowed) / sizeof(allowed[0])] = {false};
    size_t count = 0U;
    while (cursor < end) {
        char value[64];
        if (!parse_span_string(&cursor, end, value, sizeof(value))) return false;
        size_t match = sizeof(allowed) / sizeof(allowed[0]);
        for (size_t index = 0U;
                index < sizeof(allowed) / sizeof(allowed[0]); ++index) {
            if (strcmp(value, allowed[index]) == 0) {
                match = index;
                break;
            }
        }
        if (match == sizeof(allowed) / sizeof(allowed[0]) || seen[match]) {
            return false;
        }
        seen[match] = true;
        ++count;
        if (cursor == end) break;
        if (*cursor++ != ',') return false;
    }
    return count > 0U;
}

static bool valid_change_state(const char *value, bool pass) {
    if (pass) return strcmp(value, "FINAL_STATE_UNCHANGED") == 0;
    return strcmp(value, "UNKNOWN_ORIGIN") == 0
        || strcmp(value, "FINGERPRINT_SOURCE_CHANGED") == 0
        || strcmp(value, "FINGERPRINT_CAPTURE_FAILED") == 0
        || strcmp(value, "GUARD_EXECUTION_FAILED") == 0;
}

static bool formal_identity_equals(
    const struct formal_file_identity *identity,
    const char *sha256,
    unsigned long long device,
    unsigned long long inode,
    unsigned int mode
) {
    return identity != NULL && sha256 != NULL
        && strcmp(identity->sha256, sha256) == 0
        && identity->device == device
        && identity->inode == inode
        && identity->mode == mode;
}

static bool json_span_is_hex_string_or_null(
    const struct json_span *span,
    bool allow_null
) {
    if (allow_null && json_span_equals(span, "null")) return true;
    if (span == NULL || span->length != 66U || span->start[0] != '"'
            || span->start[65] != '"') {
        return false;
    }
    char digest[65];
    (void)memcpy(digest, span->start + 1U, 64U);
    digest[64] = '\0';
    return is_lower_hex(digest, 64U);
}

static bool json_span_is_nonempty_string(const struct json_span *span) {
    if (span == NULL || span->length < 3U || span->start[0] != '"'
            || span->start[span->length - 1U] != '"') {
        return false;
    }
    for (size_t index = 1U; index + 1U < span->length; ++index) {
        if (span->start[index] == '\\'
                || (unsigned char)span->start[index] < 0x20U) {
            return false;
        }
    }
    return true;
}

static bool configured_digest(const char *value) {
    return strcmp(value, "UNCONFIGURED") != 0 && is_lower_hex(value, 64U);
}

static bool is_safe_canonical_absolute_path(const char *value) {
    const size_t length = value == NULL ? 0U : strlen(value);
    if (length <= 1U || length >= PATH_MAX || value[0] != '/'
            || value[length - 1U] == '/') {
        return false;
    }
    size_t component_start = 1U;
    for (size_t index = 1U; index <= length; ++index) {
        const unsigned char character = (unsigned char)value[index];
        if (character == '/' || character == '\0') {
            const size_t component_length = index - component_start;
            if (component_length == 0U
                    || (component_length == 1U
                        && value[component_start] == '.')
                    || (component_length == 2U
                        && value[component_start] == '.'
                        && value[component_start + 1U] == '.')) {
                return false;
            }
            component_start = index + 1U;
            continue;
        }
        if (!((character >= 'a' && character <= 'z')
                || (character >= 'A' && character <= 'Z')
                || (character >= '0' && character <= '9')
                || character == '.' || character == '_'
                || character == '-')) {
            return false;
        }
    }
    return true;
}

static bool configured_worker_identity(void) {
    const size_t shell_length = strlen(E1_WORKER_SHELL);
    const bool safe_home = is_safe_canonical_absolute_path(E1_WORKER_HOME);
    const bool safe_shell = shell_length > strlen("/nologin")
        && is_safe_canonical_absolute_path(E1_WORKER_SHELL)
        && strcmp(
            &E1_WORKER_SHELL[shell_length - strlen("/nologin")],
            "/nologin"
        ) == 0;
    return strcmp(E1_WORKER_ACCOUNT, "UNCONFIGURED") != 0
        && is_safe_token(E1_WORKER_ACCOUNT, 32U)
        && (uid_t)E1_WORKER_UID > 0
        && (gid_t)E1_WORKER_GID > 0
        && safe_home && safe_shell;
}

static bool bind_dedicated_worker_identity(struct worker_identity *identity) {
#if defined(__linux__)
    if (identity == NULL || !configured_worker_identity()) return false;
    char name_buffer[16384];
    char uid_buffer[16384];
    char group_buffer[16384];
    struct passwd by_name;
    struct passwd by_uid;
    struct group primary_group;
    struct passwd *name_result = NULL;
    struct passwd *uid_result = NULL;
    struct group *group_result = NULL;
    const int group_count = getgroups(0, NULL);
    gid_t account_groups[256];
    int account_group_count = (int)(
        sizeof(account_groups) / sizeof(account_groups[0])
    );
    if (group_count != 0
            || getpwnam_r(
                E1_WORKER_ACCOUNT, &by_name, name_buffer,
                sizeof(name_buffer), &name_result) != 0
            || name_result == NULL
            || getpwuid_r(
                (uid_t)E1_WORKER_UID, &by_uid, uid_buffer,
                sizeof(uid_buffer), &uid_result) != 0
            || uid_result == NULL
            || getgrgid_r(
                (gid_t)E1_WORKER_GID, &primary_group, group_buffer,
                sizeof(group_buffer), &group_result) != 0
            || group_result == NULL
            || by_name.pw_name == NULL || by_uid.pw_name == NULL
            || by_name.pw_dir == NULL || by_uid.pw_dir == NULL
            || by_name.pw_shell == NULL || by_uid.pw_shell == NULL
            || primary_group.gr_gid != (gid_t)E1_WORKER_GID
            || strcmp(by_name.pw_name, E1_WORKER_ACCOUNT) != 0
            || strcmp(by_uid.pw_name, E1_WORKER_ACCOUNT) != 0
            || by_name.pw_uid != (uid_t)E1_WORKER_UID
            || by_uid.pw_uid != (uid_t)E1_WORKER_UID
            || by_name.pw_gid != (gid_t)E1_WORKER_GID
            || by_uid.pw_gid != (gid_t)E1_WORKER_GID
            || getgrouplist(
                E1_WORKER_ACCOUNT, (gid_t)E1_WORKER_GID,
                account_groups, &account_group_count) < 0
            || account_group_count != 1
            || account_groups[0] != (gid_t)E1_WORKER_GID
            || strcmp(by_name.pw_dir, E1_WORKER_HOME) != 0
            || strcmp(by_uid.pw_dir, E1_WORKER_HOME) != 0
            || strcmp(by_name.pw_shell, E1_WORKER_SHELL) != 0
            || strcmp(by_uid.pw_shell, E1_WORKER_SHELL) != 0
            || getuid() != (uid_t)E1_WORKER_UID
            || getgid() != (gid_t)E1_WORKER_GID
            || getegid() != (gid_t)E1_WORKER_GID) {
        return false;
    }
    identity->uid = by_name.pw_uid;
    identity->gid = by_name.pw_gid;
    identity->inherited_group_count = group_count;
    return true;
#else
    (void)identity;
    return false;
#endif
}

static bool permanently_drop_privileges(uid_t uid, gid_t gid) {
    bool cleared_supplementary_groups = false;
    if (geteuid() == 0) {
        if (setgroups(0, NULL) != 0
                || setgid(gid) != 0
                || setuid(uid) != 0) {
            return false;
        }
        cleared_supplementary_groups = true;
    }
    return getuid() == uid && geteuid() == uid
        && getgid() == gid && getegid() == gid
        && (!cleared_supplementary_groups || getgroups(0, NULL) == 0);
}

static bool read_proc_text(int directory_fd, const char *name,
    char *output, size_t capacity) {
    const int descriptor = openat(
        directory_fd, name, O_RDONLY | O_NOFOLLOW
    );
    if (descriptor < 0) return false;
    size_t used = 0U;
    bool valid = true;
    while (used + 1U < capacity) {
        const ssize_t count = read(
            descriptor, output + used, capacity - used - 1U
        );
        if (count == 0) break;
        if (count < 0) {
            if (errno == EINTR) continue;
            valid = false;
            break;
        }
        used += (size_t)count;
    }
    if (valid && used + 1U == capacity) {
        char extra;
        valid = read(descriptor, &extra, 1U) == 0;
    }
    output[used] = '\0';
    if (close(descriptor) != 0) valid = false;
    return valid && used > 0U;
}

static bool line_tail_is_space(const char *cursor) {
    while (*cursor != '\0') {
        if (*cursor != ' ' && *cursor != '\t' && *cursor != '\r') {
            return false;
        }
        ++cursor;
    }
    return true;
}

static bool parse_proc_status(
    char *status,
    struct process_record *record
) {
    bool found_uid = false;
    bool found_parent = false;
    char *cursor = status;
    while (*cursor != '\0') {
        char *line_end = strchr(cursor, '\n');
        if (line_end != NULL) *line_end = '\0';
        if (strncmp(cursor, "Uid:", 4U) == 0) {
            unsigned long long values[4];
            int consumed = 0;
            if (found_uid || sscanf(
                    cursor, "Uid: %llu %llu %llu %llu %n",
                    &values[0], &values[1], &values[2], &values[3],
                    &consumed) != 4
                    || !line_tail_is_space(cursor + consumed)
                    || values[0] > UINT32_MAX || values[1] > UINT32_MAX
                    || values[2] > UINT32_MAX || values[3] > UINT32_MAX) {
                return false;
            }
            record->real_uid = (uid_t)values[0];
            record->effective_uid = (uid_t)values[1];
            record->saved_uid = (uid_t)values[2];
            record->filesystem_uid = (uid_t)values[3];
            found_uid = true;
        } else if (strncmp(cursor, "PPid:", 5U) == 0) {
            long long parent = -1;
            int consumed = 0;
            if (found_parent || sscanf(
                    cursor, "PPid: %lld %n", &parent, &consumed) != 1
                    || parent < 0 || parent > INT_MAX
                    || !line_tail_is_space(cursor + consumed)) {
                return false;
            }
            record->parent_pid = (pid_t)parent;
            found_parent = true;
        }
        if (line_end == NULL) break;
        cursor = line_end + 1U;
    }
    return found_uid && found_parent;
}

static bool parse_proc_stat(
    const char *stat_payload,
    pid_t expected_pid,
    pid_t *parent_pid,
    unsigned long long *start_time
) {
    errno = 0;
    char *pid_end = NULL;
    const long parsed_pid = strtol(stat_payload, &pid_end, 10);
    const char *close = strrchr(stat_payload, ')');
    if (errno != 0 || pid_end == stat_payload || parsed_pid != expected_pid
            || pid_end == NULL || *pid_end != ' ' || pid_end[1] != '('
            || close == NULL || close <= pid_end + 1U
            || close[1] != ' ' || close[2] == '\0' || close[3] != ' ') {
        return false;
    }
    const char *cursor = close + 4U;
    long long parsed_parent = -1;
    unsigned long long parsed_start = 0U;
    for (int field = 4; field <= 22; ++field) {
        while (*cursor == ' ') ++cursor;
        if (*cursor == '\0') return false;
        errno = 0;
        char *end = NULL;
        const long long value = strtoll(cursor, &end, 10);
        if (errno != 0 || end == cursor
                || (*end != ' ' && *end != '\0')) {
            return false;
        }
        if (field == 4) parsed_parent = value;
        if (field == 22) {
            if (value <= 0) return false;
            parsed_start = (unsigned long long)value;
        }
        cursor = end;
    }
    if (parsed_parent < 0 || parsed_parent > INT_MAX) return false;
    *parent_pid = (pid_t)parsed_parent;
    *start_time = parsed_start;
    return true;
}

enum process_record_read_state {
    PROCESS_RECORD_OK,
    PROCESS_RECORD_GONE,
    PROCESS_RECORD_INVALID,
};

static enum process_record_read_state read_process_record(
    int proc_root_fd,
    const char *name,
    pid_t pid,
    struct process_record *record
) {
    struct stat path_info;
    if (fstatat(
            proc_root_fd, name, &path_info, AT_SYMLINK_NOFOLLOW) != 0) {
        return errno == ENOENT
            ? PROCESS_RECORD_GONE : PROCESS_RECORD_INVALID;
    }
    if (!S_ISDIR(path_info.st_mode)) return PROCESS_RECORD_INVALID;
    const int process_fd = openat(
        proc_root_fd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    if (process_fd < 0) {
        return errno == ENOENT
            ? PROCESS_RECORD_GONE : PROCESS_RECORD_INVALID;
    }
    struct stat opened_info;
    char first_stat[8192];
    char status[65536];
    char second_stat[8192];
    struct process_record first = {.pid = pid};
    struct process_record second = {.pid = pid};
    const bool valid = fstat(process_fd, &opened_info) == 0
        && opened_info.st_dev == path_info.st_dev
        && opened_info.st_ino == path_info.st_ino
        && read_proc_text(process_fd, "stat", first_stat, sizeof(first_stat))
        && read_proc_text(process_fd, "status", status, sizeof(status))
        && read_proc_text(process_fd, "stat", second_stat, sizeof(second_stat))
        && parse_proc_status(status, &first)
        && parse_proc_stat(
            first_stat, pid, &first.parent_pid, &first.start_time)
        && parse_proc_stat(
            second_stat, pid, &second.parent_pid, &second.start_time)
        && first.parent_pid == second.parent_pid
        && first.start_time == second.start_time;
    (void)close(process_fd);
    if (!valid) {
        struct stat still_present;
        return fstatat(
                proc_root_fd, name, &still_present,
                AT_SYMLINK_NOFOLLOW) != 0 && errno == ENOENT
            ? PROCESS_RECORD_GONE : PROCESS_RECORD_INVALID;
    }
    *record = first;
    return PROCESS_RECORD_OK;
}

static int compare_process_record(const void *left, const void *right) {
    const struct process_record *a = left;
    const struct process_record *b = right;
    return a->pid < b->pid ? -1 : (a->pid > b->pid ? 1 : 0);
}

static const struct process_record *find_process_record(
    const struct process_record *records,
    size_t count,
    pid_t pid
) {
    size_t low = 0U;
    size_t high = count;
    while (low < high) {
        const size_t middle = low + (high - low) / 2U;
        if (records[middle].pid == pid) return &records[middle];
        if (records[middle].pid < pid) low = middle + 1U;
        else high = middle;
    }
    return NULL;
}

static bool process_has_worker_uid(
    const struct process_record *record,
    uid_t worker_uid
) {
    return record->real_uid == worker_uid
        || record->effective_uid == worker_uid
        || record->saved_uid == worker_uid
        || record->filesystem_uid == worker_uid;
}

static bool process_descends_from_launcher(
    const struct process_record *records,
    size_t count,
    const struct process_record *record,
    pid_t launcher_pid
) {
    pid_t current = record->pid;
    for (size_t depth = 0U; depth <= count; ++depth) {
        if (current == launcher_pid) return true;
        const struct process_record *node = find_process_record(
            records, count, current
        );
        if (node == NULL || node->parent_pid <= 0
                || node->parent_pid == current) {
            return false;
        }
        current = node->parent_pid;
    }
    return false;
}

static bool register_process_identity(
    struct process_registry *registry,
    const struct process_record *record
) {
    if (registry == NULL) return true;
    for (size_t index = 0U; index < registry->count; ++index) {
        if (registry->items[index].pid == record->pid) {
            return registry->items[index].start_time == record->start_time;
        }
    }
    if (registry->count >= E1_MAX_REGISTERED_PROCESSES) return false;
    registry->items[registry->count++] = (struct registered_process_identity){
        .pid = record->pid,
        .start_time = record->start_time,
    };
    return true;
}

static bool scan_worker_processes(
    const char *proc_root,
    bool real_proc,
    uid_t worker_uid,
    pid_t launcher_pid,
    unsigned long long expected_launcher_start,
    enum process_scan_phase phase,
    struct process_registry *registry,
    struct process_scan_result *result
) {
    if (proc_root == NULL || result == NULL || worker_uid == 0
            || launcher_pid <= 0
            || (real_proc && strcmp(proc_root, E1_PROC_ROOT) != 0)) {
        return false;
    }
    const int proc_root_fd = open(
        proc_root, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    struct stat proc_info;
    if (proc_root_fd < 0 || fstat(proc_root_fd, &proc_info) != 0
            || !S_ISDIR(proc_info.st_mode)
            || (real_proc && proc_info.st_uid != 0)) {
        if (proc_root_fd >= 0) (void)close(proc_root_fd);
        return false;
    }
    const int scan_fd = dup(proc_root_fd);
    DIR *directory = scan_fd < 0 ? NULL : fdopendir(scan_fd);
    const size_t capacity = 32768U;
    struct process_record *records = calloc(capacity, sizeof(*records));
    size_t count = 0U;
    bool valid = directory != NULL && records != NULL;
    struct dirent *entry;
    while (valid && (entry = readdir(directory)) != NULL) {
        const char *name = entry->d_name;
        if (name[0] < '0' || name[0] > '9') continue;
        errno = 0;
        char *end = NULL;
        const long parsed = strtol(name, &end, 10);
        if (errno != 0 || end == name || *end != '\0'
                || parsed <= 0 || parsed > INT_MAX
                || (name[0] == '0' && name[1] != '\0')
                || count >= capacity) {
            valid = false;
            break;
        }
        struct process_record record;
        const enum process_record_read_state read_state = read_process_record(
            proc_root_fd, name, (pid_t)parsed, &record
        );
        if (read_state == PROCESS_RECORD_GONE) continue;
        if (read_state != PROCESS_RECORD_OK) {
            valid = false;
            break;
        }
        records[count++] = record;
    }
    if (directory != NULL && closedir(directory) != 0) valid = false;
    else if (directory == NULL && scan_fd >= 0) (void)close(scan_fd);
    (void)close(proc_root_fd);
    if (!valid) {
        free(records);
        return false;
    }
    qsort(records, count, sizeof(*records), compare_process_record);
    const struct process_record *launcher = find_process_record(
        records, count, launcher_pid
    );
    if (launcher == NULL || !process_has_worker_uid(launcher, worker_uid)
            || (expected_launcher_start != 0U
                && launcher->start_time != expected_launcher_start)) {
        free(records);
        return false;
    }
    size_t worker_count = 0U;
    struct sha256_context digest;
    sha256_init(&digest);
    static const char prefix[] = "BIM_LW2_E1_PROCESS_SCAN_V1\n";
    sha256_update(&digest, prefix, sizeof(prefix) - 1U);
    for (size_t index = 0U; index < count; ++index) {
        const struct process_record *record = &records[index];
        const bool has_worker_uid = process_has_worker_uid(
            record, worker_uid
        );
        const bool launcher_ancestry = process_descends_from_launcher(
            records, count, record, launcher_pid
        );
        if (has_worker_uid && !launcher_ancestry) {
            free(records);
            return false;
        }
        if (!launcher_ancestry) continue;
        if ((phase == PROCESS_SCAN_STARTUP
                || phase == PROCESS_SCAN_POST_CLEANUP)
                && record->pid != launcher_pid) {
            free(records);
            return false;
        }
        ++worker_count;
        if (!register_process_identity(registry, record)) {
            free(records);
            return false;
        }
        char line[256];
        const int length = snprintf(
            line, sizeof(line), "%lld:%lld:%llu:%llu:%llu:%llu:%llu\n",
            (long long)record->pid, (long long)record->parent_pid,
            (unsigned long long)record->real_uid,
            (unsigned long long)record->effective_uid,
            (unsigned long long)record->saved_uid,
            (unsigned long long)record->filesystem_uid,
            record->start_time
        );
        if (length <= 0 || (size_t)length >= sizeof(line)) {
            free(records);
            return false;
        }
        sha256_update(&digest, line, (size_t)length);
    }
    sha256_final(&digest, result->sha256);
    result->launcher_start_time = launcher->start_time;
    result->worker_process_count = worker_count;
    free(records);
    return worker_count >= 1U;
}

enum exact_process_state {
    EXACT_PROCESS_ALIVE,
    EXACT_PROCESS_GONE,
    EXACT_PROCESS_INVALID,
};

static enum exact_process_state open_exact_process_pidfd(
    pid_t pid,
    unsigned long long expected_start_time,
    int *pidfd
) {
#if defined(__linux__)
    if (pid <= 0 || expected_start_time == 0U || pidfd == NULL) {
        return EXACT_PROCESS_INVALID;
    }
    const long opened = syscall(SYS_pidfd_open, pid, 0U);
    if (opened < 0) {
        return errno == ESRCH
            ? EXACT_PROCESS_GONE : EXACT_PROCESS_INVALID;
    }
    if (opened > INT_MAX) {
        (void)close((int)opened);
        return EXACT_PROCESS_INVALID;
    }
    const int proc_root_fd = open(
        E1_PROC_ROOT, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    char name[32];
    const int name_length = snprintf(name, sizeof(name), "%lld", (long long)pid);
    struct process_record record;
    const enum process_record_read_state read_state = proc_root_fd < 0
            || name_length <= 0 || (size_t)name_length >= sizeof(name)
        ? PROCESS_RECORD_INVALID
        : read_process_record(proc_root_fd, name, pid, &record);
    if (proc_root_fd >= 0) (void)close(proc_root_fd);
    if (read_state == PROCESS_RECORD_GONE) {
        (void)close((int)opened);
        return EXACT_PROCESS_GONE;
    }
    if (read_state != PROCESS_RECORD_OK
            || record.start_time != expected_start_time) {
        (void)close((int)opened);
        return EXACT_PROCESS_INVALID;
    }
    *pidfd = (int)opened;
    return EXACT_PROCESS_ALIVE;
#else
    (void)pid;
    (void)expected_start_time;
    (void)pidfd;
    return EXACT_PROCESS_INVALID;
#endif
}

static bool signal_registered_worker_processes(
    const struct process_registry *registry,
    uid_t worker_uid,
    pid_t launcher_pid,
    unsigned long long launcher_start_time,
    int signal_number
) {
    if (registry == NULL || worker_uid == 0 || launcher_pid <= 0
            || launcher_start_time == 0U
            || !(signal_number == SIGTERM || signal_number == SIGKILL)) {
        return false;
    }
    for (size_t index = 0U; index < registry->count; ++index) {
        const struct registered_process_identity identity =
            registry->items[index];
        if (identity.pid == launcher_pid
                && identity.start_time == launcher_start_time) {
            continue;
        }
        int pidfd = -1;
        const enum exact_process_state state = open_exact_process_pidfd(
            identity.pid, identity.start_time, &pidfd
        );
        if (state == EXACT_PROCESS_GONE) continue;
        if (state != EXACT_PROCESS_ALIVE) return false;
#if defined(__linux__)
        const bool signalled = syscall(
            SYS_pidfd_send_signal, pidfd, signal_number, NULL, 0U
        ) == 0 || errno == ESRCH;
#else
        const bool signalled = false;
#endif
        (void)close(pidfd);
        if (!signalled) return false;
    }
    return true;
}

static bool worker_processes_are_quiescent(
    uid_t worker_uid,
    pid_t launcher_pid,
    unsigned long long launcher_start_time,
    struct process_registry *registry,
    bool *quiescent
) {
    struct process_scan_result scan;
    if (!scan_worker_processes(
            E1_PROC_ROOT, true, worker_uid, launcher_pid,
            launcher_start_time, PROCESS_SCAN_QUIESCE, registry, &scan)) {
        return false;
    }
    *quiescent = scan.worker_process_count == 1U;
    return true;
}

static bool wait_for_worker_quiescence(
    uid_t worker_uid,
    pid_t launcher_pid,
    unsigned long long launcher_start_time,
    struct process_registry *registry,
    int signal_number,
    unsigned int rounds
) {
    const struct timespec interval = {
        .tv_sec = 0,
        .tv_nsec = 100000000L,
    };
    for (unsigned int round = 0U; round < rounds; ++round) {
        bool quiescent = false;
        if (!reap_exited_descendants()
                || !worker_processes_are_quiescent(
                    worker_uid, launcher_pid, launcher_start_time,
                    registry, &quiescent)) {
            return false;
        }
        if (quiescent) return reap_exited_descendants();
        if (!signal_registered_worker_processes(
                registry, worker_uid, launcher_pid,
                launcher_start_time, signal_number)) {
            return false;
        }
        if (nanosleep(&interval, NULL) != 0 && errno != EINTR) {
            return false;
        }
    }
    return false;
}

static bool quiesce_worker_processes(
    uid_t worker_uid,
    pid_t launcher_pid,
    unsigned long long launcher_start_time,
    struct process_registry *registry
) {
    bool quiescent = false;
    if (!worker_processes_are_quiescent(
            worker_uid, launcher_pid, launcher_start_time,
            registry, &quiescent)) {
        return false;
    }
    if (quiescent) return reap_exited_descendants();
    if (wait_for_worker_quiescence(
            worker_uid, launcher_pid, launcher_start_time,
            registry, SIGTERM, 20U)) {
        return true;
    }
    if (!signal_registered_worker_processes(
            registry, worker_uid, launcher_pid,
            launcher_start_time, SIGKILL)) {
        return false;
    }
    if (!wait_for_worker_quiescence(
            worker_uid, launcher_pid, launcher_start_time,
            registry, SIGKILL, 20U)) {
        return false;
    }
    return reap_exited_descendants();
}

static void arm_worker_process_quiescence(
    uid_t worker_uid,
    pid_t launcher_pid,
    unsigned long long launcher_start_time,
    struct process_registry *registry
) {
    active_worker_uid = worker_uid;
    active_launcher_pid = launcher_pid;
    active_launcher_start_time = launcher_start_time;
    active_process_registry = registry;
    process_quiescence_armed = true;
}

static bool quiesce_active_worker_processes(void) {
    if (!process_quiescence_armed) return true;
    return quiesce_worker_processes(
        active_worker_uid, active_launcher_pid,
        active_launcher_start_time, active_process_registry
    );
}

static bool configuration_ready(void) {
    return configured_digest(E1_CONSUMPTION_HELPER_SHA256)
        && configured_digest(E1_WRAPPER_SHA256)
        && configured_digest(E1_SOURCE_EXPORTER_SHA256)
        && configured_digest(E1_ROOTLESS_RUNTIME_SHA256)
        && configured_digest(E1_CANARY_EXECUTOR_SHA256)
        && configured_digest(E1_CANARY_SCRIPT_SHA256)
        && configured_digest(E1_CANARY_RUNNER_SHA256)
        && strcmp(E1_MYSQL_IMAGE, "UNCONFIGURED") != 0
        && strcmp(E1_MINIO_IMAGE, "UNCONFIGURED") != 0
        && strcmp(E1_IFC_IMAGE, "UNCONFIGURED") != 0
        && strcmp(E1_IFC_BUILD, "UNCONFIGURED") != 0
        && strcmp(E1_FRAGMENTS_IMAGE, "UNCONFIGURED") != 0
        && configured_worker_identity();
}

static int extended_acl_state(const char *path) {
#if defined(__APPLE__)
    errno = 0;
    acl_t acl = acl_get_file(path, ACL_TYPE_EXTENDED);
    if (acl == NULL) {
        return errno == ENOENT ? 0 : -1;
    }
    acl_entry_t entry;
    errno = 0;
    const int result = acl_get_entry(acl, ACL_FIRST_ENTRY, &entry);
    const int saved_errno = errno;
    (void)acl_free(acl);
    if (result == 0) {
        return 1;
    }
    return saved_errno == 0 || saved_errno == ENOENT ? 0 : -1;
#elif defined(__linux__)
    const int descriptor = open(path, O_RDONLY | O_NOFOLLOW);
    if (descriptor < 0) return -1;
    static const char *const names[] = {
        "system.posix_acl_access",
        "system.posix_acl_default",
    };
    int state = 0;
    for (size_t index = 0U;
            index < sizeof(names) / sizeof(names[0]); ++index) {
        errno = 0;
        const ssize_t length = fgetxattr(descriptor, names[index], NULL, 0U);
        if (length >= 0) {
            state = 1;
            break;
        }
        if (errno != ENODATA) {
            state = -1;
            break;
        }
    }
    (void)close(descriptor);
    return state;
#else
    (void)path;
    return -1;
#endif
}

static int extended_acl_fd_state(int descriptor) {
#if defined(__APPLE__)
    errno = 0;
    acl_t acl = acl_get_fd_np(descriptor, ACL_TYPE_EXTENDED);
    if (acl == NULL) {
        return errno == ENOENT ? 0 : -1;
    }
    acl_entry_t entry;
    errno = 0;
    const int result = acl_get_entry(acl, ACL_FIRST_ENTRY, &entry);
    const int saved_errno = errno;
    (void)acl_free(acl);
    if (result == 0) {
        return 1;
    }
    return saved_errno == 0 || saved_errno == ENOENT ? 0 : -1;
#elif defined(__linux__)
    static const char *const names[] = {
        "system.posix_acl_access",
        "system.posix_acl_default",
    };
    for (size_t index = 0U;
            index < sizeof(names) / sizeof(names[0]); ++index) {
        errno = 0;
        const ssize_t length = fgetxattr(descriptor, names[index], NULL, 0U);
        if (length >= 0) return 1;
        if (errno != ENODATA) return -1;
    }
    return 0;
#else
    (void)descriptor;
    return -1;
#endif
}

static bool same_artifact_identity(
    const struct stat *expected,
    const struct stat *observed
) {
    if (expected == NULL || observed == NULL) return false;
    const struct stat before = *expected;
    const struct stat current = *observed;
    const bool common = before.st_dev == current.st_dev
        && before.st_ino == current.st_ino
        && before.st_size == current.st_size
        && before.st_mtime == current.st_mtime
        && before.st_ctime == current.st_ctime;
#if defined(__APPLE__)
    return common
        && before.st_mtimespec.tv_nsec == current.st_mtimespec.tv_nsec
        && before.st_ctimespec.tv_nsec == current.st_ctimespec.tv_nsec;
#elif defined(__linux__)
    return common
        && before.st_mtim.tv_nsec == current.st_mtim.tv_nsec
        && before.st_ctim.tv_nsec == current.st_ctim.tv_nsec;
#else
    return false;
#endif
}

static bool canonical_absolute(const char *path, char output[PATH_MAX]) {
    if (path == NULL || path[0] != '/' || strlen(path) >= PATH_MAX
            || realpath(path, output) == NULL || strcmp(path, output) != 0) {
        return false;
    }
    for (const char *cursor = path; *cursor != '\0'; ++cursor) {
        if ((unsigned char)*cursor < 0x20U || *cursor == '\\'
                || *cursor == '"') {
            return false;
        }
    }
    return true;
}

static bool root_parent_chain(const char *path) {
    char current[PATH_MAX];
    const char *slash = strrchr(path, '/');
    const size_t length = slash == NULL ? 0U : (size_t)(slash - path);
    if (length == 0U || length >= sizeof(current)) {
        return false;
    }
    (void)memcpy(current, path, length);
    current[length] = '\0';
    for (;;) {
        struct stat info;
        if (lstat(current, &info) != 0 || !S_ISDIR(info.st_mode)
                || info.st_uid != 0 || (info.st_mode & 0022U) != 0U
                || extended_acl_state(current) != 0) {
            return false;
        }
        if (strcmp(current, "/") == 0) {
            return true;
        }
        char *parent = strrchr(current, '/');
        if (parent == NULL) {
            return false;
        }
        if (parent == current) {
            current[1] = '\0';
        } else {
            *parent = '\0';
        }
    }
}

static bool user_or_root_parent_chain(const char *path, uid_t owner) {
    char current[PATH_MAX];
    const char *slash = strrchr(path, '/');
    const size_t length = slash == NULL ? 0U : (size_t)(slash - path);
    if (length == 0U || length >= sizeof(current)) {
        return false;
    }
    (void)memcpy(current, path, length);
    current[length] = '\0';
    for (;;) {
        struct stat info;
        if (lstat(current, &info) != 0 || !S_ISDIR(info.st_mode)
                || !(info.st_uid == 0 || info.st_uid == owner)
                || (info.st_mode & 0022U) != 0U
                || extended_acl_state(current) != 0) {
            return false;
        }
        if (strcmp(current, "/") == 0) {
            return true;
        }
        char *parent = strrchr(current, '/');
        if (parent == NULL) {
            return false;
        }
        if (parent == current) {
            current[1] = '\0';
        } else {
            *parent = '\0';
        }
    }
}

static bool bind_file(
    const char *path,
    const char *expected_sha256,
    mode_t exact_mode,
    struct file_binding *binding
) {
    if (!canonical_absolute(path, binding->path)
            || !root_parent_chain(path)) {
        return false;
    }
    const int descriptor = open(path, O_RDONLY | O_NOFOLLOW);
    struct stat before;
    struct stat after;
    struct stat current;
    char digest[65];
    if (descriptor < 0 || fstat(descriptor, &before) != 0
            || !S_ISREG(before.st_mode) || before.st_uid != 0
            || (before.st_mode & 07777U) != exact_mode
            || extended_acl_state(path) != 0
            || !sha256_fd(descriptor, digest)
            || strcmp(digest, expected_sha256) != 0
            || fstat(descriptor, &after) != 0
            || lstat(path, &current) != 0
            || before.st_dev != after.st_dev || before.st_ino != after.st_ino
            || before.st_size != after.st_size
            || before.st_mtime != after.st_mtime
            || before.st_dev != current.st_dev
            || before.st_ino != current.st_ino) {
        if (descriptor >= 0) {
            (void)close(descriptor);
        }
        return false;
    }
    binding->descriptor = descriptor;
    binding->info = before;
    (void)memcpy(binding->sha256, digest, sizeof(digest));
    return true;
}

static bool bind_user_file(
    const char *path,
    const char *expected_sha256,
    mode_t exact_mode,
    uid_t owner,
    struct file_binding *binding
) {
    if (!canonical_absolute(path, binding->path)
            || !user_or_root_parent_chain(path, owner)) {
        return false;
    }
    const int descriptor = open(path, O_RDONLY | O_NOFOLLOW);
    struct stat before;
    struct stat after;
    struct stat current;
    char digest[65];
    if (descriptor < 0 || fstat(descriptor, &before) != 0
            || !S_ISREG(before.st_mode) || before.st_uid != owner
            || (before.st_mode & 07777U) != exact_mode
            || before.st_nlink != 1U
            || extended_acl_state(path) != 0
            || !sha256_fd(descriptor, digest)
            || strcmp(digest, expected_sha256) != 0
            || fstat(descriptor, &after) != 0
            || lstat(path, &current) != 0
            || before.st_dev != after.st_dev || before.st_ino != after.st_ino
            || before.st_size != after.st_size
            || before.st_mtime != after.st_mtime
            || before.st_dev != current.st_dev
            || before.st_ino != current.st_ino) {
        if (descriptor >= 0) {
            (void)close(descriptor);
        }
        return false;
    }
    binding->descriptor = descriptor;
    binding->info = before;
    (void)memcpy(binding->sha256, digest, sizeof(digest));
    return true;
}

static bool verify_path_binding(const struct file_binding *binding) {
    struct stat descriptor_info;
    struct stat path_info;
    char digest[65];
    return binding != NULL && binding->descriptor >= 0
        && fstat(binding->descriptor, &descriptor_info) == 0
        && lstat(binding->path, &path_info) == 0
        && descriptor_info.st_dev == binding->info.st_dev
        && descriptor_info.st_ino == binding->info.st_ino
        && descriptor_info.st_size == binding->info.st_size
        && descriptor_info.st_mtime == binding->info.st_mtime
        && path_info.st_dev == binding->info.st_dev
        && path_info.st_ino == binding->info.st_ino
        && sha256_fd(binding->descriptor, digest)
        && strcmp(digest, binding->sha256) == 0;
}

static bool exact_formal_guard_layout(
    const char *guard_path,
    const char *snapshot_helper_path
) {
    const char *guard_name = guard_path == NULL
        ? NULL : strrchr(guard_path, '/');
    const char *helper_name = snapshot_helper_path == NULL
        ? NULL : strrchr(snapshot_helper_path, '/');
    if (guard_name == NULL || helper_name == NULL
            || strcmp(guard_name + 1,
                "check-bim-lw2-formal-zero-change.sh") != 0
            || strcmp(helper_name + 1,
                "bim-lw2-formal-readonly-snapshot.py") != 0) {
        return false;
    }
    const size_t guard_parent_length = (size_t)(guard_name - guard_path);
    const size_t helper_parent_length = (size_t)(helper_name - snapshot_helper_path);
    return guard_parent_length == helper_parent_length
        && memcmp(guard_path, snapshot_helper_path,
            guard_parent_length) == 0;
}

static bool resolve_running_executable(char output[PATH_MAX]) {
    char unresolved[PATH_MAX];
#if defined(__APPLE__)
    uint32_t capacity = (uint32_t)sizeof(unresolved);
    if (_NSGetExecutablePath(unresolved, &capacity) != 0) {
        return false;
    }
#else
    const ssize_t length = readlink(
        "/proc/self/exe", unresolved, sizeof(unresolved) - 1U
    );
    if (length <= 0 || (size_t)length >= sizeof(unresolved) - 1U) {
        return false;
    }
    unresolved[length] = '\0';
#endif
    return realpath(unresolved, output) != NULL && output[0] == '/';
}

static bool bind_running_launcher(struct file_binding *binding) {
    char self_path[PATH_MAX];
    struct stat self_info;
    if (!canonical_absolute(E1_NATIVE_LAUNCHER_PATH, binding->path)
            || !root_parent_chain(E1_NATIVE_LAUNCHER_PATH)
            || !resolve_running_executable(self_path)
            || stat(self_path, &self_info) != 0) {
        return false;
    }
    binding->descriptor = open(
        E1_NATIVE_LAUNCHER_PATH, O_RDONLY | O_NOFOLLOW
    );
    struct stat after;
    struct stat current;
    if (binding->descriptor < 0
            || fstat(binding->descriptor, &binding->info) != 0
            || !S_ISREG(binding->info.st_mode) || binding->info.st_uid != 0
            || (binding->info.st_mode & 07777U) != 04555
            || self_info.st_dev != binding->info.st_dev
            || self_info.st_ino != binding->info.st_ino
            || extended_acl_state(E1_NATIVE_LAUNCHER_PATH) != 0
            || !sha256_fd(binding->descriptor, binding->sha256)
            || fstat(binding->descriptor, &after) != 0
            || lstat(E1_NATIVE_LAUNCHER_PATH, &current) != 0
            || binding->info.st_dev != after.st_dev
            || binding->info.st_ino != after.st_ino
            || binding->info.st_size != after.st_size
            || binding->info.st_mtime != after.st_mtime
            || binding->info.st_dev != current.st_dev
            || binding->info.st_ino != current.st_ino) {
        if (binding->descriptor >= 0) {
            (void)close(binding->descriptor);
        }
        return false;
    }
    return true;
}

static bool verify_binding(const struct file_binding *binding) {
    struct stat current;
    char digest[65];
    return fstat(binding->descriptor, &current) == 0
        && current.st_dev == binding->info.st_dev
        && current.st_ino == binding->info.st_ino
        && current.st_size == binding->info.st_size
        && current.st_mtime == binding->info.st_mtime
        && sha256_fd(binding->descriptor, digest)
        && strcmp(digest, binding->sha256) == 0;
}

static bool bind_root_directory(
    const char *path,
    mode_t exact_mode,
    uid_t exact_owner
) {
    char canonical[PATH_MAX];
    struct stat info;
    return canonical_absolute(path, canonical)
        && lstat(path, &info) == 0 && S_ISDIR(info.st_mode)
        && info.st_uid == exact_owner
        && (info.st_mode & 07777U) == exact_mode
        && extended_acl_state(path) == 0
        && (exact_owner == 0
            ? root_parent_chain(path)
            : user_or_root_parent_chain(path, exact_owner));
}

static bool bind_user_directory_identity(
    const char *path,
    mode_t exact_mode,
    uid_t owner,
    struct directory_binding *binding
) {
    if (binding == NULL || !canonical_absolute(path, binding->path)
            || !user_or_root_parent_chain(path, owner)) {
        return false;
    }
    binding->descriptor = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    struct stat current;
    if (binding->descriptor < 0
            || fstat(binding->descriptor, &binding->info) != 0
            || !S_ISDIR(binding->info.st_mode)
            || binding->info.st_uid != owner
            || (binding->info.st_mode & 07777U) != exact_mode
            || extended_acl_state(path) != 0
            || lstat(path, &current) != 0
            || binding->info.st_dev != current.st_dev
            || binding->info.st_ino != current.st_ino) {
        if (binding->descriptor >= 0) {
            (void)close(binding->descriptor);
        }
        binding->descriptor = -1;
        return false;
    }
    return true;
}

static bool derive_formal_state_root_path(
    uid_t owner,
    const char *run_id,
    char output[PATH_MAX]
) {
    const int length = snprintf(
        output, PATH_MAX, "%s/%llu/%s",
        E1_FORMAL_STATE_ANCHOR,
        (unsigned long long)owner,
        run_id
    );
    return length > 0 && length < PATH_MAX;
}

static bool exact_directory_identity(
    const char *path,
    uid_t owner,
    mode_t mode
) {
    char canonical[PATH_MAX];
    struct stat info;
    const int descriptor = canonical_absolute(path, canonical)
        ? open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW) : -1;
    const bool valid = descriptor >= 0
        && fstat(descriptor, &info) == 0
        && S_ISDIR(info.st_mode)
        && info.st_uid == owner
        && (info.st_mode & 07777U) == mode
        && extended_acl_state(path) == 0;
    if (descriptor >= 0) (void)close(descriptor);
    return valid;
}

static bool exact_formal_state_root_layout(
    const char *path,
    uid_t owner,
    const char *run_id
) {
    char expected[PATH_MAX];
    char user_parent[PATH_MAX];
    char canonical_anchor[PATH_MAX];
    struct stat anchor_info;
    const int parent_length = snprintf(
        user_parent, sizeof(user_parent), "%s/%llu",
        E1_FORMAL_STATE_ANCHOR, (unsigned long long)owner
    );
    return derive_formal_state_root_path(owner, run_id, expected)
        && strcmp(path, expected) == 0
        && parent_length > 0
        && (size_t)parent_length < sizeof(user_parent)
        && canonical_absolute(E1_FORMAL_STATE_ANCHOR, canonical_anchor)
        && lstat(E1_FORMAL_STATE_ANCHOR, &anchor_info) == 0
        && S_ISDIR(anchor_info.st_mode)
        && anchor_info.st_uid == (uid_t)E1_FORMAL_STATE_ANCHOR_OWNER
        && (anchor_info.st_mode & 07777U) == 0711
        && extended_acl_state(E1_FORMAL_STATE_ANCHOR) == 0
        && ((uid_t)E1_FORMAL_STATE_ANCHOR_OWNER != 0
            || root_parent_chain(E1_FORMAL_STATE_ANCHOR))
        && exact_directory_identity(user_parent, owner, 0700)
        && exact_directory_identity(path, owner, 0700);
}

static bool bind_formal_state_root_identity(
    uid_t owner,
    const char *run_id,
    struct directory_binding *binding
) {
    char path[PATH_MAX];
    return derive_formal_state_root_path(owner, run_id, path)
        && exact_formal_state_root_layout(path, owner, run_id)
        && bind_user_directory_identity(path, 0700, owner, binding);
}

static bool verify_user_directory_binding(
    const struct directory_binding *binding,
    mode_t exact_mode,
    uid_t owner
) {
    struct stat descriptor_info;
    struct stat path_info;
    return binding != NULL && binding->descriptor >= 0
        && fstat(binding->descriptor, &descriptor_info) == 0
        && lstat(binding->path, &path_info) == 0
        && S_ISDIR(descriptor_info.st_mode)
        && descriptor_info.st_uid == owner
        && (descriptor_info.st_mode & 07777U) == exact_mode
        && descriptor_info.st_dev == binding->info.st_dev
        && descriptor_info.st_ino == binding->info.st_ino
        && path_info.st_dev == binding->info.st_dev
        && path_info.st_ino == binding->info.st_ino
        && extended_acl_state(binding->path) == 0;
}

static bool write_all(int descriptor, const void *payload, size_t length) {
    const unsigned char *cursor = payload;
    while (length > 0U) {
        const ssize_t count = write(descriptor, cursor, length);
        if (count <= 0) {
            return false;
        }
        cursor += (size_t)count;
        length -= (size_t)count;
    }
    return true;
}

static bool descriptor_is_kept(
    int descriptor,
    const int *kept,
    size_t kept_count
) {
    for (size_t index = 0U; index < kept_count; ++index) {
        if (kept[index] == descriptor) {
            return true;
        }
    }
    return false;
}

/*
 * The child is single-threaded after fork. Enumerating /dev/fd gives us a
 * fail-closed close allow-list without relying on a caller-controlled soft
 * RLIMIT and without leaking root-opened snapshots into the unprivileged exec.
 */
static bool close_descriptors_except(
    const int *kept,
    size_t kept_count
) {
    DIR *directory = opendir("/dev/fd");
    if (directory == NULL) {
        return false;
    }
    const int scan_fd = dirfd(directory);
    bool valid = scan_fd >= 0;
    struct dirent *entry;
    while (valid && (entry = readdir(directory)) != NULL) {
        errno = 0;
        char *end = NULL;
        const long parsed = strtol(entry->d_name, &end, 10);
        if (errno != 0 || end == entry->d_name || *end != '\0'
                || parsed < 0L || parsed > INT_MAX) {
            continue;
        }
        const int descriptor = (int)parsed;
        if (descriptor == scan_fd
                || descriptor_is_kept(descriptor, kept, kept_count)) {
            continue;
        }
        if (close(descriptor) != 0 && errno != EBADF) {
            valid = false;
        }
    }
    if (closedir(directory) != 0) {
        valid = false;
    }
    for (size_t index = 0U; valid && index < kept_count; ++index) {
        valid = fcntl(kept[index], F_GETFD) >= 0;
    }
    return valid;
}

/* Stage every source above the fixed target range before the first dup2. */
static bool remap_descriptors_and_close_others(
    const struct descriptor_mapping *mappings,
    size_t mapping_count,
    const int *kept,
    size_t kept_count
) {
    int staged[16];
    if (mapping_count == 0U
            || mapping_count > sizeof(staged) / sizeof(staged[0])) {
        return false;
    }
    for (size_t index = 0U; index < mapping_count; ++index) {
        staged[index] = fcntl(
            mappings[index].source,
            F_DUPFD_CLOEXEC,
            32
        );
        if (staged[index] < 0) {
            for (size_t rollback = 0U; rollback < index; ++rollback) {
                (void)close(staged[rollback]);
            }
            return false;
        }
    }
    bool valid = true;
    for (size_t index = 0U; valid && index < mapping_count; ++index) {
        valid = dup2(staged[index], mappings[index].target) >= 0;
    }
    for (size_t index = 0U; index < mapping_count; ++index) {
        if (close(staged[index]) != 0) {
            valid = false;
        }
    }
    return valid && close_descriptors_except(kept, kept_count);
}

static void random_hex(char output[65]) {
    unsigned char bytes[32];
    const int descriptor = open("/dev/urandom", O_RDONLY | O_NOFOLLOW);
    if (descriptor < 0) {
        fail_closed("secure random source is unavailable");
    }
    size_t used = 0U;
    while (used < sizeof(bytes)) {
        const ssize_t count = read(
            descriptor, bytes + used, sizeof(bytes) - used
        );
        if (count <= 0) {
            (void)close(descriptor);
            fail_closed("secure random read failed");
        }
        used += (size_t)count;
    }
    (void)close(descriptor);
    bytes_to_hex(bytes, sizeof(bytes), output);
}

static bool copy_fd(int source, int target) {
    unsigned char buffer[64U * 1024U];
    if (lseek(source, 0, SEEK_SET) < 0) {
        return false;
    }
    for (;;) {
        const ssize_t count = read(source, buffer, sizeof(buffer));
        if (count == 0) {
            break;
        }
        if (count < 0 || !write_all(target, buffer, (size_t)count)) {
            return false;
        }
    }
    return lseek(source, 0, SEEK_SET) >= 0;
}

static struct executable_snapshot create_root_snapshot(
    const char *run_id,
    const char *suffix,
    const struct file_binding *binding,
    mode_t mode,
    bool executable
) {
    const char *root = offline_snapshot_root != NULL
        ? offline_snapshot_root
        : (executable ? E1_EXEC_SNAPSHOT_ROOT : E1_RECEIPT_ROOT);
    const mode_t root_mode = executable ? 0711 : 0700;
    const uid_t root_owner = offline_snapshot_root == NULL
        ? 0 : offline_root_owner;
    if (!bind_root_directory(root, root_mode, root_owner)) {
        fail_not_provisioned("root-owned snapshot directory is unavailable");
    }
    char token[65];
    char name[256];
    random_hex(token);
    const int name_length = snprintf(
        name, sizeof(name), "%s-%s-%s", run_id, token, suffix
    );
    if (name_length <= 0 || (size_t)name_length >= sizeof(name)) {
        fail_closed("snapshot name is invalid");
    }
    const int root_fd = open(root, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    const int write_fd = root_fd < 0 ? -1 : openat(
        root_fd, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, mode
    );
    bool complete = write_fd >= 0
        && copy_fd(binding->descriptor, write_fd)
        && fchmod(write_fd, mode) == 0
        && fsync(write_fd) == 0 && fsync(root_fd) == 0;
    if (write_fd >= 0) {
        (void)close(write_fd);
    }
    if (!complete) {
        if (root_fd >= 0) {
            (void)unlinkat(root_fd, name, 0);
            (void)fsync(root_fd);
            (void)close(root_fd);
        }
        fail_closed("root-owned snapshot publication failed");
    }
    struct executable_snapshot snapshot;
    const int path_length = snprintf(
        snapshot.path, sizeof(snapshot.path), "%s/%s", root, name
    );
    snapshot.descriptor = openat(root_fd, name, O_RDONLY | O_NOFOLLOW);
    struct stat after;
    char digest[65];
    if (path_length <= 0 || (size_t)path_length >= sizeof(snapshot.path)
            || snapshot.descriptor < 0
            || fstat(snapshot.descriptor, &snapshot.info) != 0
            || !S_ISREG(snapshot.info.st_mode)
            || snapshot.info.st_uid != root_owner
            || (snapshot.info.st_mode & 07777U) != mode
            || extended_acl_state(snapshot.path) != 0
            || !sha256_fd(snapshot.descriptor, digest)
            || strcmp(digest, binding->sha256) != 0
            || fstat(snapshot.descriptor, &after) != 0
            || snapshot.info.st_dev != after.st_dev
            || snapshot.info.st_ino != after.st_ino
            || snapshot.info.st_size != after.st_size
            || snapshot.info.st_mtime != after.st_mtime) {
        if (snapshot.descriptor >= 0) {
            (void)close(snapshot.descriptor);
        }
        (void)unlinkat(root_fd, name, 0);
        (void)fsync(root_fd);
        (void)close(root_fd);
        fail_closed("snapshot content or identity changed");
    }
    (void)memcpy(snapshot.sha256, digest, sizeof(digest));
    (void)close(root_fd);
    return snapshot;
}

static int create_root_file(
    const char *name,
    const char *payload,
    char output_path[PATH_MAX],
    char output_sha256[65]
) {
    const char *root = offline_receipt_root == NULL
        ? E1_RECEIPT_ROOT : offline_receipt_root;
    const uid_t root_owner = offline_receipt_root == NULL
        ? 0 : offline_root_owner;
    if (!bind_root_directory(root, 0700, root_owner)) {
        fail_not_provisioned("root-owned receipt directory is unavailable");
    }
    const int root_fd = open(
        root, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    const int receipt_fd = root_fd < 0 ? -1 : openat(
        root_fd, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0400
    );
    const size_t length = strlen(payload);
    const bool written = receipt_fd >= 0
        && write_all(receipt_fd, payload, length)
        && fchmod(receipt_fd, 0400) == 0
        && extended_acl_fd_state(receipt_fd) == 0
        && fsync(receipt_fd) == 0
        && fsync(root_fd) == 0;
    if (receipt_fd >= 0) {
        (void)close(receipt_fd);
    }
    if (!written) {
        if (root_fd >= 0) {
            (void)unlinkat(root_fd, name, 0);
            (void)fsync(root_fd);
            (void)close(root_fd);
        }
        fail_closed("root-owned receipt publication failed");
    }
    const int path_length = snprintf(
        output_path, PATH_MAX, "%s/%s", root, name
    );
    const int read_fd = openat(root_fd, name, O_RDONLY | O_NOFOLLOW);
    struct stat info;
    struct stat after;
    struct stat current;
    if (path_length <= 0 || path_length >= PATH_MAX || read_fd < 0
            || fstat(read_fd, &info) != 0 || !S_ISREG(info.st_mode)
            || info.st_uid != root_owner
            || info.st_nlink != 1U
            || (info.st_mode & 07777U) != 0400
            || extended_acl_fd_state(read_fd) != 0
            || extended_acl_state(output_path) != 0
            || !sha256_fd(read_fd, output_sha256)
            || fstat(read_fd, &after) != 0
            || lstat(output_path, &current) != 0
            || !same_artifact_identity(&info, &after)
            || !same_artifact_identity(&info, &current)) {
        if (read_fd >= 0) {
            (void)close(read_fd);
        }
        (void)close(root_fd);
        fail_closed("root-owned receipt verification failed");
    }
    (void)close(root_fd);
    return read_fd;
}

static char *read_bounded(int descriptor, size_t maximum, size_t *length) {
    char *buffer = calloc(maximum + 1U, 1U);
    if (buffer == NULL) {
        return NULL;
    }
    size_t used = 0U;
    while (used <= maximum) {
        const ssize_t count = read(descriptor, buffer + used, maximum + 1U - used);
        if (count == 0) {
            break;
        }
        if (count < 0) {
            if (errno == EINTR && termination_signal == 0) {
                continue;
            }
            free(buffer);
            return NULL;
        }
        used += (size_t)count;
        if (used > maximum) {
            free(buffer);
            return NULL;
        }
    }
    while (used > 0U && (buffer[used - 1U] == '\n'
            || buffer[used - 1U] == '\r')) {
        --used;
    }
    buffer[used] = '\0';
    *length = used;
    return buffer;
}

static char *run_trusted_helper(
    const char *path,
    char *const arguments[],
    const char *input,
    size_t *response_length
) {
    int input_pipe[2];
    int output_pipe[2];
    if (pipe(input_pipe) != 0) {
        fail_closed("trusted helper pipe creation failed");
    }
    if (pipe(output_pipe) != 0) {
        (void)close(input_pipe[0]);
        (void)close(input_pipe[1]);
        fail_closed("trusted helper pipe creation failed");
    }
    const pid_t child = fork();
    if (child < 0) {
        fail_closed("trusted helper fork failed");
    }
    if (child == 0) {
        const struct descriptor_mapping mappings[] = {
            {input_pipe[0], STDIN_FILENO},
            {output_pipe[1], STDOUT_FILENO},
            {output_pipe[1], STDERR_FILENO},
        };
        const int kept[] = {STDIN_FILENO, STDOUT_FILENO, STDERR_FILENO};
        if (!remap_descriptors_and_close_others(
                mappings,
                sizeof(mappings) / sizeof(mappings[0]),
                kept,
                sizeof(kept) / sizeof(kept[0]))) {
            _exit(120);
        }
        char *const clean_environment[] = {
            (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin",
            (char *)"HOME=/var/empty",
            (char *)"LANG=C",
            (char *)"LC_ALL=C",
            NULL
        };
        execve(path, arguments, clean_environment);
        _exit(121);
    }
    (void)close(input_pipe[0]);
    (void)close(output_pipe[1]);
    const bool wrote = input == NULL
        || write_all(input_pipe[1], input, strlen(input));
    (void)close(input_pipe[1]);
    char *response = read_bounded(
        output_pipe[0], E1_MAX_RESPONSE, response_length
    );
    (void)close(output_pipe[0]);
    int status = 0;
    if (waitpid(child, &status, 0) != child || !wrote || response == NULL
            || !WIFEXITED(status) || WEXITSTATUS(status) != 0) {
        free(response);
        fail_closed("trusted helper failed closed");
    }
    return response;
}

static bool clear_directory_fd(int directory_fd) {
    const int scan_fd = dup(directory_fd);
    DIR *directory = scan_fd < 0 ? NULL : fdopendir(scan_fd);
    if (directory == NULL) {
        if (scan_fd >= 0) {
            (void)close(scan_fd);
        }
        return false;
    }
    bool result = true;
    struct dirent *entry;
    while ((entry = readdir(directory)) != NULL) {
        if (strcmp(entry->d_name, ".") == 0
                || strcmp(entry->d_name, "..") == 0) {
            continue;
        }
        struct stat info;
        if (fstatat(directory_fd, entry->d_name, &info,
                AT_SYMLINK_NOFOLLOW) != 0) {
            result = false;
            break;
        }
        if (S_ISDIR(info.st_mode)) {
            const int child_fd = openat(
                directory_fd, entry->d_name,
                O_RDONLY | O_DIRECTORY | O_NOFOLLOW
            );
            if (child_fd < 0 || !clear_directory_fd(child_fd)
                    || close(child_fd) != 0
                    || unlinkat(directory_fd, entry->d_name,
                        AT_REMOVEDIR) != 0) {
                result = false;
                break;
            }
        } else if (unlinkat(directory_fd, entry->d_name, 0) != 0) {
            result = false;
            break;
        }
    }
    (void)closedir(directory);
    return result && fsync(directory_fd) == 0;
}

static unsigned long long parse_identity(const char *value) {
    if (value == NULL || *value == '\0') {
        fail_closed("cleanup identity is missing");
    }
    errno = 0;
    char *end = NULL;
    const unsigned long long parsed = strtoull(value, &end, 10);
    if (errno != 0 || end == value || *end != '\0') {
        fail_closed("cleanup identity is invalid");
    }
    return parsed;
}

static int cleanup_owned_tree(
    const char *kind,
    const char *run_id,
    const char *device_value,
    const char *inode_value,
    bool external_request
) {
    const uid_t real_uid = getuid();
    const gid_t real_gid = getgid();
    if (real_uid == 0 || !is_safe_token(run_id, 12U)
            || !(strcmp(kind, "e1") == 0 || strcmp(kind, "canary2") == 0)) {
        fail_closed("cleanup request is outside the exact user-owned scope");
    }
    if (external_request) {
        if (!permanently_drop_privileges(real_uid, real_gid)) {
            fail_closed("cleanup could not permanently drop privileges");
        }
    } else if (!((geteuid() == 0 && real_uid != 0)
            || (geteuid() == real_uid && getegid() == real_gid))) {
        fail_closed("parent cleanup authority is invalid");
    }
    const unsigned long long expected_device = parse_identity(device_value);
    const unsigned long long expected_inode = parse_identity(inode_value);
    char name[128];
    const int name_length = snprintf(
        name, sizeof(name), "bim-lw%s-%s-%s",
        strcmp(kind, "e1") == 0 ? "2" : "", kind, run_id
    );
    if (name_length <= 0 || (size_t)name_length >= sizeof(name)) {
        fail_closed("cleanup name is invalid");
    }
    const int tmp_fd = open(
        E1_TMP_ROOT, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    struct stat info;
    if (tmp_fd < 0) {
        fail_closed("cleanup root is unavailable");
    }
    const int target_state = fstatat(
        tmp_fd, name, &info, AT_SYMLINK_NOFOLLOW
    );
    if (target_state != 0) {
        if (errno == ENOENT) {
            (void)close(tmp_fd);
            return 0;
        }
        (void)close(tmp_fd);
        fail_closed("cleanup target could not be inspected");
    }
    if (!S_ISDIR(info.st_mode)
            || info.st_uid != real_uid || (info.st_mode & 07777U) != 0700
            || (unsigned long long)info.st_dev != expected_device
            || (unsigned long long)info.st_ino != expected_inode) {
        (void)close(tmp_fd);
        fail_closed("cleanup target identity changed");
    }
    char token[65];
    char tombstone[224];
    random_hex(token);
    const int tombstone_length = snprintf(
        tombstone, sizeof(tombstone), ".bim-lw2-e1-cleanup-%s-%s",
        run_id, token
    );
    if (tombstone_length <= 0
            || (size_t)tombstone_length >= sizeof(tombstone)
            || renameat(tmp_fd, name, tmp_fd, tombstone) != 0) {
        (void)close(tmp_fd);
        fail_closed("cleanup target could not be atomically quarantined");
    }
    const int target_fd = openat(
        tmp_fd, tombstone, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    struct stat renamed;
    const bool removed = target_fd >= 0 && fstat(target_fd, &renamed) == 0
        && (unsigned long long)renamed.st_dev == expected_device
        && (unsigned long long)renamed.st_ino == expected_inode
        && clear_directory_fd(target_fd) && close(target_fd) == 0
        && unlinkat(tmp_fd, tombstone, AT_REMOVEDIR) == 0
        && fsync(tmp_fd) == 0;
    (void)close(tmp_fd);
    if (!removed) {
        fail_closed("quarantined cleanup failed closed");
    }
    return 0;
}

static void cleanup_run_root_before_exit(
    const char *run_id,
    const struct stat *run_info
) {
    char device[32];
    char inode[32];
    const int device_length = snprintf(
        device, sizeof(device), "%llu",
        (unsigned long long)run_info->st_dev
    );
    const int inode_length = snprintf(
        inode, sizeof(inode), "%llu",
        (unsigned long long)run_info->st_ino
    );
    if (device_length <= 0 || (size_t)device_length >= sizeof(device)
            || inode_length <= 0 || (size_t)inode_length >= sizeof(inode)
            || cleanup_owned_tree("e1", run_id, device, inode, false) != 0) {
        fail_closed("failed E1 run root could not be cleaned exactly");
    }
}

static void arm_run_root_cleanup(
    const char *run_id,
    const struct stat *run_info
) {
    if (run_root_cleanup_armed || run_id == NULL || run_info == NULL
            || strlen(run_id) >= sizeof(active_run_root_id)) {
        fail_closed("run-root cleanup identity could not be armed");
    }
    (void)memcpy(active_run_root_id, run_id, strlen(run_id) + 1U);
    active_run_root_info = *run_info;
    run_root_cleanup_armed = true;
}

static void cleanup_active_run_root(void) {
    if (!run_root_cleanup_armed) {
        return;
    }
    run_root_cleanup_armed = false;
    cleanup_run_root_before_exit(
        active_run_root_id,
        &active_run_root_info
    );
}

static bool remove_unpublished_empty_run_root(
    int temporary_root_fd,
    const char *run_name,
    const struct stat *expected,
    uid_t real_uid
) {
    struct stat current;
    return temporary_root_fd >= 0
        && run_name != NULL
        && expected != NULL
        && fstatat(
            temporary_root_fd,
            run_name,
            &current,
            AT_SYMLINK_NOFOLLOW
        ) == 0
        && S_ISDIR(current.st_mode)
        && current.st_dev == expected->st_dev
        && current.st_ino == expected->st_ino
        && (current.st_uid == 0 || current.st_uid == real_uid)
        && (current.st_mode & 07777U) == 0700
        && unlinkat(temporary_root_fd, run_name, AT_REMOVEDIR) == 0
        && fsync(temporary_root_fd) == 0;
}

static const char *required_argument(
    int argc,
    char *const argv[],
    int *index,
    const char *name
) {
    if (*index + 1 >= argc || strcmp(argv[*index], name) != 0) {
        fail_closed("invalid fixed argument order");
    }
    const char *value = argv[*index + 1];
    *index += 2;
    return value;
}

static struct launch_options parse_launch_options(
    int argc,
    char *const argv[]
) {
    if (argc != 30 || strcmp(argv[1], "--launch-v1") != 0) {
        fail_closed("expected the complete --launch-v1 receipt set");
    }
    int index = 2;
    const struct launch_options options = {
        .run_id = required_argument(argc, argv, &index, "--run-id"),
        .authorization = required_argument(
            argc, argv, &index, "--authorization"),
        .authorization_sha256 = required_argument(
            argc, argv, &index, "--authorization-sha256"),
        .signed_iam_receipt = required_argument(
            argc, argv, &index, "--signed-iam-receipt"),
        .signed_iam_receipt_sha256 = required_argument(
            argc, argv, &index, "--signed-iam-receipt-sha256"),
        .e0_receipt = required_argument(argc, argv, &index, "--e0-receipt"),
        .e0_receipt_sha256 = required_argument(
            argc, argv, &index, "--e0-receipt-sha256"),
        .formal_config = required_argument(
            argc, argv, &index, "--formal-config"),
        .formal_config_sha256 = required_argument(
            argc, argv, &index, "--formal-config-sha256"),
        .formal_guard = required_argument(
            argc, argv, &index, "--formal-guard"),
        .formal_guard_sha256 = required_argument(
            argc, argv, &index, "--formal-guard-sha256"),
        .formal_snapshot_helper = required_argument(
            argc, argv, &index, "--formal-snapshot-helper"),
        .formal_snapshot_helper_sha256 = required_argument(
            argc, argv, &index, "--formal-snapshot-helper-sha256"),
        .expected_git_sha = required_argument(
            argc, argv, &index, "--expected-git-sha")
    };
    if (index != argc || !is_safe_token(options.run_id, 12U)
            || !is_lower_hex(options.authorization_sha256, 64U)
            || !is_lower_hex(options.signed_iam_receipt_sha256, 64U)
            || !is_lower_hex(options.e0_receipt_sha256, 64U)
            || !is_lower_hex(options.formal_config_sha256, 64U)
            || !is_lower_hex(options.formal_guard_sha256, 64U)
            || !is_lower_hex(options.formal_snapshot_helper_sha256, 64U)
            || !(is_lower_hex(options.expected_git_sha, 40U)
                || is_lower_hex(options.expected_git_sha, 64U))) {
        fail_closed("launcher argument value is invalid");
    }
    return options;
}

static void derive_capability(
    const char *consumption,
    const char *purpose,
    char output[65]
) {
    char random[65];
    char payload[E1_MAX_RESPONSE + 256U];
    random_hex(random);
    const int count = snprintf(
        payload, sizeof(payload), "%s|%s|%s", consumption, purpose, random
    );
    if (count <= 0 || (size_t)count >= sizeof(payload)) {
        fail_closed("purpose capability payload is too large");
    }
    sha256_bytes(payload, (size_t)count, output);
}

static bool verify_snapshot(
    const struct executable_snapshot *snapshot,
    const char *expected_sha256
) {
    struct stat info;
    char digest[65];
    return fstat(snapshot->descriptor, &info) == 0
        && info.st_dev == snapshot->info.st_dev
        && info.st_ino == snapshot->info.st_ino
        && info.st_size == snapshot->info.st_size
        && info.st_mtime == snapshot->info.st_mtime
        && sha256_fd(snapshot->descriptor, digest)
        && strcmp(digest, expected_sha256) == 0;
}

static bool run_formal_guard_process(
    bool after,
    char **response,
    size_t *response_length,
    int *exit_status
) {
    int output_pipe[2] = {-1, -1};
    const int null_fd = open("/dev/null", O_RDWR | O_NOFOLLOW);
    if (formal_guard_descriptor < 0 || null_fd < 0
            || lseek(formal_guard_descriptor, 0, SEEK_SET) < 0
            || pipe(output_pipe) != 0) {
        if (null_fd >= 0) (void)close(null_fd);
        return false;
    }
    char state_device[32];
    char state_inode[32];
    if (snprintf(state_device, sizeof(state_device), "%llu",
            formal_guard_state_device) <= 0
            || snprintf(state_inode, sizeof(state_inode), "%llu",
                formal_guard_state_inode) <= 0) {
        (void)close(null_fd);
        (void)close(output_pipe[0]);
        (void)close(output_pipe[1]);
        return false;
    }
    const pid_t child = fork();
    if (child < 0) {
        (void)close(null_fd);
        (void)close(output_pipe[0]);
        (void)close(output_pipe[1]);
        return false;
    }
    if (child == 0) {
        struct sigaction default_action;
        (void)memset(&default_action, 0, sizeof(default_action));
        default_action.sa_handler = SIG_DFL;
        (void)sigemptyset(&default_action.sa_mask);
        if (sigaction(SIGINT, &default_action, NULL) != 0
                || sigaction(SIGTERM, &default_action, NULL) != 0
                || sigaction(SIGHUP, &default_action, NULL) != 0) {
            _exit(119);
        }
        const struct descriptor_mapping mappings[] = {
            {null_fd, STDIN_FILENO},
            {output_pipe[1], STDOUT_FILENO},
            {null_fd, STDERR_FILENO},
            {formal_guard_descriptor, 3},
        };
        const int kept[] = {STDIN_FILENO, STDOUT_FILENO, STDERR_FILENO, 3};
        if (!remap_descriptors_and_close_others(
                mappings, sizeof(mappings) / sizeof(mappings[0]),
                kept, sizeof(kept) / sizeof(kept[0]))
                || !permanently_drop_privileges(
                    formal_guard_real_uid, formal_guard_real_gid)) {
            _exit(120);
        }
        char config_environment[PATH_MAX + 64U];
        char python_path_environment[PATH_MAX + 64U];
        char python_sha_environment[128U];
        char state_anchor_environment[PATH_MAX + 64U];
        char state_anchor_owner_environment[96U];
        const int environment_length = snprintf(
            config_environment, sizeof(config_environment),
            "BIM_LW2_FORMAL_SNAPSHOT_CONFIG=%s",
            formal_guard_config_path
        );
        const int python_path_length = snprintf(
            python_path_environment, sizeof(python_path_environment),
            "BIM_LW2_FORMAL_PYTHON_PATH=%s", E1_FORMAL_PYTHON_PATH
        );
        const int python_sha_length = snprintf(
            python_sha_environment, sizeof(python_sha_environment),
            "BIM_LW2_FORMAL_PYTHON_APPROVED_SHA256=%s",
            E1_FORMAL_PYTHON_SHA256
        );
        const int state_anchor_length = snprintf(
            state_anchor_environment, sizeof(state_anchor_environment),
            "BIM_LW2_FORMAL_STATE_ANCHOR=%s", E1_FORMAL_STATE_ANCHOR
        );
        const int state_anchor_owner_length = snprintf(
            state_anchor_owner_environment,
            sizeof(state_anchor_owner_environment),
            "BIM_LW2_FORMAL_STATE_ANCHOR_OWNER=%u",
            (unsigned)E1_FORMAL_STATE_ANCHOR_OWNER
        );
        if (environment_length <= 0
                || (size_t)environment_length >= sizeof(config_environment)
                || python_path_length <= 0
                || (size_t)python_path_length >= sizeof(python_path_environment)
                || python_sha_length <= 0
                || (size_t)python_sha_length >= sizeof(python_sha_environment)
                || state_anchor_length <= 0
                || (size_t)state_anchor_length >= sizeof(state_anchor_environment)
                || state_anchor_owner_length <= 0
                || (size_t)state_anchor_owner_length
                    >= sizeof(state_anchor_owner_environment)) {
            _exit(121);
        }
        char *const environment[] = {
            (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin",
            (char *)"HOME=/var/empty",
            (char *)"TMPDIR=/tmp",
            (char *)"LANG=C",
            (char *)"LC_ALL=C",
            (char *)"FORMAL_RUNTIME_TRUST=launcher-provisioned",
            config_environment,
            python_path_environment,
            python_sha_environment,
            state_anchor_environment,
            state_anchor_owner_environment,
            NULL,
        };
        char *before_arguments[] = {
            (char *)E1_BASH_PATH,
            (char *)"-p",
            (char *)"-c",
            (char *)"source /dev/fd/3",
            formal_guard_bound_path,
            (char *)"--before",
            (char *)"--run-id",
            formal_guard_run_id,
            (char *)"--state",
            formal_guard_state_path,
            NULL,
        };
        char *after_arguments[] = {
            (char *)E1_BASH_PATH,
            (char *)"-p",
            (char *)"-c",
            (char *)"source /dev/fd/3",
            formal_guard_bound_path,
            (char *)"--after",
            (char *)"--run-id",
            formal_guard_run_id,
            (char *)"--state",
            formal_guard_state_path,
            (char *)"--state-sha",
            formal_guard_state_sha256,
            (char *)"--state-device",
            state_device,
            (char *)"--state-inode",
            state_inode,
            NULL,
        };
        execve(E1_BASH_PATH,
            after ? after_arguments : before_arguments,
            environment);
        _exit(122);
    }
    active_child_pid = child;
    (void)close(null_fd);
    (void)close(output_pipe[1]);
    char *captured = read_bounded(
        output_pipe[0], E1_MAX_RESPONSE, response_length
    );
    (void)close(output_pipe[0]);
    int status = 0;
    pid_t waited;
    do {
        waited = waitpid(child, &status, 0);
    } while (waited < 0 && errno == EINTR);
    active_child_pid = -1;
    if (captured == NULL || waited != child || !WIFEXITED(status)) {
        free(captured);
        return false;
    }
    if (*response_length > 0U
            && captured[*response_length - 1U] == '\n') {
        captured[*response_length - 1U] = '\0';
        *response_length -= 1U;
    }
    *exit_status = WEXITSTATUS(status);
    *response = captured;
    return true;
}

static bool canonical_before_receipt(
    const char *response,
    size_t response_length,
    struct formal_guard_receipt *receipt
) {
    char state_sha256[65];
    unsigned long long state_device = 0U;
    unsigned long long state_inode = 0U;
    if (response == NULL || response_length == 0U || response[0] != '{'
            || response[response_length - 1U] != '}'
            || strchr(response, '\n') != NULL || strchr(response, '\r') != NULL
            || !unique_json_string_value(
                response, "stateSha256", state_sha256, sizeof(state_sha256))
            || !is_lower_hex(state_sha256, 64U)
            || !unique_json_unsigned_value(
                response, "stateDevice", &state_device)
            || !unique_json_unsigned_value(
                response, "stateInode", &state_inode)) {
        return false;
    }
    char expected[1024];
    const int expected_length = snprintf(
        expected, sizeof(expected),
        "{\"eligible\":false,\"releaseState\":\"NOT_RELEASED\","
        "\"runId\":\"%s\",\"schemaVersion\":"
        "\"BIM_LW2_FORMAL_ZERO_CHANGE_V1\",\"stateDevice\":%llu,"
        "\"stateInode\":%llu,\"stateSha256\":\"%s\","
        "\"status\":\"BEFORE_CAPTURED\"}",
        formal_guard_run_id, state_device, state_inode, state_sha256
    );
    if (expected_length <= 0 || (size_t)expected_length != response_length
            || memcmp(response, expected, response_length) != 0) {
        return false;
    }
    sha256_bytes(response, response_length, receipt->receipt_sha256);
    (void)memcpy(receipt->state_sha256, state_sha256, sizeof(state_sha256));
    receipt->state_device = state_device;
    receipt->state_inode = state_inode;
    return true;
}

static bool canonical_after_receipt(
    const char *response,
    size_t response_length,
    const char *expected_status,
    struct formal_guard_result_receipt *receipt
) {
    char result_sha256[65];
    char change_state[64];
    unsigned long long result_device = 0U;
    unsigned long long result_inode = 0U;
    const bool pass = expected_status != NULL
        && strcmp(expected_status, "PASS") == 0;
    if (response == NULL || response_length == 0U || response[0] != '{'
            || response[response_length - 1U] != '}'
            || strchr(response, '\n') != NULL || strchr(response, '\r') != NULL
            || !exact_unique_json_string_field(
                response, "schemaVersion",
                "BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1")
            || !exact_unique_json_string_field(
                response, "runId", formal_guard_run_id)
            || !exact_unique_json_string_field(
                response, "releaseState", "NOT_RELEASED")
            || !exact_unique_json_string_field(
                response, "status", expected_status)
            || !unique_json_string_value(
                response, "changeState", change_state,
                sizeof(change_state))
            || !valid_change_state(change_state, pass)
            || !exact_unique_json_boolean_field(response, "eligible", false)
            || !exact_unique_json_boolean_field(
                response, "integrityCheckPassed", pass)
            || !unique_json_string_value(
                response, "resultSha256", result_sha256,
                sizeof(result_sha256))
            || !is_lower_hex(result_sha256, 64U)
            || !unique_json_unsigned_value(
                response, "resultDevice", &result_device)
            || !unique_json_unsigned_value(
                response, "resultInode", &result_inode)) {
        return false;
    }
    char expected[2048];
    const int expected_length = snprintf(
        expected, sizeof(expected),
        "{\"changeState\":\"%s\","
        "\"eligible\":false,\"integrityCheckPassed\":%s,"
        "\"releaseState\":\"NOT_RELEASED\",\"resultDevice\":%llu,"
        "\"resultInode\":%llu,\"resultSha256\":\"%s\","
        "\"runId\":\"%s\",\"schemaVersion\":"
        "\"BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1\","
        "\"stateReceipt\":{\"device\":%llu,\"inode\":%llu,"
        "\"sha256\":\"%s\"},\"status\":\"%s\"}",
        change_state, pass ? "true" : "false",
        result_device, result_inode, result_sha256, formal_guard_run_id,
        formal_guard_state_device, formal_guard_state_inode,
        formal_guard_state_sha256, expected_status
    );
    if (expected_length <= 0 || (size_t)expected_length != response_length
            || memcmp(response, expected, response_length) != 0) {
        return false;
    }
    sha256_bytes(response, response_length, receipt->receipt_sha256);
    (void)memcpy(
        receipt->result_sha256, result_sha256,
        sizeof(receipt->result_sha256)
    );
    (void)memcpy(receipt->status, expected_status, strlen(expected_status) + 1U);
    (void)memcpy(
        receipt->change_state, change_state, strlen(change_state) + 1U
    );
    receipt->result_device = result_device;
    receipt->result_inode = result_inode;
    return true;
}

static bool validate_formal_result_file(
    const struct formal_guard_result_receipt *receipt
) {
    if (receipt == NULL || formal_guard_state_root_descriptor < 0) {
        return false;
    }
    char result_name[160];
    const int name_length = snprintf(
        result_name, sizeof(result_name),
        "%s-formal-state.json.result.json", formal_guard_run_id
    );
    if (name_length <= 0
            || (size_t)name_length >= sizeof(result_name)) {
        return false;
    }
    const int result_fd = openat(
        formal_guard_state_root_descriptor,
        result_name,
        O_RDONLY | O_NOFOLLOW
    );
    struct stat before;
    struct stat after;
    struct stat path_info;
    char result_sha256[65];
    const bool result_digest_valid = result_fd >= 0
        && sha256_fd(result_fd, result_sha256);
    size_t result_length = 0U;
    char *result = result_fd < 0 ? NULL
        : read_bounded(result_fd, 4U * 1024U * 1024U, &result_length);
    if (!result_digest_valid) {
        result_sha256[0] = '\0';
    }
    struct json_span schema_span;
    struct json_span changed_scopes_span;
    struct json_span difference_origin_span;
    struct json_span eligible_span;
    struct json_span integrity_span;
    struct json_span transient_span;
    struct json_span state_receipt_span;
    struct json_span before_guard_span;
    struct json_span final_guard_span;
    struct json_span before_helper_span;
    struct json_span final_helper_span;
    struct json_span before_runtime_span;
    struct json_span final_runtime_span;
    struct json_span before_snapshot_sha_span;
    struct json_span after_snapshot_sha_span;
    struct json_span evidence_meaning_span;
    struct json_span verified_at_span;
    size_t key_count = 0U;
    char result_status[5];
    char result_change_state[64];
    struct formal_file_identity before_guard;
    struct formal_file_identity final_guard;
    struct formal_file_identity before_helper;
    struct formal_file_identity final_helper;
    char expected_state_receipt[320];
    const int expected_state_receipt_length = snprintf(
        expected_state_receipt, sizeof(expected_state_receipt),
        "{\"device\":%llu,\"inode\":%llu,\"sha256\":\"%s\"}",
        formal_guard_state_device,
        formal_guard_state_inode,
        formal_guard_state_sha256
    );
    const bool pass = strcmp(receipt->status, "PASS") == 0;
    const bool structure_valid =
        strict_top_level_json_field_span(
            result, "schemaVersion", &schema_span, &key_count)
        && key_count == 21U
        && json_span_equals(
            &schema_span, "\"BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1\"")
        && strict_top_level_json_string_value(
            result, "status", result_status, sizeof(result_status), NULL)
        && strcmp(result_status, receipt->status) == 0
        && strict_top_level_json_string_value(
            result, "changeState", result_change_state,
            sizeof(result_change_state), NULL)
        && strcmp(result_change_state, receipt->change_state) == 0
        && valid_change_state(result_change_state, pass)
        && exact_top_level_json_string_field(
            result, "runId", formal_guard_run_id)
        && exact_top_level_json_string_field(
            result, "releaseState", "NOT_RELEASED")
        && strict_top_level_json_field_span(
            result, "changedScopes", &changed_scopes_span, NULL)
        && validate_changed_scopes(&changed_scopes_span, pass)
        && strict_top_level_json_field_span(
            result, "differenceOrigin", &difference_origin_span, NULL)
        && json_span_equals(
            &difference_origin_span,
            pass ? "null" : "\"UNKNOWN_ORIGIN\"")
        && strict_top_level_json_field_span(
            result, "eligible", &eligible_span, NULL)
        && json_span_equals(&eligible_span, "false")
        && strict_top_level_json_field_span(
            result, "integrityCheckPassed", &integrity_span, NULL)
        && json_span_equals(&integrity_span, pass ? "true" : "false")
        && strict_top_level_json_field_span(
            result, "provesNoTransientWrites", &transient_span, NULL)
        && json_span_equals(&transient_span, "false")
        && strict_top_level_json_field_span(
            result, "stateReceipt", &state_receipt_span, NULL)
        && expected_state_receipt_length > 0
        && (size_t)expected_state_receipt_length
            < sizeof(expected_state_receipt)
        && json_span_equals(&state_receipt_span, expected_state_receipt)
        && strict_top_level_json_field_span(
            result, "beforeGuardIdentity", &before_guard_span, NULL)
        && strict_top_level_json_field_span(
            result, "finalGuardIdentity", &final_guard_span, NULL)
        && parse_formal_file_identity(&before_guard_span, &before_guard)
        && parse_formal_file_identity(&final_guard_span, &final_guard)
        && formal_identity_equals(
            &before_guard, formal_guard_expected_sha256,
            formal_guard_expected_device, formal_guard_expected_inode,
            formal_guard_expected_mode)
        && (!pass || formal_identity_equals(
            &final_guard, formal_guard_expected_sha256,
            formal_guard_expected_device, formal_guard_expected_inode,
            formal_guard_expected_mode))
        && strict_top_level_json_field_span(
            result, "beforeSnapshotHelperIdentity", &before_helper_span, NULL)
        && strict_top_level_json_field_span(
            result, "finalSnapshotHelperIdentity", &final_helper_span, NULL)
        && parse_formal_file_identity(&before_helper_span, &before_helper)
        && parse_formal_file_identity(&final_helper_span, &final_helper)
        && formal_identity_equals(
            &before_helper, formal_helper_expected_sha256,
            formal_helper_expected_device, formal_helper_expected_inode,
            formal_helper_expected_mode)
        && (!pass || formal_identity_equals(
            &final_helper, formal_helper_expected_sha256,
            formal_helper_expected_device, formal_helper_expected_inode,
            formal_helper_expected_mode))
        && strict_top_level_json_field_span(
            result, "beforePythonRuntimeIdentity", &before_runtime_span, NULL)
        && strict_top_level_json_field_span(
            result, "finalPythonRuntimeIdentity", &final_runtime_span, NULL)
        && before_runtime_span.length > 2U && before_runtime_span.start[0] == '{'
        && final_runtime_span.length > 2U && final_runtime_span.start[0] == '{'
        && strict_top_level_json_field_span(
            result, "beforeSnapshotSha256", &before_snapshot_sha_span, NULL)
        && json_span_is_hex_string_or_null(&before_snapshot_sha_span, false)
        && strict_top_level_json_field_span(
            result, "afterSnapshotSha256", &after_snapshot_sha_span, NULL)
        && json_span_is_hex_string_or_null(
            &after_snapshot_sha_span,
            !pass && strcmp(result_change_state, "UNKNOWN_ORIGIN") != 0)
        && strict_top_level_json_field_span(
            result, "evidenceMeaning", &evidence_meaning_span, NULL)
        && json_span_equals(
            &evidence_meaning_span, "\"FINAL_STATE_UNCHANGED\"")
        && strict_top_level_json_field_span(
            result, "verifiedAt", &verified_at_span, NULL)
        && json_span_is_nonempty_string(&verified_at_span);
    const bool valid = structure_valid && result_fd >= 0
        && result_digest_valid
        && fstat(result_fd, &before) == 0
        && fstat(result_fd, &after) == 0
        && fstatat(
            formal_guard_state_root_descriptor,
            result_name,
            &path_info,
            AT_SYMLINK_NOFOLLOW
        ) == 0
        && S_ISREG(before.st_mode)
        && before.st_uid == formal_guard_real_uid
        && before.st_nlink == 1U
        && (before.st_mode & 07777U) == 0600
        && before.st_dev == after.st_dev
        && before.st_ino == after.st_ino
        && before.st_size == after.st_size
        && before.st_mtime == after.st_mtime
        && before.st_dev == path_info.st_dev
        && before.st_ino == path_info.st_ino
        && (unsigned long long)before.st_dev == receipt->result_device
        && (unsigned long long)before.st_ino == receipt->result_inode
        && strcmp(result_sha256, receipt->result_sha256) == 0
        && extended_acl_fd_state(result_fd) == 0;
    if (result_fd >= 0) {
        (void)close(result_fd);
    }
    free(result);
    return valid;
}

static bool run_formal_after(bool require_pass, char output_sha256[65]) {
    if (!formal_guard_armed || formal_guard_after_attempted) {
        return false;
    }
    formal_guard_after_attempted = true;
    char *response = NULL;
    size_t response_length = 0U;
    int exit_status = -1;
    const bool executed = run_formal_guard_process(
        true, &response, &response_length, &exit_status
    );
    struct formal_guard_result_receipt pass_receipt;
    const bool exact_pass = executed && exit_status == 0
        && canonical_after_receipt(
            response, response_length, "PASS", &pass_receipt
        )
        && validate_formal_result_file(&pass_receipt);
    if (exact_pass) {
        (void)memcpy(
            output_sha256,
            pass_receipt.receipt_sha256,
            sizeof(pass_receipt.receipt_sha256)
        );
    }
    formal_guard_last_failure_canonical = false;
    if (executed && exit_status == 1 && response != NULL) {
        struct formal_guard_result_receipt fail_receipt;
        const bool canonical_fail = canonical_after_receipt(
                response, response_length, "FAIL", &fail_receipt)
            && validate_formal_result_file(&fail_receipt);
        formal_guard_last_failure_canonical = canonical_fail;
        if (!canonical_fail) {
            output_sha256[0] = '\0';
        } else {
            (void)memcpy(
                output_sha256,
                fail_receipt.receipt_sha256,
                sizeof(fail_receipt.receipt_sha256)
            );
        }
    }
    free(response);
    formal_guard_armed = false;
    return exact_pass && (!require_pass || termination_signal == 0);
}

static bool occurs_exactly_once(const char *payload, const char *fragment) {
    const char *first = payload == NULL ? NULL : strstr(payload, fragment);
    return first != NULL && strstr(first + strlen(fragment), fragment) == NULL;
}

static bool run_formal_before(
    const struct directory_binding *state_root,
    const struct file_binding *formal_config,
    const struct file_binding *formal_guard,
    const struct file_binding *snapshot_helper,
    uid_t owner,
    char receipt_sha256[65]
) {
    char state_name[96];
    char result_name[128];
    const int state_name_length = snprintf(
        state_name, sizeof(state_name), "%s-formal-state.json",
        formal_guard_run_id
    );
    const int result_name_length = snprintf(
        result_name, sizeof(result_name), "%s.result.json", state_name
    );
    const int state_path_length = snprintf(
        formal_guard_state_path, sizeof(formal_guard_state_path),
        "%s/%s", state_root->path, state_name
    );
    struct stat unexpected;
    if (state_name_length <= 0
            || (size_t)state_name_length >= sizeof(state_name)
            || result_name_length <= 0
            || (size_t)result_name_length >= sizeof(result_name)
            || state_path_length <= 0
            || (size_t)state_path_length >= sizeof(formal_guard_state_path)
            || fstatat(state_root->descriptor, state_name, &unexpected,
                AT_SYMLINK_NOFOLLOW) == 0
            || errno != ENOENT
            || fstatat(state_root->descriptor, result_name, &unexpected,
                AT_SYMLINK_NOFOLLOW) == 0
            || errno != ENOENT) {
        return false;
    }
    char *response = NULL;
    size_t response_length = 0U;
    int exit_status = -1;
    struct formal_guard_receipt receipt;
    const bool executed = run_formal_guard_process(
        false, &response, &response_length, &exit_status
    );
    const bool canonical = executed && exit_status == 0
        && canonical_before_receipt(response, response_length, &receipt);
    free(response);
    if (!canonical) {
        return false;
    }
    const int state_fd = openat(
        state_root->descriptor, state_name, O_RDONLY | O_NOFOLLOW
    );
    struct stat state_info;
    char state_sha256[65];
    const bool state_digest_valid = state_fd >= 0
        && sha256_fd(state_fd, state_sha256);
    size_t state_length = 0U;
    char *state = state_fd < 0 ? NULL
        : read_bounded(state_fd, 4U * 1024U * 1024U, &state_length);
    if (!state_digest_valid) {
        state_sha256[0] = '\0';
    }
    bool valid = state_fd >= 0
        && state_digest_valid
        && fstat(state_fd, &state_info) == 0
        && S_ISREG(state_info.st_mode)
        && state_info.st_uid == owner
        && state_info.st_nlink == 1U
        && (state_info.st_mode & 07777U) == 0600
        && (unsigned long long)state_info.st_dev == receipt.state_device
        && (unsigned long long)state_info.st_ino == receipt.state_inode
        && strcmp(state_sha256, receipt.state_sha256) == 0
        && exact_top_level_json_string_field(
            state, "schemaVersion", "BIM_LW2_FORMAL_ZERO_CHANGE_V1")
        && exact_top_level_json_string_field(
            state, "runId", formal_guard_run_id)
        && exact_top_level_json_string_field(
            state, "releaseState", "NOT_RELEASED")
        && exact_top_level_json_string_field(
            state, "phase", "BEFORE_CAPTURED");
    char config_path_sha256[65];
    sha256_bytes(
        formal_config->path, strlen(formal_config->path),
        config_path_sha256
    );
    char guard_identity[512];
    char helper_identity[512];
    char config_identity[640];
    const int guard_identity_length = snprintf(
        guard_identity, sizeof(guard_identity),
        "\"guardIdentity\":{\"device\":%llu,\"inode\":%llu,"
        "\"mode\":%u,\"sha256\":\"%s\"}",
        (unsigned long long)formal_guard->info.st_dev,
        (unsigned long long)formal_guard->info.st_ino,
        (unsigned)(formal_guard->info.st_mode & 07777U),
        formal_guard->sha256
    );
    const int helper_identity_length = snprintf(
        helper_identity, sizeof(helper_identity),
        "\"snapshotHelperIdentity\":{\"device\":%llu,"
        "\"inode\":%llu,\"mode\":%u,\"sha256\":\"%s\"}",
        (unsigned long long)snapshot_helper->info.st_dev,
        (unsigned long long)snapshot_helper->info.st_ino,
        (unsigned)(snapshot_helper->info.st_mode & 07777U),
        snapshot_helper->sha256
    );
    const int config_identity_length = snprintf(
        config_identity, sizeof(config_identity),
        "\"snapshotConfigIdentity\":{\"device\":%llu,"
        "\"inode\":%llu,\"mode\":%u,\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\"}",
        (unsigned long long)formal_config->info.st_dev,
        (unsigned long long)formal_config->info.st_ino,
        (unsigned)(formal_config->info.st_mode & 07777U),
        config_path_sha256, formal_config->sha256
    );
    valid = valid
        && guard_identity_length > 0
        && (size_t)guard_identity_length < sizeof(guard_identity)
        && helper_identity_length > 0
        && (size_t)helper_identity_length < sizeof(helper_identity)
        && config_identity_length > 0
        && (size_t)config_identity_length < sizeof(config_identity)
        && occurs_exactly_once(state, guard_identity)
        && occurs_exactly_once(state, helper_identity)
        && occurs_exactly_once(state, config_identity);
    if (state_fd >= 0) {
        (void)close(state_fd);
    }
    free(state);
    if (!valid) {
        return false;
    }
    (void)memcpy(
        formal_guard_state_sha256,
        receipt.state_sha256,
        sizeof(formal_guard_state_sha256)
    );
    formal_guard_state_device = receipt.state_device;
    formal_guard_state_inode = receipt.state_inode;
    (void)memcpy(
        receipt_sha256, receipt.receipt_sha256,
        sizeof(receipt.receipt_sha256)
    );
    formal_guard_armed = true;
    return true;
}

static void validate_subcap_receipt(
    const char *path,
    const char *purpose,
    const char *capability_sha256,
    const char *run_id,
    char receipt_sha256[65]
) {
    char canonical[PATH_MAX];
    struct file_binding binding = { .descriptor = -1 };
    struct stat after;
    struct stat current;
    if (!canonical_absolute(path, canonical) || !root_parent_chain(path)) {
        fail_closed("sub-capability receipt path is unsafe");
    }
    binding.descriptor = open(path, O_RDONLY | O_NOFOLLOW);
    if (binding.descriptor < 0 || fstat(binding.descriptor, &binding.info) != 0
            || !S_ISREG(binding.info.st_mode) || binding.info.st_uid != 0
            || (binding.info.st_mode & 07777U) != 0400
            || extended_acl_state(path) != 0
            || !sha256_fd(binding.descriptor, receipt_sha256)
            || fstat(binding.descriptor, &after) != 0
            || lstat(path, &current) != 0
            || binding.info.st_dev != after.st_dev
            || binding.info.st_ino != after.st_ino
            || binding.info.st_size != after.st_size
            || binding.info.st_mtime != after.st_mtime
            || binding.info.st_dev != current.st_dev
            || binding.info.st_ino != current.st_ino) {
        if (binding.descriptor >= 0) {
            (void)close(binding.descriptor);
        }
        fail_closed("sub-capability receipt is unsafe");
    }
    size_t length = 0U;
    char *payload = read_bounded(binding.descriptor, 64U * 1024U, &length);
    (void)close(binding.descriptor);
    char expected[2048];
    const int expected_length = snprintf(
        expected, sizeof(expected),
        "{\"schemaVersion\":\"BIM_LW2_E1_SUBCAP_CONSUMPTION_RECEIPT_V1\","
        "\"status\":\"CONSUMED\",\"purpose\":\"%s\","
        "\"runId\":\"%s\",\"capability\":\"%s\"}",
        purpose, run_id, capability_sha256
    );
    if (payload == NULL || expected_length <= 0
            || (size_t)expected_length >= sizeof(expected)
            || length != (size_t)expected_length
            || memcmp(payload, expected, length) != 0) {
        free(payload);
        fail_closed("sub-capability receipt is not exact canonical JSON");
    }
    free(payload);
}

static void validate_run_canary_receipt(
    int run_root_fd,
    const char *run_root_path,
    uid_t real_uid,
    const char *capability,
    const char *run_id,
    const struct executable_snapshot *executor,
    const char executor_path_sha256[65],
    const struct executable_snapshot *runner,
    const char runner_path_sha256[65],
    char receipt_sha256[65]
) {
    const char *name = "canary-capability.receipt.json";
    char path[PATH_MAX];
    const int path_length = snprintf(
        path, sizeof(path), "%s/%s", run_root_path, name
    );
    const int descriptor = openat(run_root_fd, name, O_RDONLY | O_NOFOLLOW);
    struct stat before;
    struct stat after;
    struct stat current;
    if (path_length <= 0 || (size_t)path_length >= sizeof(path)
            || descriptor < 0 || fstat(descriptor, &before) != 0
            || !S_ISREG(before.st_mode) || before.st_uid != real_uid
            || (before.st_mode & 07777U) != 0400 || before.st_nlink != 1U
            || extended_acl_state(path) != 0
            || !sha256_fd(descriptor, receipt_sha256)
            || fstat(descriptor, &after) != 0
            || fstatat(run_root_fd, name, &current, AT_SYMLINK_NOFOLLOW) != 0
            || before.st_dev != after.st_dev || before.st_ino != after.st_ino
            || before.st_size != after.st_size || before.st_mtime != after.st_mtime
            || before.st_dev != current.st_dev || before.st_ino != current.st_ino) {
        if (descriptor >= 0) (void)close(descriptor);
        fail_closed("run-owned canary receipt is unsafe");
    }
    size_t length = 0U;
    char *payload = read_bounded(descriptor, 64U * 1024U, &length);
    (void)close(descriptor);
    char expected[2048];
    const int expected_length = snprintf(
        expected, sizeof(expected),
        "{\"schemaVersion\":\"BIM_LW2_E1_CANARY_CONSUMPTION_RECEIPT_V1\","
        "\"status\":\"CONSUMED\",\"purpose\":\"RUN_TWO_IFC_CANARY\","
        "\"runId\":\"%s\",\"projectId\":505,"
        "\"sourceFileIds\":[18497,18498],"
        "\"sourceObjectVersionIds\":[11458,11459],"
        "\"capability\":\"%s\","
        "\"executor\":{\"pathSha256\":\"%s\",\"sha256\":\"%s\","
        "\"device\":%llu,\"inode\":%llu,\"mode\":%u},"
        "\"prebuiltTestRunner\":{\"pathSha256\":\"%s\",\"sha256\":\"%s\","
        "\"device\":%llu,\"inode\":%llu,\"mode\":%u}}",
        run_id, capability,
        executor_path_sha256, executor->sha256,
        (unsigned long long)executor->info.st_dev,
        (unsigned long long)executor->info.st_ino,
        (unsigned)(executor->info.st_mode & 07777U),
        runner_path_sha256, runner->sha256,
        (unsigned long long)runner->info.st_dev,
        (unsigned long long)runner->info.st_ino,
        (unsigned)(runner->info.st_mode & 07777U)
    );
    if (payload == NULL || expected_length <= 0
            || (size_t)expected_length >= sizeof(expected)
            || length != (size_t)expected_length
            || memcmp(payload, expected, length) != 0) {
        free(payload);
        fail_closed("run-owned canary receipt is not exact canonical JSON");
    }
    free(payload);
}

static bool append_artifact_format(
    char *payload,
    size_t capacity,
    size_t *used,
    const char *format,
    ...
) {
    if (payload == NULL || used == NULL || *used >= capacity) return false;
    va_list arguments;
    va_start(arguments, format);
    const int count = vsnprintf(
        payload + *used, capacity - *used, format, arguments
    );
    va_end(arguments);
    if (count < 0 || (size_t)count >= capacity - *used) return false;
    *used += (size_t)count;
    return true;
}

static int open_artifact_directory_at(
    int parent,
    const char *name,
    uid_t owner
) {
    const int descriptor = openat(
        parent, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    struct stat info;
    if (descriptor < 0 || fstat(descriptor, &info) != 0
            || !S_ISDIR(info.st_mode) || info.st_uid != owner
            || (info.st_mode & 0022U) != 0U
            || extended_acl_fd_state(descriptor) != 0) {
        if (descriptor >= 0) (void)close(descriptor);
        return -1;
    }
    return descriptor;
}

static int open_artifact_package_directory(
    int run_root_fd,
    unsigned long long file_id,
    uid_t owner
) {
    char file_component[32];
    const int count = snprintf(
        file_component, sizeof(file_component), "%llu", file_id
    );
    if (count <= 0 || (size_t)count >= sizeof(file_component)) return -1;
    int current = open_artifact_directory_at(
        run_root_fd, "attempts", owner
    );
    if (current < 0) return -1;
    const char *const components[] = {
        file_component,
        "output",
        "fragments-candidate-stage",
        "candidate-package",
    };
    for (size_t index = 0U;
            index < sizeof(components) / sizeof(components[0]); ++index) {
        const int next = open_artifact_directory_at(
            current, components[index], owner
        );
        (void)close(current);
        if (next < 0) return -1;
        current = next;
    }
    return current;
}

static bool artifact_name_is_expected(const char *name) {
    for (size_t index = 0U; index < E1_ARTIFACT_COUNT; ++index) {
        if (strcmp(name, E1_ARTIFACT_NAMES[index]) == 0) return true;
    }
    return false;
}

static bool artifact_directory_is_exact(int package_fd) {
    const int scan_fd = openat(
        package_fd, ".", O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    DIR *directory = scan_fd < 0 ? NULL : fdopendir(scan_fd);
    if (directory == NULL) {
        if (scan_fd >= 0) (void)close(scan_fd);
        return false;
    }
    size_t count = 0U;
    bool valid = true;
    struct dirent *entry;
    while ((entry = readdir(directory)) != NULL) {
        if (strcmp(entry->d_name, ".") == 0
                || strcmp(entry->d_name, "..") == 0) {
            continue;
        }
        if (!artifact_name_is_expected(entry->d_name)) {
            valid = false;
            break;
        }
        ++count;
    }
    if (closedir(directory) != 0) valid = false;
    return valid && count == E1_ARTIFACT_COUNT;
}

static bool artifact_package_identity_is_stable(
    int run_root_fd,
    unsigned long long file_id,
    uid_t owner,
    int package_fd,
    const struct stat *before
) {
    struct stat after;
    struct stat current;
    const int current_fd = open_artifact_package_directory(
        run_root_fd, file_id, owner
    );
    const bool stable = before != NULL
        && fstat(package_fd, &after) == 0
        && current_fd >= 0
        && fstat(current_fd, &current) == 0
        && extended_acl_fd_state(package_fd) == 0
        && extended_acl_fd_state(current_fd) == 0
        && same_artifact_identity(before, &after)
        && same_artifact_identity(before, &current)
        && artifact_directory_is_exact(package_fd)
        && artifact_directory_is_exact(current_fd);
    if (current_fd >= 0) (void)close(current_fd);
    return stable;
}

static bool load_artifact_receipt_identities(
    int run_root_fd,
    unsigned long long file_id,
    int package_fd,
    const char *package_path,
    uid_t owner,
    struct artifact_identity artifacts[E1_ARTIFACT_COUNT]
) {
    struct stat package_before;
    if (fstat(package_fd, &package_before) != 0
            || extended_acl_fd_state(package_fd) != 0
            || !artifact_directory_is_exact(package_fd)
            || extended_acl_state(package_path) != 0) {
        return false;
    }
    for (size_t index = 0U; index < E1_ARTIFACT_COUNT; ++index) {
        const char *name = E1_ARTIFACT_NAMES[index];
        char path[PATH_MAX];
        const int path_length = snprintf(
            path, sizeof(path), "%s/%s", package_path, name
        );
        const int descriptor = openat(
            package_fd, name, O_RDONLY | O_NOFOLLOW
        );
        struct stat before;
        struct stat after;
        struct stat current;
        const bool valid = path_length > 0
            && (size_t)path_length < sizeof(path)
            && descriptor >= 0
            && fstat(descriptor, &before) == 0
            && S_ISREG(before.st_mode)
            && before.st_uid == owner
            && before.st_nlink == 1U
            && before.st_size > 0
            && (before.st_mode & 0022U) == 0U
            && extended_acl_fd_state(descriptor) == 0
            && extended_acl_state(path) == 0
            && sha256_fd(descriptor, artifacts[index].sha256)
            && fstat(descriptor, &after) == 0
            && fstatat(package_fd, name, &current, AT_SYMLINK_NOFOLLOW) == 0
            && same_artifact_identity(&before, &after)
            && same_artifact_identity(&before, &current);
        if (descriptor >= 0) (void)close(descriptor);
        if (!valid) return false;
        artifacts[index].name = name;
        artifacts[index].size_bytes =
            (unsigned long long)before.st_size;
    }
    return artifact_directory_is_exact(package_fd)
        && artifact_package_identity_is_stable(
            run_root_fd, file_id, owner, package_fd, &package_before
        );
}

static bool append_artifact_receipt_package(
    char *payload,
    size_t capacity,
    size_t *used,
    unsigned long long file_id,
    unsigned long long source_object_version_id,
    const struct artifact_identity artifacts[E1_ARTIFACT_COUNT]
) {
    if (!append_artifact_format(
            payload, capacity, used,
            "{\"fileId\":%llu,\"sourceObjectVersionId\":%llu,"
            "\"artifactCount\":9,\"artifacts\":[",
            file_id, source_object_version_id)) {
        return false;
    }
    for (size_t index = 0U; index < E1_ARTIFACT_COUNT; ++index) {
        if (!append_artifact_format(
                payload, capacity, used,
                "%s{\"name\":\"%s\",\"sizeBytes\":%llu,"
                "\"sha256\":\"%s\"}",
                index == 0U ? "" : ",",
                artifacts[index].name,
                artifacts[index].size_bytes,
                artifacts[index].sha256)) {
            return false;
        }
    }
    return append_artifact_format(payload, capacity, used, "]}");
}

static void validate_run_artifact_receipt(
    int run_root_fd,
    const char *run_root_path,
    uid_t real_uid,
    const char *run_id,
    char receipt_sha256[65],
    char **retained_payload,
    size_t *retained_length
) {
    const char *name = "artifact-package.receipt.json";
    char receipt_path[PATH_MAX];
    char package_path_18497[PATH_MAX];
    char package_path_18498[PATH_MAX];
    const int receipt_path_length = snprintf(
        receipt_path, sizeof(receipt_path), "%s/%s", run_root_path, name
    );
    const int package_path_18497_length = snprintf(
        package_path_18497, sizeof(package_path_18497),
        "%s/attempts/18497/output/fragments-candidate-stage/candidate-package",
        run_root_path
    );
    const int package_path_18498_length = snprintf(
        package_path_18498, sizeof(package_path_18498),
        "%s/attempts/18498/output/fragments-candidate-stage/candidate-package",
        run_root_path
    );
    const int descriptor = openat(
        run_root_fd, name, O_RDONLY | O_NOFOLLOW
    );
    struct stat before;
    struct stat after;
    struct stat current;
    if (receipt_path_length <= 0
            || (size_t)receipt_path_length >= sizeof(receipt_path)
            || package_path_18497_length <= 0
            || (size_t)package_path_18497_length >= sizeof(package_path_18497)
            || package_path_18498_length <= 0
            || (size_t)package_path_18498_length >= sizeof(package_path_18498)
            || descriptor < 0 || fstat(descriptor, &before) != 0
            || !S_ISREG(before.st_mode) || before.st_uid != real_uid
            || (before.st_mode & 07777U) != 0400 || before.st_nlink != 1U
            || extended_acl_fd_state(descriptor) != 0
            || extended_acl_state(receipt_path) != 0
            || !sha256_fd(descriptor, receipt_sha256)
            || fstat(descriptor, &after) != 0
            || fstatat(run_root_fd, name, &current, AT_SYMLINK_NOFOLLOW) != 0
            || !same_artifact_identity(&before, &after)
            || !same_artifact_identity(&before, &current)) {
        if (descriptor >= 0) (void)close(descriptor);
        fail_closed("run-owned artifact receipt is unsafe");
    }
    size_t length = 0U;
    char *payload = read_bounded(descriptor, 64U * 1024U, &length);
    (void)close(descriptor);

    struct artifact_identity artifacts_18497[E1_ARTIFACT_COUNT];
    struct artifact_identity artifacts_18498[E1_ARTIFACT_COUNT];
    const int package_18497 = open_artifact_package_directory(
        run_root_fd, 18497ULL, real_uid
    );
    const int package_18498 = open_artifact_package_directory(
        run_root_fd, 18498ULL, real_uid
    );
    const bool loaded = package_18497 >= 0 && package_18498 >= 0
        && load_artifact_receipt_identities(
            run_root_fd, 18497ULL, package_18497,
            package_path_18497, real_uid, artifacts_18497)
        && load_artifact_receipt_identities(
            run_root_fd, 18498ULL, package_18498,
            package_path_18498, real_uid, artifacts_18498);
    if (package_18497 >= 0) (void)close(package_18497);
    if (package_18498 >= 0) (void)close(package_18498);

    char expected[8192];
    size_t expected_length = 0U;
    const bool canonical = loaded
        && append_artifact_format(
            expected, sizeof(expected), &expected_length,
            "{\"schemaVersion\":\"BIM_LW2_E1_ARTIFACT_RECEIPT_V1\","
            "\"status\":\"ARTIFACTS_VERIFIED\",\"runId\":\"%s\","
            "\"packageCount\":2,\"packages\":[",
            run_id)
        && append_artifact_receipt_package(
            expected, sizeof(expected), &expected_length,
            18497ULL, 11458ULL, artifacts_18497)
        && append_artifact_format(
            expected, sizeof(expected), &expected_length, ",")
        && append_artifact_receipt_package(
            expected, sizeof(expected), &expected_length,
            18498ULL, 11459ULL, artifacts_18498)
        && append_artifact_format(
            expected, sizeof(expected), &expected_length,
            "],\"worker\":\"OFF\",\"release\":\"NOT_RELEASED\"}"
        );
    if (!canonical || payload == NULL || length != expected_length
            || memcmp(payload, expected, expected_length) != 0) {
        free(payload);
        fail_closed("run-owned artifact receipt is not exact canonical JSON");
    }
    *retained_payload = payload;
    *retained_length = length;
}

static bool reap_exited_descendants(void) {
    for (;;) {
        int status = 0;
        const pid_t reaped = waitpid(-1, &status, WNOHANG);
        if (reaped > 0) continue;
        if (reaped == 0 || errno == ECHILD) return true;
        if (errno == EINTR) continue;
        return false;
    }
}

static bool wait_for_process_guarded_child(
    pid_t child,
    int result_fd,
    uid_t worker_uid,
    pid_t launcher_pid,
    unsigned long long launcher_start_time,
    struct process_registry *registry,
    struct process_scan_result *last_execution_scan,
    unsigned long long *execution_scan_count,
    char **result_output
) {
    const int current_flags = fcntl(result_fd, F_GETFL);
    if (current_flags < 0
            || fcntl(result_fd, F_SETFL, current_flags | O_NONBLOCK) != 0) {
        return false;
    }
    char output[4097];
    size_t used = 0U;
    int child_status = 0;
    bool child_exited = false;
    bool pipe_closed = false;
    bool guard_valid = true;
    unsigned int post_exit_drain_rounds = 0U;
    unsigned int guard_failure_rounds = 0U;
    while (!child_exited || !pipe_closed) {
        if (termination_signal != 0) guard_valid = false;
        for (;;) {
            const ssize_t count = read(
                result_fd, output + used, sizeof(output) - used - 1U
            );
            if (count > 0) {
                used += (size_t)count;
                if (used + 1U >= sizeof(output)) {
                    guard_valid = false;
                }
                continue;
            }
            if (count == 0) pipe_closed = true;
            else if (errno != EAGAIN && errno != EWOULDBLOCK
                    && errno != EINTR) {
                guard_valid = false;
            }
            break;
        }
        struct process_scan_result scan;
        if (!scan_worker_processes(
                E1_PROC_ROOT, true, worker_uid, launcher_pid,
                launcher_start_time, PROCESS_SCAN_EXECUTION, registry,
                &scan)) {
            guard_valid = false;
        } else {
            *last_execution_scan = scan;
            ++(*execution_scan_count);
        }
        if (!guard_valid) {
            (void)kill(-child, SIGKILL);
            (void)kill(child, SIGKILL);
            if (!child_exited) ++guard_failure_rounds;
        }
        if (!child_exited) {
            pid_t waited;
            do {
                waited = waitpid(child, &child_status, WNOHANG);
            } while (waited < 0 && errno == EINTR);
            if (waited == child) child_exited = true;
            else if (waited < 0) guard_valid = false;
        }
        if (!guard_valid && child_exited) break;
        if (!guard_valid && !child_exited
                && guard_failure_rounds >= E1_GUARD_FAILURE_ROUNDS) {
            break;
        }
        if (child_exited && !pipe_closed
                && ++post_exit_drain_rounds
                    >= E1_RESULT_PIPE_POST_EXIT_ROUNDS) {
            break;
        }
        if (!child_exited || !pipe_closed) {
            const struct timespec interval = {
                .tv_sec = 0,
                .tv_nsec = 100000000L,
            };
            if (nanosleep(&interval, NULL) != 0 && errno != EINTR) {
                guard_valid = false;
            }
        }
    }
    output[used] = '\0';
    if (!guard_valid || !child_exited || !WIFEXITED(child_status)
            || WEXITSTATUS(child_status) != 0 || termination_signal != 0
            || strcmp(output, "BIM_LW2_E1_NATIVE_CHILD_COMPLETE_V1") != 0) {
        return false;
    }
    *result_output = strdup(output);
    return *result_output != NULL;
}

static int run_launch(int argc, char *const argv[]) {
    if (!configuration_ready()) {
        fail_not_provisioned("E1 native launcher is UNCONFIGURED");
    }
    if (geteuid() != 0 || getuid() == 0) {
        fail_not_provisioned("root-owned setuid E1 launcher is not installed");
    }
    struct worker_identity worker_identity;
    if (!bind_dedicated_worker_identity(&worker_identity)) {
        fail_not_provisioned(
            "dedicated non-login E1 worker identity is unavailable"
        );
    }
    const struct launch_options options = parse_launch_options(argc, argv);
    const uid_t real_uid = worker_identity.uid;
    const gid_t real_gid = worker_identity.gid;
    const pid_t launcher_pid = getpid();
    struct process_registry process_registry = {0};
#if defined(__linux__)
    int child_subreaper = 0;
    if (prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0) != 0
            || prctl(PR_GET_CHILD_SUBREAPER, &child_subreaper, 0, 0, 0) != 0
            || child_subreaper != 1) {
        fail_not_provisioned("E1 process subreaper could not be armed");
    }
#else
    fail_not_provisioned("E1 production launch requires Linux /proc");
#endif
    struct process_scan_result startup_process_scan;
    if (!scan_worker_processes(
            E1_PROC_ROOT, true, real_uid, launcher_pid, 0U,
            PROCESS_SCAN_STARTUP, &process_registry,
            &startup_process_scan)) {
        fail_not_provisioned(
            "dedicated E1 worker account already owns another process"
        );
    }
    arm_worker_process_quiescence(
        real_uid, launcher_pid, startup_process_scan.launcher_start_time,
        &process_registry
    );

    struct file_binding launcher;
    struct file_binding helper;
    struct file_binding wrapper;
    struct file_binding exporter;
    struct file_binding runtime;
    struct file_binding canary_executor;
    struct file_binding canary_script;
    struct file_binding canary_runner;
    struct file_binding formal_config;
    struct file_binding formal_guard;
    struct file_binding formal_snapshot_helper;
    struct file_binding formal_python;
    struct directory_binding formal_state_root = { .descriptor = -1 };
    struct file_binding authorization;
    struct file_binding signed_iam_receipt;
    struct file_binding e0_receipt;
    if (!bind_running_launcher(&launcher)
            || !bind_file(E1_CONSUMPTION_HELPER_PATH,
            E1_CONSUMPTION_HELPER_SHA256, 0555, &helper)
            || !bind_file(E1_WRAPPER_PATH, E1_WRAPPER_SHA256, 0500, &wrapper)
            || !bind_file(E1_SOURCE_EXPORTER_PATH,
                E1_SOURCE_EXPORTER_SHA256, 0555, &exporter)
            || !bind_file(E1_ROOTLESS_RUNTIME_PATH,
                E1_ROOTLESS_RUNTIME_SHA256, 0555, &runtime)
            || !bind_file(E1_CANARY_EXECUTOR_PATH,
                E1_CANARY_EXECUTOR_SHA256, 0555, &canary_executor)
            || !bind_file(E1_CANARY_SCRIPT_PATH,
                E1_CANARY_SCRIPT_SHA256, 0500, &canary_script)
            || !bind_file(E1_CANARY_RUNNER_PATH,
                E1_CANARY_RUNNER_SHA256, 0555, &canary_runner)
            || !exact_formal_guard_layout(
                options.formal_guard, options.formal_snapshot_helper)
            || !bind_user_file(options.formal_config,
                options.formal_config_sha256, 0600, real_uid,
                &formal_config)
            || !bind_user_file(options.formal_guard,
                options.formal_guard_sha256, 0755, real_uid,
                &formal_guard)
            || !bind_user_file(options.formal_snapshot_helper,
                options.formal_snapshot_helper_sha256, 0644, real_uid,
                &formal_snapshot_helper)
            || !bind_file(E1_FORMAL_PYTHON_PATH,
                E1_FORMAL_PYTHON_SHA256, 0755, &formal_python)
            || !bind_formal_state_root_identity(
                real_uid, options.run_id, &formal_state_root)
            || !bind_file(options.authorization,
                options.authorization_sha256, 0400, &authorization)
            || !bind_file(options.signed_iam_receipt,
                options.signed_iam_receipt_sha256, 0400,
                &signed_iam_receipt)
            || !bind_file(options.e0_receipt,
                options.e0_receipt_sha256, 0400, &e0_receipt)) {
        fail_not_provisioned("one or more root-owned E1 inputs are unavailable");
    }

    char formal_config_path_sha256[65];
    char formal_state_root_path_sha256[65];
    char formal_guard_path_sha256[65];
    char formal_snapshot_helper_path_sha256[65];
    char authorized_canary_executor_path_sha256[65];
    char authorized_canary_runner_path_sha256[65];
    sha256_bytes(options.formal_config, strlen(options.formal_config),
        formal_config_path_sha256);
    sha256_bytes(options.formal_guard, strlen(options.formal_guard),
        formal_guard_path_sha256);
    sha256_bytes(options.formal_snapshot_helper,
        strlen(options.formal_snapshot_helper),
        formal_snapshot_helper_path_sha256);
    sha256_bytes(formal_state_root.path,
        strlen(formal_state_root.path),
        formal_state_root_path_sha256);
    sha256_bytes(canary_executor.path,
        strlen(canary_executor.path),
        authorized_canary_executor_path_sha256);
    sha256_bytes(canary_runner.path,
        strlen(canary_runner.path),
        authorized_canary_runner_path_sha256);
    (void)memcpy(formal_guard_run_id, options.run_id,
        strlen(options.run_id) + 1U);
    (void)memcpy(formal_guard_bound_path, formal_guard.path,
        strlen(formal_guard.path) + 1U);
    (void)memcpy(formal_guard_config_path, formal_config.path,
        strlen(formal_config.path) + 1U);
    formal_guard_descriptor = formal_guard.descriptor;
    formal_guard_state_root_descriptor = formal_state_root.descriptor;
    formal_guard_real_uid = real_uid;
    formal_guard_real_gid = real_gid;
    (void)memcpy(
        formal_guard_expected_sha256,
        formal_guard.sha256,
        sizeof(formal_guard_expected_sha256)
    );
    formal_guard_expected_device =
        (unsigned long long)formal_guard.info.st_dev;
    formal_guard_expected_inode =
        (unsigned long long)formal_guard.info.st_ino;
    formal_guard_expected_mode =
        (unsigned)(formal_guard.info.st_mode & 07777U);
    (void)memcpy(formal_helper_expected_sha256,
        formal_snapshot_helper.sha256,
        sizeof(formal_helper_expected_sha256));
    formal_helper_expected_device =
        (unsigned long long)formal_snapshot_helper.info.st_dev;
    formal_helper_expected_inode =
        (unsigned long long)formal_snapshot_helper.info.st_ino;
    formal_helper_expected_mode =
        (unsigned)(formal_snapshot_helper.info.st_mode & 07777U);
    install_termination_handlers();
    char before_receipt_sha256[65];
    if (!run_formal_before(
            &formal_state_root, &formal_config, &formal_guard,
            &formal_snapshot_helper, real_uid, before_receipt_sha256)) {
        fail_closed("formal --before guard failed closed");
    }

    char consume_request[8192];
    const int consume_length = snprintf(
        consume_request, sizeof(consume_request),
        "{\"schemaVersion\":\"BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_REQUEST_V3\","
        "\"runId\":\"%s\",\"gitHead\":\"%s\","
        "\"authorizationSnapshot\":\"%s\","
        "\"authorizationSha256\":\"%s\","
        "\"signedIamReceiptSnapshot\":\"%s\","
        "\"signedIamReceiptSha256\":\"%s\","
        "\"e0ReceiptSnapshot\":\"%s\",\"e0ReceiptSha256\":\"%s\","
        "\"formalSnapshotConfig\":\"%s\","
        "\"formalSnapshotConfigPathSha256\":\"%s\","
        "\"formalSnapshotConfigSha256\":\"%s\","
        "\"formalStateRoot\":\"%s\","
        "\"formalStateRootPathSha256\":\"%s\","
        "\"formalStateRootDevice\":%llu,"
        "\"formalStateRootInode\":%llu,"
        "\"formalGuard\":\"%s\","
        "\"formalGuardPathSha256\":\"%s\","
        "\"formalGuardSha256\":\"%s\","
        "\"formalGuardDevice\":%llu,\"formalGuardInode\":%llu,"
        "\"formalSnapshotHelper\":\"%s\","
        "\"formalSnapshotHelperPathSha256\":\"%s\","
        "\"formalSnapshotHelperSha256\":\"%s\","
        "\"formalSnapshotHelperDevice\":%llu,"
        "\"formalSnapshotHelperInode\":%llu,"
        "\"canaryExecutorPathSha256\":\"%s\","
        "\"canaryExecutorSha256\":\"%s\","
        "\"canaryExecutorDevice\":%llu,\"canaryExecutorInode\":%llu,"
        "\"canaryExecutorSize\":%llu,\"canaryExecutorMode\":%u,"
        "\"prebuiltTestRunnerPathSha256\":\"%s\","
        "\"prebuiltTestRunnerSha256\":\"%s\","
        "\"prebuiltTestRunnerDevice\":%llu,"
        "\"prebuiltTestRunnerInode\":%llu,"
        "\"prebuiltTestRunnerSize\":%llu,"
        "\"prebuiltTestRunnerMode\":%u,"
        "\"projectId\":505,\"sourceFileIds\":[18497,18498],"
        "\"sourceObjectVersionIds\":[11458,11459]}\n",
        options.run_id, options.expected_git_sha,
        authorization.path, authorization.sha256,
        signed_iam_receipt.path, signed_iam_receipt.sha256,
        e0_receipt.path, e0_receipt.sha256,
        formal_config.path, formal_config_path_sha256, formal_config.sha256,
        formal_state_root.path, formal_state_root_path_sha256,
        (unsigned long long)formal_state_root.info.st_dev,
        (unsigned long long)formal_state_root.info.st_ino,
        formal_guard.path, formal_guard_path_sha256, formal_guard.sha256,
        (unsigned long long)formal_guard.info.st_dev,
        (unsigned long long)formal_guard.info.st_ino,
        formal_snapshot_helper.path, formal_snapshot_helper_path_sha256,
        formal_snapshot_helper.sha256,
        (unsigned long long)formal_snapshot_helper.info.st_dev,
        (unsigned long long)formal_snapshot_helper.info.st_ino,
        authorized_canary_executor_path_sha256, canary_executor.sha256,
        (unsigned long long)canary_executor.info.st_dev,
        (unsigned long long)canary_executor.info.st_ino,
        (unsigned long long)canary_executor.info.st_size,
        (unsigned)(canary_executor.info.st_mode & 07777U),
        authorized_canary_runner_path_sha256, canary_runner.sha256,
        (unsigned long long)canary_runner.info.st_dev,
        (unsigned long long)canary_runner.info.st_ino,
        (unsigned long long)canary_runner.info.st_size,
        (unsigned)(canary_runner.info.st_mode & 07777U)
    );
    if (consume_length <= 0
            || (size_t)consume_length >= sizeof(consume_request)) {
        fail_closed("authorization consumption request is invalid");
    }
    char *const helper_arguments[] = {
        helper.path, (char *)"--consume-v1", NULL
    };
    size_t consumption_length = 0U;
    char *consumption = run_trusted_helper(
        helper.path, helper_arguments, consume_request, &consumption_length
    );
    if (consumption_length == 0U || consumption[0] != '{'
            || consumption[consumption_length - 1U] != '}'
            || !exact_unique_json_string_field(
                consumption, "schemaVersion",
                "BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_RECEIPT_V3")
            || !exact_unique_json_string_field(
                consumption, "status", "CONSUMED")
            || !exact_unique_json_string_field(
                consumption, "purpose", "E1_TWO_IFC_REGENERATION")
            || !exact_unique_json_string_field(
                consumption, "runId", options.run_id)
            || !exact_unique_json_string_field(
                consumption, "gitHead", options.expected_git_sha)
            || !exact_unique_json_string_field(
                consumption, "authorizationSha256", authorization.sha256)
            || !exact_unique_json_string_field(
                consumption, "signedIamReceiptSha256",
                signed_iam_receipt.sha256)
            || !exact_unique_json_string_field(
                consumption, "e0ReceiptSha256", e0_receipt.sha256)
            || !exact_unique_json_string_field(
                consumption, "formalSnapshotConfigPathSha256",
                formal_config_path_sha256)
            || !exact_unique_json_string_field(
                consumption, "formalSnapshotConfigSha256",
                formal_config.sha256)
            || !exact_unique_json_string_field(
                consumption, "formalStateRootPathSha256",
                formal_state_root_path_sha256)
            || !exact_unique_json_unsigned_field(
                consumption, "formalStateRootDevice",
                (unsigned long long)formal_state_root.info.st_dev)
            || !exact_unique_json_unsigned_field(
                consumption, "formalStateRootInode",
                (unsigned long long)formal_state_root.info.st_ino)
            || !exact_unique_json_string_field(
                consumption, "formalGuardPathSha256",
                formal_guard_path_sha256)
            || !exact_unique_json_string_field(
                consumption, "formalGuardSha256", formal_guard.sha256)
            || !exact_unique_json_unsigned_field(
                consumption, "formalGuardDevice",
                (unsigned long long)formal_guard.info.st_dev)
            || !exact_unique_json_unsigned_field(
                consumption, "formalGuardInode",
                (unsigned long long)formal_guard.info.st_ino)
            || !exact_unique_json_string_field(
                consumption, "formalSnapshotHelperPathSha256",
                formal_snapshot_helper_path_sha256)
            || !exact_unique_json_string_field(
                consumption, "formalSnapshotHelperSha256",
                formal_snapshot_helper.sha256)
            || !exact_unique_json_unsigned_field(
                consumption, "formalSnapshotHelperDevice",
                (unsigned long long)formal_snapshot_helper.info.st_dev)
            || !exact_unique_json_unsigned_field(
                consumption, "formalSnapshotHelperInode",
                (unsigned long long)formal_snapshot_helper.info.st_ino)
            || !exact_unique_json_string_field(
                consumption, "canaryExecutorPathSha256",
                authorized_canary_executor_path_sha256)
            || !exact_unique_json_string_field(
                consumption, "canaryExecutorSha256", canary_executor.sha256)
            || !exact_unique_json_unsigned_field(
                consumption, "canaryExecutorDevice",
                (unsigned long long)canary_executor.info.st_dev)
            || !exact_unique_json_unsigned_field(
                consumption, "canaryExecutorInode",
                (unsigned long long)canary_executor.info.st_ino)
            || !exact_unique_json_unsigned_field(
                consumption, "canaryExecutorSize",
                (unsigned long long)canary_executor.info.st_size)
            || !exact_unique_json_unsigned_field(
                consumption, "canaryExecutorMode",
                (unsigned long long)(canary_executor.info.st_mode & 07777U))
            || !exact_unique_json_string_field(
                consumption, "prebuiltTestRunnerPathSha256",
                authorized_canary_runner_path_sha256)
            || !exact_unique_json_string_field(
                consumption, "prebuiltTestRunnerSha256", canary_runner.sha256)
            || !exact_unique_json_unsigned_field(
                consumption, "prebuiltTestRunnerDevice",
                (unsigned long long)canary_runner.info.st_dev)
            || !exact_unique_json_unsigned_field(
                consumption, "prebuiltTestRunnerInode",
                (unsigned long long)canary_runner.info.st_ino)
            || !exact_unique_json_unsigned_field(
                consumption, "prebuiltTestRunnerSize",
                (unsigned long long)canary_runner.info.st_size)
            || !exact_unique_json_unsigned_field(
                consumption, "prebuiltTestRunnerMode",
                (unsigned long long)(canary_runner.info.st_mode & 07777U))
            || strchr(consumption, '\n') != NULL
            || strchr(consumption, '\r') != NULL) {
        free(consumption);
        fail_closed("authorization was not atomically consumed exactly once");
    }

    const struct executable_snapshot helper_snapshot = create_root_snapshot(
        options.run_id, "consume-helper", &helper, 0555, true
    );
    const struct executable_snapshot wrapper_snapshot = create_root_snapshot(
        options.run_id, "regeneration.sh", &wrapper, 0400, false
    );
    const struct executable_snapshot exporter_snapshot = create_root_snapshot(
        options.run_id, "source-exporter", &exporter, 0555, true
    );
    const struct executable_snapshot runtime_snapshot = create_root_snapshot(
        options.run_id, "rootless-runtime", &runtime, 0555, true
    );
    const struct executable_snapshot canary_executor_snapshot =
        create_root_snapshot(
            options.run_id, "canary-executor", &canary_executor, 0555, true
        );
    const struct executable_snapshot canary_script_snapshot =
        create_root_snapshot(
            options.run_id, "canary.sh", &canary_script, 0400, false
        );
    const struct executable_snapshot canary_runner_snapshot =
        create_root_snapshot(
            options.run_id, "two-ifc-test-runner", &canary_runner,
            0555, true
        );
    const struct executable_snapshot authorization_snapshot =
        create_root_snapshot(
            options.run_id, "authorization.json", &authorization, 0400, false
        );
    const struct executable_snapshot iam_snapshot = create_root_snapshot(
        options.run_id, "signed-iam-receipt.json", &signed_iam_receipt,
        0400, false
    );
    const struct executable_snapshot e0_snapshot = create_root_snapshot(
        options.run_id, "e0-receipt.json", &e0_receipt, 0400, false
    );

    char exporter_capability[65];
    char canary_capability[65];
    derive_capability(
        consumption, "EXPORT_EXACT_SOURCE_SET", exporter_capability
    );
    derive_capability(
        consumption, "RUN_TWO_IFC_CANARY", canary_capability
    );
    if (strcmp(exporter_capability, canary_capability) == 0) {
        free(consumption);
        fail_closed("purpose capabilities are not independent");
    }

    char consumption_sha256[65];
    sha256_bytes(consumption, consumption_length, consumption_sha256);
    char exporter_grant_payload[1024];
    char canary_grant_payload[1024];
    (void)snprintf(exporter_grant_payload, sizeof(exporter_grant_payload),
        "{\"schemaVersion\":\"BIM_LW2_E1_PURPOSE_CAPABILITY_V1\","
        "\"purpose\":\"EXPORT_EXACT_SOURCE_SET\",\"runId\":\"%s\","
        "\"capability\":\"%s\",\"authorizationConsumptionSha256\":\"%s\"}",
        options.run_id, exporter_capability, consumption_sha256);
    (void)snprintf(canary_grant_payload, sizeof(canary_grant_payload),
        "{\"schemaVersion\":\"BIM_LW2_E1_PURPOSE_CAPABILITY_V1\","
        "\"purpose\":\"RUN_TWO_IFC_CANARY\",\"runId\":\"%s\","
        "\"capability\":\"%s\",\"authorizationConsumptionSha256\":\"%s\"}",
        options.run_id, canary_capability, consumption_sha256);
    char grant_name[256];
    char grant_path[PATH_MAX];
    char exporter_grant_sha256[65];
    char canary_grant_sha256[65];
    (void)snprintf(grant_name, sizeof(grant_name),
        "%s-exporter.grant.json", options.run_id);
    const int exporter_grant_fd = create_root_file(
        grant_name, exporter_grant_payload, grant_path, exporter_grant_sha256
    );
    (void)snprintf(grant_name, sizeof(grant_name),
        "%s-canary.grant.json", options.run_id);
    const int canary_grant_fd = create_root_file(
        grant_name, canary_grant_payload, grant_path, canary_grant_sha256
    );

    char canary_executor_path_sha256[65];
    char canary_runner_path_sha256[65];
    sha256_bytes(
        canary_executor_snapshot.path,
        strlen(canary_executor_snapshot.path),
        canary_executor_path_sha256
    );
    sha256_bytes(
        canary_runner_snapshot.path,
        strlen(canary_runner_snapshot.path),
        canary_runner_path_sha256
    );
    char launch_payload[16384];
    const int launch_length = snprintf(
        launch_payload, sizeof(launch_payload),
        "{\"schemaVersion\":\"BIM_LW2_E1_NATIVE_LAUNCH_RECEIPT_V1\","
        "\"runId\":\"%s\",\"gitHead\":\"%s\","
        "\"purpose\":\"E1_TWO_IFC_REGENERATION\","
        "\"projectId\":505,\"sourceFileIds\":[18497,18498],"
        "\"sourceObjectVersionIds\":[11458,11459],"
        "\"mysqlImage\":\"%s\",\"minioImage\":\"%s\","
        "\"ifcImage\":\"%s\",\"ifcBuild\":\"%s\","
        "\"fragmentsImage\":\"%s\","
        "\"authorizationConsumptionSha256\":\"%s\","
        "\"exporterCapabilitySha256\":\"%s\","
        "\"canaryCapabilitySha256\":\"%s\","
        "\"exporterGrantSha256\":\"%s\",\"canaryGrantSha256\":\"%s\","
        "\"launcher\":{\"sha256\":\"%s\",\"device\":%llu,\"inode\":%llu,"
        "\"size\":%llu,\"mode\":%u},"
        "\"consumeHelper\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"wrapper\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"sourceExporter\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"rootlessRuntime\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"authorizedCanaryExecutor\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"authorizedPrebuiltTestRunner\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"canaryExecutor\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"canaryScript\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"prebuiltTestRunner\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"formalGuard\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"formalSnapshotHelper\":{\"sha256\":\"%s\","
        "\"device\":%llu,\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"formalSnapshotConfig\":{\"sha256\":\"%s\","
        "\"device\":%llu,\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"formalStateRoot\":{\"pathSha256\":\"%s\","
        "\"device\":%llu,\"inode\":%llu,"
        "\"mode\":%u},"
        "\"authorizationSnapshot\":{\"sha256\":\"%s\","
        "\"device\":%llu,\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"iamSnapshot\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"e0Snapshot\":{\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"formalBeforeReceiptSha256\":\"%s\","
        "\"formalStateSha256\":\"%s\","
        "\"formalStateDevice\":%llu,\"formalStateInode\":%llu,"
        "\"worker\":\"OFF\","
        "\"release\":\"NOT_RELEASED\"}",
        options.run_id, options.expected_git_sha,
        E1_MYSQL_IMAGE, E1_MINIO_IMAGE, E1_IFC_IMAGE, E1_IFC_BUILD,
        E1_FRAGMENTS_IMAGE, consumption_sha256,
        exporter_capability, canary_capability,
        exporter_grant_sha256, canary_grant_sha256,
        launcher.sha256, (unsigned long long)launcher.info.st_dev,
        (unsigned long long)launcher.info.st_ino,
        (unsigned long long)launcher.info.st_size,
        (unsigned)(launcher.info.st_mode & 07777U),
        helper_snapshot.sha256,
        (unsigned long long)helper_snapshot.info.st_dev,
        (unsigned long long)helper_snapshot.info.st_ino,
        (unsigned long long)helper_snapshot.info.st_size,
        (unsigned)(helper_snapshot.info.st_mode & 07777U),
        wrapper_snapshot.sha256,
        (unsigned long long)wrapper_snapshot.info.st_dev,
        (unsigned long long)wrapper_snapshot.info.st_ino,
        (unsigned long long)wrapper_snapshot.info.st_size,
        (unsigned)(wrapper_snapshot.info.st_mode & 07777U),
        exporter_snapshot.sha256,
        (unsigned long long)exporter_snapshot.info.st_dev,
        (unsigned long long)exporter_snapshot.info.st_ino,
        (unsigned long long)exporter_snapshot.info.st_size,
        (unsigned)(exporter_snapshot.info.st_mode & 07777U),
        runtime_snapshot.sha256,
        (unsigned long long)runtime_snapshot.info.st_dev,
        (unsigned long long)runtime_snapshot.info.st_ino,
        (unsigned long long)runtime_snapshot.info.st_size,
        (unsigned)(runtime_snapshot.info.st_mode & 07777U),
        authorized_canary_executor_path_sha256, canary_executor.sha256,
        (unsigned long long)canary_executor.info.st_dev,
        (unsigned long long)canary_executor.info.st_ino,
        (unsigned long long)canary_executor.info.st_size,
        (unsigned)(canary_executor.info.st_mode & 07777U),
        authorized_canary_runner_path_sha256, canary_runner.sha256,
        (unsigned long long)canary_runner.info.st_dev,
        (unsigned long long)canary_runner.info.st_ino,
        (unsigned long long)canary_runner.info.st_size,
        (unsigned)(canary_runner.info.st_mode & 07777U),
        canary_executor_path_sha256,
        canary_executor_snapshot.sha256,
        (unsigned long long)canary_executor_snapshot.info.st_dev,
        (unsigned long long)canary_executor_snapshot.info.st_ino,
        (unsigned long long)canary_executor_snapshot.info.st_size,
        (unsigned)(canary_executor_snapshot.info.st_mode & 07777U),
        canary_script_snapshot.sha256,
        (unsigned long long)canary_script_snapshot.info.st_dev,
        (unsigned long long)canary_script_snapshot.info.st_ino,
        (unsigned long long)canary_script_snapshot.info.st_size,
        (unsigned)(canary_script_snapshot.info.st_mode & 07777U),
        canary_runner_path_sha256,
        canary_runner_snapshot.sha256,
        (unsigned long long)canary_runner_snapshot.info.st_dev,
        (unsigned long long)canary_runner_snapshot.info.st_ino,
        (unsigned long long)canary_runner_snapshot.info.st_size,
        (unsigned)(canary_runner_snapshot.info.st_mode & 07777U),
        formal_guard.sha256,
        (unsigned long long)formal_guard.info.st_dev,
        (unsigned long long)formal_guard.info.st_ino,
        (unsigned long long)formal_guard.info.st_size,
        (unsigned)(formal_guard.info.st_mode & 07777U),
        formal_snapshot_helper.sha256,
        (unsigned long long)formal_snapshot_helper.info.st_dev,
        (unsigned long long)formal_snapshot_helper.info.st_ino,
        (unsigned long long)formal_snapshot_helper.info.st_size,
        (unsigned)(formal_snapshot_helper.info.st_mode & 07777U),
        formal_config.sha256,
        (unsigned long long)formal_config.info.st_dev,
        (unsigned long long)formal_config.info.st_ino,
        (unsigned long long)formal_config.info.st_size,
        (unsigned)(formal_config.info.st_mode & 07777U),
        formal_state_root_path_sha256,
        (unsigned long long)formal_state_root.info.st_dev,
        (unsigned long long)formal_state_root.info.st_ino,
        (unsigned)(formal_state_root.info.st_mode & 07777U),
        authorization_snapshot.sha256,
        (unsigned long long)authorization_snapshot.info.st_dev,
        (unsigned long long)authorization_snapshot.info.st_ino,
        (unsigned long long)authorization_snapshot.info.st_size,
        (unsigned)(authorization_snapshot.info.st_mode & 07777U),
        iam_snapshot.sha256,
        (unsigned long long)iam_snapshot.info.st_dev,
        (unsigned long long)iam_snapshot.info.st_ino,
        (unsigned long long)iam_snapshot.info.st_size,
        (unsigned)(iam_snapshot.info.st_mode & 07777U),
        e0_snapshot.sha256,
        (unsigned long long)e0_snapshot.info.st_dev,
        (unsigned long long)e0_snapshot.info.st_ino,
        (unsigned long long)e0_snapshot.info.st_size,
        (unsigned)(e0_snapshot.info.st_mode & 07777U),
        before_receipt_sha256, formal_guard_state_sha256,
        formal_guard_state_device, formal_guard_state_inode
    );
    if (launch_length <= 0 || (size_t)launch_length >= sizeof(launch_payload)) {
        fail_closed("native launch receipt is too large");
    }
    char launch_name[256];
    char launch_path[PATH_MAX];
    char launch_sha256[65];
    (void)snprintf(launch_name, sizeof(launch_name),
        "%s-launch.json", options.run_id);
    const int launch_receipt_fd = create_root_file(
        launch_name, launch_payload, launch_path, launch_sha256
    );

    const int tmp_fd = open(
        E1_TMP_ROOT, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    char run_name[128];
    (void)snprintf(run_name, sizeof(run_name),
        "bim-lw2-e1-%s", options.run_id);
    if (tmp_fd < 0 || mkdirat(tmp_fd, run_name, 0700) != 0) {
        fail_closed("run root could not be created exclusively");
    }
    const int run_root_fd = openat(
        tmp_fd, run_name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    struct stat run_info;
    struct stat initial_run_info;
    struct stat run_path_info;
    char home_path[PATH_MAX];
    const int home_path_length = snprintf(
        home_path, sizeof(home_path), "%s/%s/home", E1_TMP_ROOT, run_name
    );
    const bool initial_identity = run_root_fd >= 0
        && fstat(run_root_fd, &initial_run_info) == 0
        && fstatat(
            tmp_fd, run_name, &run_path_info, AT_SYMLINK_NOFOLLOW
        ) == 0
        && S_ISDIR(initial_run_info.st_mode)
        && initial_run_info.st_uid == 0
        && (initial_run_info.st_mode & 07777U) == 0700
        && initial_run_info.st_dev == run_path_info.st_dev
        && initial_run_info.st_ino == run_path_info.st_ino;
    if (!initial_identity) {
        if (run_root_fd >= 0) {
            (void)close(run_root_fd);
        }
        if (fstatat(
                tmp_fd, run_name, &run_path_info, AT_SYMLINK_NOFOLLOW
            ) != 0
                || !remove_unpublished_empty_run_root(
                    tmp_fd, run_name, &run_path_info, real_uid
                )) {
            (void)close(tmp_fd);
            fail_closed("unbound run root could not be cleaned exactly");
        }
        (void)close(tmp_fd);
        fail_closed("run root identity could not be frozen");
    }
    const bool root_owned = fchown(run_root_fd, real_uid, real_gid) == 0
        && fchmod(run_root_fd, 0700) == 0
        && fsync(run_root_fd) == 0
        && fsync(tmp_fd) == 0
        && fstat(run_root_fd, &run_info) == 0
        && S_ISDIR(run_info.st_mode)
        && run_info.st_uid == real_uid
        && run_info.st_gid == real_gid
        && (run_info.st_mode & 07777U) == 0700
        && run_info.st_dev == initial_run_info.st_dev
        && run_info.st_ino == initial_run_info.st_ino;
    if (!root_owned) {
        const bool cleaned = remove_unpublished_empty_run_root(
            tmp_fd, run_name, &initial_run_info, real_uid
        );
        (void)close(run_root_fd);
        (void)close(tmp_fd);
        if (!cleaned) {
            fail_closed("partially owned run root could not be cleaned exactly");
        }
        fail_closed("run root ownership could not be frozen");
    }
    arm_run_root_cleanup(options.run_id, &run_info);
    if (mkdirat(run_root_fd, "home", 0700) != 0
            || home_path_length <= 0
            || (size_t)home_path_length >= sizeof(home_path)
            || extended_acl_state(home_path) != 0) {
        fail_closed("run home could not be created safely");
    }
    const int home_fd = openat(
        run_root_fd, "home", O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    struct stat home_info;
    if (home_fd < 0 || fchown(home_fd, real_uid, real_gid) != 0
            || fchmod(home_fd, 0700) != 0 || fsync(home_fd) != 0
            || fstat(home_fd, &home_info) != 0
            || !S_ISDIR(home_info.st_mode) || home_info.st_uid != real_uid
            || home_info.st_gid != real_gid
            || (home_info.st_mode & 07777U) != 0700) {
        if (home_fd >= 0) {
            (void)close(home_fd);
        }
        fail_closed("run home ownership could not be frozen");
    }
    (void)close(home_fd);
    (void)close(tmp_fd);

    struct process_scan_result last_execution_process_scan;
    unsigned long long execution_process_scan_count = 0U;
    if (!scan_worker_processes(
            E1_PROC_ROOT, true, real_uid, launcher_pid,
            startup_process_scan.launcher_start_time,
            PROCESS_SCAN_EXECUTION, &process_registry,
            &last_execution_process_scan)) {
        fail_closed("E1 process isolation changed before child launch");
    }
    ++execution_process_scan_count;

    int result_pipe[2];
    if (pipe(result_pipe) != 0) {
        fail_closed("native result pipe creation failed");
    }
    const pid_t child = fork();
    if (child < 0) {
        (void)close(result_pipe[0]);
        (void)close(result_pipe[1]);
        fail_closed("regeneration child fork failed");
    }
    if (child == 0) {
        if (setpgid(0, 0) != 0) _exit(118);
        const struct descriptor_mapping mappings[] = {
            {launch_receipt_fd, E1_LAUNCH_RECEIPT_FD},
            {wrapper_snapshot.descriptor, E1_WRAPPER_FD},
            {exporter_grant_fd, E1_EXPORTER_CAPABILITY_FD},
            {canary_grant_fd, E1_CANARY_CAPABILITY_FD},
            {result_pipe[1], E1_RESULT_FD},
            {canary_script_snapshot.descriptor, E1_CANARY_SCRIPT_FD},
            {run_root_fd, E1_RUN_ROOT_FD},
        };
        const int kept[] = {
            STDIN_FILENO,
            STDOUT_FILENO,
            STDERR_FILENO,
            E1_LAUNCH_RECEIPT_FD,
            E1_WRAPPER_FD,
            E1_EXPORTER_CAPABILITY_FD,
            E1_CANARY_CAPABILITY_FD,
            E1_RESULT_FD,
            E1_CANARY_SCRIPT_FD,
            E1_RUN_ROOT_FD,
        };
        if (!remap_descriptors_and_close_others(
                mappings,
                sizeof(mappings) / sizeof(mappings[0]),
                kept,
                sizeof(kept) / sizeof(kept[0]))) {
            _exit(120);
        }
        if (!permanently_drop_privileges(real_uid, real_gid)
                || fchdir(E1_RUN_ROOT_FD) != 0) {
            _exit(121);
        }
        char run_root_environment[256];
        char run_id_environment[128];
        char git_environment[256];
        char exporter_environment[PATH_MAX + 64U];
        char runtime_environment[PATH_MAX + 64U];
        char canary_executor_environment[PATH_MAX + 64U];
        char canary_runner_environment[PATH_MAX + 64U];
        char launcher_environment[PATH_MAX + 64U];
        char mysql_image_environment[512];
        char minio_image_environment[512];
        char ifc_image_environment[512];
        char ifc_build_environment[256];
        char fragments_image_environment[512];
        char home_environment[PATH_MAX + 16U];
        (void)snprintf(run_root_environment, sizeof(run_root_environment),
            "BIM_LW2_E1_RUN_ROOT=%s/%s", E1_TMP_ROOT, run_name);
        (void)snprintf(run_id_environment, sizeof(run_id_environment),
            "BIM_LW2_E1_RUN_ID=%s", options.run_id);
        (void)snprintf(git_environment, sizeof(git_environment),
            "BIM_LW2_E1_EXPECTED_GIT_SHA=%s", options.expected_git_sha);
        (void)snprintf(exporter_environment, sizeof(exporter_environment),
            "BIM_LW2_E1_SOURCE_EXPORTER=%s", exporter_snapshot.path);
        (void)snprintf(runtime_environment, sizeof(runtime_environment),
            "BIM_LW2_E1_ROOTLESS_RUNTIME=%s", runtime_snapshot.path);
        (void)snprintf(canary_executor_environment,
            sizeof(canary_executor_environment),
            "BIM_LW2_E1_CANARY_EXECUTOR=%s",
            canary_executor_snapshot.path);
        (void)snprintf(canary_runner_environment,
            sizeof(canary_runner_environment),
            "BIM_LW2_E1_CANARY_RUNNER=%s",
            canary_runner_snapshot.path);
        (void)snprintf(launcher_environment, sizeof(launcher_environment),
            "BIM_LW2_E1_NATIVE_LAUNCHER=%s", launcher.path);
        (void)snprintf(mysql_image_environment,
            sizeof(mysql_image_environment),
            "BIM_LW2_E1_MYSQL_IMAGE=%s", E1_MYSQL_IMAGE);
        (void)snprintf(minio_image_environment,
            sizeof(minio_image_environment),
            "BIM_LW2_E1_MINIO_IMAGE=%s", E1_MINIO_IMAGE);
        (void)snprintf(ifc_image_environment, sizeof(ifc_image_environment),
            "BIM_LW2_E1_IFCOPENSHELL_IMAGE=%s", E1_IFC_IMAGE);
        (void)snprintf(ifc_build_environment, sizeof(ifc_build_environment),
            "BIM_LW2_E1_IFCOPENSHELL_BUILD=%s", E1_IFC_BUILD);
        (void)snprintf(fragments_image_environment,
            sizeof(fragments_image_environment),
            "BIM_LW2_E1_FRAGMENTS_IMAGE=%s", E1_FRAGMENTS_IMAGE);
        (void)snprintf(home_environment, sizeof(home_environment),
            "HOME=%s/%s/home", E1_TMP_ROOT, run_name);
        char *const clean_environment[] = {
            (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin",
            home_environment,
            (char *)"LANG=C",
            (char *)"LC_ALL=C",
            (char *)"BIM_LW2_E1_NATIVE_LAUNCH=1",
            run_id_environment,
            run_root_environment,
            git_environment,
            exporter_environment,
            runtime_environment,
            canary_executor_environment,
            canary_runner_environment,
            launcher_environment,
            mysql_image_environment,
            minio_image_environment,
            ifc_image_environment,
            ifc_build_environment,
            fragments_image_environment,
            NULL
        };
        char *const bash_argv[] = {
            (char *)E1_BASH_PATH,
            (char *)"-p",
            (char *)"/dev/fd/8",
            (char *)"--native-run",
            NULL
        };
        execve(E1_BASH_PATH, bash_argv, clean_environment);
        _exit(122);
    }

    active_child_pid = child;
    if ((setpgid(child, child) != 0 && errno != EACCES)
            || getpgid(child) != child) {
        (void)kill(-child, SIGKILL);
        (void)kill(child, SIGKILL);
        (void)waitpid(child, NULL, 0);
        active_child_pid = -1;
        fail_closed("regeneration child process group was not isolated");
    }
    active_child_pgid = child;
    (void)close(result_pipe[1]);
    char *result = NULL;
    const bool child_success = wait_for_process_guarded_child(
        child, result_pipe[0], real_uid, launcher_pid,
        startup_process_scan.launcher_start_time,
        &process_registry,
        &last_execution_process_scan, &execution_process_scan_count,
        &result
    );
    (void)close(result_pipe[0]);
    active_child_pid = -1;
    active_child_pgid = -1;
    free(result);

    if (!quiesce_active_worker_processes()) {
        free(consumption);
        fail_closed("E1 worker processes could not be quiesced exactly");
    }
    if (!child_success) {
        free(consumption);
        fail_closed("E1 child failed closed");
    }

    char run_root_path[PATH_MAX];
    const int run_root_path_length = snprintf(
        run_root_path, sizeof(run_root_path), "%s/%s", E1_TMP_ROOT, run_name
    );
    if (run_root_path_length <= 0
            || (size_t)run_root_path_length >= sizeof(run_root_path)) {
        free(consumption);
        fail_closed("run-root receipt path is invalid");
    }
    char canary_receipt_sha256[65];
    validate_run_canary_receipt(
        run_root_fd, run_root_path, real_uid,
        canary_capability, options.run_id,
        &canary_executor_snapshot, canary_executor_path_sha256,
        &canary_runner_snapshot, canary_runner_path_sha256,
        canary_receipt_sha256
    );
    char artifact_package_receipt_sha256[65];
    char *artifact_package_receipt = NULL;
    size_t artifact_package_receipt_length = 0U;
    validate_run_artifact_receipt(
        run_root_fd, run_root_path, real_uid, options.run_id,
        artifact_package_receipt_sha256,
        &artifact_package_receipt,
        &artifact_package_receipt_length
    );

    char artifact_receipt_name[256];
    char artifact_receipt_path[PATH_MAX];
    char retained_artifact_receipt_sha256[65];
    const int artifact_receipt_name_length = snprintf(
        artifact_receipt_name, sizeof(artifact_receipt_name),
        "%s-artifacts.receipt.json", options.run_id
    );
    if (artifact_receipt_name_length <= 0
            || (size_t)artifact_receipt_name_length
                >= sizeof(artifact_receipt_name)
            || artifact_package_receipt_length == 0U) {
        free(artifact_package_receipt);
        fail_closed("retained artifact receipt name is invalid");
    }
    const int retained_artifact_receipt_fd = create_root_file(
        artifact_receipt_name,
        artifact_package_receipt,
        artifact_receipt_path,
        retained_artifact_receipt_sha256
    );
    free(artifact_package_receipt);
    artifact_package_receipt = NULL;
    if (close(retained_artifact_receipt_fd) != 0
            || strcmp(
                artifact_package_receipt_sha256,
                retained_artifact_receipt_sha256
            ) != 0) {
        fail_closed("retained artifact receipt identity changed");
    }

    if (!quiesce_active_worker_processes()) {
        free(consumption);
        fail_closed("E1 worker processes restarted before cleanup");
    }
    cleanup_active_run_root();
    if (!reap_exited_descendants()) {
        free(consumption);
        fail_closed("E1 descendant cleanup could not be verified");
    }
    struct process_scan_result post_cleanup_process_scan;
    if (!scan_worker_processes(
            E1_PROC_ROOT, true, real_uid, launcher_pid,
            startup_process_scan.launcher_start_time,
            PROCESS_SCAN_POST_CLEANUP, &process_registry,
            &post_cleanup_process_scan)) {
        free(consumption);
        fail_closed("E1 worker process remained after cleanup");
    }
    char process_receipt_payload[2048];
    const int process_receipt_length = snprintf(
        process_receipt_payload, sizeof(process_receipt_payload),
        "{\"schemaVersion\":\"BIM_LW2_E1_PROCESS_ISOLATION_RECEIPT_V1\","
        "\"status\":\"PASS\",\"runId\":\"%s\","
        "\"workerAccount\":\"%s\",\"workerUid\":%llu,"
        "\"workerGid\":%llu,\"workerHome\":\"%s\","
        "\"workerShell\":\"%s\","
        "\"inheritedSupplementaryGroupCount\":%d,"
        "\"launcherPid\":%lld,"
        "\"launcherStartTime\":%llu,"
        "\"startupScanSha256\":\"%s\","
        "\"executionScanSha256\":\"%s\","
        "\"executionScanCount\":%llu,"
        "\"postCleanupScanSha256\":\"%s\","
        "\"worker\":\"OFF\",\"release\":\"NOT_RELEASED\"}",
        options.run_id, E1_WORKER_ACCOUNT,
        (unsigned long long)real_uid, (unsigned long long)real_gid,
        E1_WORKER_HOME, E1_WORKER_SHELL,
        worker_identity.inherited_group_count, (long long)launcher_pid,
        startup_process_scan.launcher_start_time,
        startup_process_scan.sha256, last_execution_process_scan.sha256,
        execution_process_scan_count, post_cleanup_process_scan.sha256
    );
    char process_receipt_name[256];
    char process_receipt_path[PATH_MAX];
    char process_isolation_receipt_sha256[65];
    const int process_receipt_name_length = snprintf(
        process_receipt_name, sizeof(process_receipt_name),
        "%s-process-isolation.receipt.json", options.run_id
    );
    if (process_receipt_length <= 0
            || (size_t)process_receipt_length
                >= sizeof(process_receipt_payload)
            || process_receipt_name_length <= 0
            || (size_t)process_receipt_name_length
                >= sizeof(process_receipt_name)) {
        free(consumption);
        fail_closed("process isolation receipt is too large");
    }
    const int process_receipt_fd = create_root_file(
        process_receipt_name, process_receipt_payload,
        process_receipt_path, process_isolation_receipt_sha256
    );
    if (close(process_receipt_fd) != 0) {
        free(consumption);
        fail_closed("process isolation receipt could not be retained");
    }
    char after_receipt_sha256[65];
    if (!quiesce_active_worker_processes()) {
        free(consumption);
        fail_closed("E1 worker processes restarted before formal after");
    }
    if (!run_formal_after(true, after_receipt_sha256)) {
        free(consumption);
        fail_closed("formal --after guard did not prove unchanged state");
    }

    char exporter_receipt_path[PATH_MAX];
    (void)snprintf(exporter_receipt_path, sizeof(exporter_receipt_path),
        "%s/%s-exporter.receipt.json", E1_RECEIPT_ROOT, options.run_id);
    char exporter_receipt_sha256[65];
    validate_subcap_receipt(
        exporter_receipt_path, "EXPORT_EXACT_SOURCE_SET",
        exporter_capability, options.run_id, exporter_receipt_sha256
    );
    if (!verify_binding(&launcher)
            || !verify_snapshot(&wrapper_snapshot, E1_WRAPPER_SHA256)
            || !verify_snapshot(&exporter_snapshot,
                E1_SOURCE_EXPORTER_SHA256)
            || !verify_snapshot(&runtime_snapshot,
                E1_ROOTLESS_RUNTIME_SHA256)
            || !verify_snapshot(&canary_executor_snapshot,
                E1_CANARY_EXECUTOR_SHA256)
            || !verify_snapshot(&canary_script_snapshot,
                E1_CANARY_SCRIPT_SHA256)
            || !verify_snapshot(&canary_runner_snapshot,
                E1_CANARY_RUNNER_SHA256)
            || !verify_path_binding(&formal_guard)
            || !verify_path_binding(&formal_snapshot_helper)
            || !verify_path_binding(&formal_python)
            || !verify_path_binding(&formal_config)
            || !verify_user_directory_binding(
                &formal_state_root, 0700, real_uid)
            || !exact_formal_state_root_layout(
                formal_state_root.path, real_uid, options.run_id)
            || !verify_snapshot(&authorization_snapshot,
                options.authorization_sha256)
            || !verify_snapshot(&iam_snapshot,
                options.signed_iam_receipt_sha256)
            || !verify_snapshot(&e0_snapshot, options.e0_receipt_sha256)) {
        fail_closed("one or more root-owned snapshots changed during E1");
    }

    char summary_payload[8192];
    const int summary_length = snprintf(
        summary_payload, sizeof(summary_payload),
        "{\"schemaVersion\":\"BIM_LW2_E1_NATIVE_SUMMARY_V1\","
        "\"status\":\"PASS\",\"runId\":\"%s\","
        "\"gitHead\":\"%s\","
        "\"formalBeforeReceiptSha256\":\"%s\","
        "\"formalAfterReceiptSha256\":\"%s\","
        "\"formalStateSha256\":\"%s\","
        "\"formalStateDevice\":%llu,\"formalStateInode\":%llu,"
        "\"formalSnapshotConfigPathSha256\":\"%s\","
        "\"formalSnapshotConfigSha256\":\"%s\","
        "\"formalStateRootPathSha256\":\"%s\","
        "\"formalGuardPathSha256\":\"%s\","
        "\"formalGuardSha256\":\"%s\","
        "\"formalGuardDevice\":%llu,\"formalGuardInode\":%llu,"
        "\"formalSnapshotHelperPathSha256\":\"%s\","
        "\"formalSnapshotHelperSha256\":\"%s\","
        "\"formalSnapshotHelperDevice\":%llu,"
        "\"formalSnapshotHelperInode\":%llu,"
        "\"launchReceiptSha256\":\"%s\","
        "\"authorizationConsumptionSha256\":\"%s\","
        "\"exporterReceiptSha256\":\"%s\","
        "\"canaryReceiptSha256\":\"%s\","
        "\"artifactPackageReceiptSha256\":\"%s\","
        "\"processIsolationReceiptSha256\":\"%s\","
        "\"authorizedCanaryExecutor\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"authorizedPrebuiltTestRunner\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"canaryExecutor\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"prebuiltTestRunner\":{\"pathSha256\":\"%s\","
        "\"sha256\":\"%s\",\"device\":%llu,"
        "\"inode\":%llu,\"size\":%llu,\"mode\":%u},"
        "\"worker\":\"OFF\",\"release\":\"NOT_RELEASED\"}",
        options.run_id, options.expected_git_sha, before_receipt_sha256,
        after_receipt_sha256, formal_guard_state_sha256,
        formal_guard_state_device, formal_guard_state_inode,
        formal_config_path_sha256, formal_config.sha256,
        formal_state_root_path_sha256,
        formal_guard_path_sha256, formal_guard.sha256,
        (unsigned long long)formal_guard.info.st_dev,
        (unsigned long long)formal_guard.info.st_ino,
        formal_snapshot_helper_path_sha256, formal_snapshot_helper.sha256,
        (unsigned long long)formal_snapshot_helper.info.st_dev,
        (unsigned long long)formal_snapshot_helper.info.st_ino,
        launch_sha256, consumption_sha256, exporter_receipt_sha256,
        canary_receipt_sha256, retained_artifact_receipt_sha256,
        process_isolation_receipt_sha256,
        authorized_canary_executor_path_sha256, canary_executor.sha256,
        (unsigned long long)canary_executor.info.st_dev,
        (unsigned long long)canary_executor.info.st_ino,
        (unsigned long long)canary_executor.info.st_size,
        (unsigned)(canary_executor.info.st_mode & 07777U),
        authorized_canary_runner_path_sha256, canary_runner.sha256,
        (unsigned long long)canary_runner.info.st_dev,
        (unsigned long long)canary_runner.info.st_ino,
        (unsigned long long)canary_runner.info.st_size,
        (unsigned)(canary_runner.info.st_mode & 07777U),
        canary_executor_path_sha256, canary_executor_snapshot.sha256,
        (unsigned long long)canary_executor_snapshot.info.st_dev,
        (unsigned long long)canary_executor_snapshot.info.st_ino,
        (unsigned long long)canary_executor_snapshot.info.st_size,
        (unsigned)(canary_executor_snapshot.info.st_mode & 07777U),
        canary_runner_path_sha256, canary_runner_snapshot.sha256,
        (unsigned long long)canary_runner_snapshot.info.st_dev,
        (unsigned long long)canary_runner_snapshot.info.st_ino,
        (unsigned long long)canary_runner_snapshot.info.st_size,
        (unsigned)(canary_runner_snapshot.info.st_mode & 07777U)
    );
    if (summary_length <= 0
            || (size_t)summary_length >= sizeof(summary_payload)) {
        fail_closed("native summary is too large");
    }
    char summary_name[256];
    char summary_path[PATH_MAX];
    char summary_sha256[65];
    (void)snprintf(summary_name, sizeof(summary_name),
        "%s-summary.json", options.run_id);
    const int summary_fd = create_root_file(
        summary_name, summary_payload, summary_path, summary_sha256
    );
    (void)close(summary_fd);
    (void)printf("summary=%s sha256=%s\n", summary_path, summary_sha256);
    free(consumption);
    return 0;
}

static int self_test(void) {
    char first[65];
    char second[65];
    derive_capability("fixture-consumption", "EXPORT_EXACT_SOURCE_SET", first);
    derive_capability("fixture-consumption", "RUN_TWO_IFC_CANARY", second);
    if (!is_safe_token("e1test01", 12U) || strcmp(first, second) == 0
            || configured_digest("UNCONFIGURED")) {
        fail_closed("native self-test failed");
    }
    (void)printf(
        "BIM_LW2_E1_NATIVE_SELF_TEST_PASS externalResourcesTouched=false "
        "worker=OFF release=NOT_RELEASED\n"
    );
    return 0;
}

static int process_isolation_offline_probe(
    int argc,
    char *const argv[]
) {
    if ((argc != 7 && argc != 8)
            || getuid() != geteuid() || getgid() != getegid()) {
        fail_closed("process isolation offline probe arguments are invalid");
    }
    const unsigned long long uid_value = parse_identity(argv[3]);
    const unsigned long long pid_value = parse_identity(argv[4]);
    const unsigned long long start_time = parse_identity(argv[5]);
    enum process_scan_phase phase = PROCESS_SCAN_STARTUP;
    if (strcmp(argv[6], "STARTUP") == 0) {
        phase = PROCESS_SCAN_STARTUP;
    } else if (strcmp(argv[6], "EXECUTION") == 0) {
        phase = PROCESS_SCAN_EXECUTION;
    } else if (strcmp(argv[6], "QUIESCE") == 0) {
        phase = PROCESS_SCAN_QUIESCE;
    } else if (strcmp(argv[6], "POST_CLEANUP") == 0) {
        phase = PROCESS_SCAN_POST_CLEANUP;
    } else {
        fail_closed("process isolation offline probe phase is invalid");
    }
    if (uid_value == 0U || uid_value > UINT32_MAX
            || pid_value == 0U || pid_value > INT_MAX) {
        fail_closed("process isolation offline probe identity is invalid");
    }
    struct process_scan_result result;
    struct process_registry registry = {0};
    if (!scan_worker_processes(
            argv[2], false, (uid_t)uid_value, (pid_t)pid_value,
            start_time, phase, &registry, &result)) {
        fail_closed("process isolation offline probe refused the fixture");
    }
    if (argc == 8 && !scan_worker_processes(
            argv[7], false, (uid_t)uid_value, (pid_t)pid_value,
            start_time, phase, &registry, &result)) {
        fail_closed(
            "process isolation offline probe refused the rescan fixture"
        );
    }
    (void)printf(
        "BIM_LW2_E1_PROCESS_ISOLATION_PROBE_PASS "
        "phase=%s count=%llu sha256=%s\n",
        argv[6], (unsigned long long)result.worker_process_count,
        result.sha256
    );
    return 0;
}

static int worker_quiescence_self_test(void) {
#if defined(__linux__)
    if (getuid() == 0 || getuid() != geteuid() || getgid() != getegid()) {
        fail_closed("worker quiescence self-test identity is unsafe");
    }
    int child_subreaper = 0;
    if (prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0) != 0
            || prctl(PR_GET_CHILD_SUBREAPER, &child_subreaper, 0, 0, 0) != 0
            || child_subreaper != 1) {
        fail_closed("worker quiescence self-test could not arm subreaper");
    }
    int identity_pipe[2];
    if (pipe(identity_pipe) != 0) {
        fail_closed("worker quiescence self-test pipe failed");
    }
    const pid_t session_leader = fork();
    if (session_leader < 0) {
        fail_closed("worker quiescence self-test fork failed");
    }
    if (session_leader == 0) {
        (void)close(identity_pipe[0]);
        if (setsid() < 0) _exit(131);
        const pid_t detached = fork();
        if (detached < 0) _exit(132);
        if (detached > 0) _exit(0);
        if (signal(SIGTERM, SIG_IGN) == SIG_ERR) _exit(133);
        const pid_t identity = getpid();
        if (!write_all(identity_pipe[1], &identity, sizeof(identity))) {
            _exit(134);
        }
        (void)close(identity_pipe[1]);
        for (;;) pause();
    }
    (void)close(identity_pipe[1]);
    pid_t detached_pid = -1;
    size_t identity_bytes = 0U;
    while (identity_bytes < sizeof(detached_pid)) {
        const ssize_t count = read(
            identity_pipe[0],
            ((unsigned char *)&detached_pid) + identity_bytes,
            sizeof(detached_pid) - identity_bytes
        );
        if (count > 0) {
            identity_bytes += (size_t)count;
            continue;
        }
        if (count < 0 && errno == EINTR) continue;
        break;
    }
    (void)close(identity_pipe[0]);
    int leader_status = 0;
    if (waitpid(session_leader, &leader_status, 0) != session_leader
            || !WIFEXITED(leader_status) || WEXITSTATUS(leader_status) != 0
            || identity_bytes != sizeof(detached_pid)
            || detached_pid <= 0) {
        fail_closed("worker quiescence self-test fixture failed");
    }

    const int proc_root_fd = open(
        E1_PROC_ROOT, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    char launcher_name[32];
    char detached_name[32];
    const int launcher_length = snprintf(
        launcher_name, sizeof(launcher_name), "%lld", (long long)getpid()
    );
    const int detached_length = snprintf(
        detached_name, sizeof(detached_name), "%lld", (long long)detached_pid
    );
    struct process_record launcher_record;
    struct process_record detached_record;
    const bool records_valid = proc_root_fd >= 0
        && launcher_length > 0
        && (size_t)launcher_length < sizeof(launcher_name)
        && detached_length > 0
        && (size_t)detached_length < sizeof(detached_name)
        && read_process_record(
            proc_root_fd, launcher_name, getpid(), &launcher_record
        ) == PROCESS_RECORD_OK
        && read_process_record(
            proc_root_fd, detached_name, detached_pid, &detached_record
        ) == PROCESS_RECORD_OK
        && detached_record.parent_pid == getpid();
    if (proc_root_fd >= 0) (void)close(proc_root_fd);
    struct process_registry registry = {0};
    if (!records_valid
            || !register_process_identity(&registry, &launcher_record)
            || !register_process_identity(&registry, &detached_record)
            || !signal_registered_worker_processes(
                &registry, getuid(), getpid(), launcher_record.start_time,
                SIGTERM)) {
        (void)kill(detached_pid, SIGKILL);
        (void)waitpid(detached_pid, NULL, 0);
        fail_closed("worker quiescence self-test TERM phase failed");
    }
    const struct timespec interval = {
        .tv_sec = 0,
        .tv_nsec = 100000000L,
    };
    (void)nanosleep(&interval, NULL);
    int still_alive_pidfd = -1;
    const enum exact_process_state after_term = open_exact_process_pidfd(
        detached_pid, detached_record.start_time, &still_alive_pidfd
    );
    if (still_alive_pidfd >= 0) (void)close(still_alive_pidfd);
    if (after_term != EXACT_PROCESS_ALIVE
            || !signal_registered_worker_processes(
                &registry, getuid(), getpid(), launcher_record.start_time,
                SIGKILL)) {
        (void)kill(detached_pid, SIGKILL);
        (void)waitpid(detached_pid, NULL, 0);
        fail_closed("worker quiescence self-test KILL phase failed");
    }
    bool reaped = false;
    for (unsigned int round = 0U; round < 20U; ++round) {
        int status = 0;
        const pid_t waited = waitpid(detached_pid, &status, WNOHANG);
        if (waited == detached_pid) {
            reaped = WIFSIGNALED(status) && WTERMSIG(status) == SIGKILL;
            break;
        }
        if (waited < 0 && errno != EINTR) break;
        (void)nanosleep(&interval, NULL);
    }
    if (!reaped) {
        fail_closed("worker quiescence self-test did not reap descendant");
    }
    (void)printf(
        "BIM_LW2_E1_WORKER_QUIESCENCE_SELF_TEST_PASS "
        "setsidDescendant=terminated reaped=true\n"
    );
    return 0;
#else
    fail_closed("worker quiescence self-test requires Linux /proc");
    return 1;
#endif
}

static bool collect_open_descriptors(char *output, size_t capacity) {
    DIR *directory = opendir("/dev/fd");
    if (directory == NULL) {
        return false;
    }
    const int scan_fd = dirfd(directory);
    int descriptors[64];
    size_t count = 0U;
    bool valid = scan_fd >= 0;
    struct dirent *entry;
    while (valid && (entry = readdir(directory)) != NULL) {
        errno = 0;
        char *end = NULL;
        const long parsed = strtol(entry->d_name, &end, 10);
        if (errno != 0 || end == entry->d_name || *end != '\0'
                || parsed < 0L || parsed > INT_MAX
                || (int)parsed == scan_fd) {
            continue;
        }
        if (count >= sizeof(descriptors) / sizeof(descriptors[0])) {
            valid = false;
            break;
        }
        descriptors[count++] = (int)parsed;
    }
    if (closedir(directory) != 0) {
        valid = false;
    }
    for (size_t left = 0U; valid && left < count; ++left) {
        for (size_t right = left + 1U; right < count; ++right) {
            if (descriptors[right] < descriptors[left]) {
                const int temporary = descriptors[left];
                descriptors[left] = descriptors[right];
                descriptors[right] = temporary;
            }
        }
    }
    size_t used = 0U;
    for (size_t index = 0U; valid && index < count; ++index) {
        const int written = snprintf(
            output + used,
            capacity - used,
            "%s%d",
            index == 0U ? "" : ",",
            descriptors[index]
        );
        if (written <= 0 || (size_t)written >= capacity - used) {
            valid = false;
            break;
        }
        used += (size_t)written;
    }
    return valid;
}

static int fd_report_child(void) {
    char descriptors[256];
    if (!collect_open_descriptors(descriptors, sizeof(descriptors))
            || strcmp(descriptors, "0,1,2,7,8,9,10,11,12,14") != 0
            || !write_all(E1_RESULT_FD, descriptors, strlen(descriptors))) {
        return 124;
    }
    return 0;
}

static int fd_isolation_self_test(const char *executable) {
    int sources[6];
    for (size_t index = 0U; index < 5U; ++index) {
        sources[index] = open("/dev/null", O_RDONLY | O_NOFOLLOW);
        if (sources[index] < 0) {
            fail_closed("FD isolation self-test source could not be opened");
        }
    }
    sources[5] = open(E1_TMP_ROOT, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    const int leaked_secret = open("/dev/null", O_RDONLY | O_NOFOLLOW);
    int result_pipe[2];
    if (sources[5] < 0 || leaked_secret < 0 || pipe(result_pipe) != 0) {
        fail_closed("FD isolation self-test fixture could not be opened");
    }
    const pid_t child = fork();
    if (child < 0) {
        fail_closed("FD isolation self-test fork failed");
    }
    if (child == 0) {
        const struct descriptor_mapping mappings[] = {
            {sources[0], E1_LAUNCH_RECEIPT_FD},
            {sources[1], E1_WRAPPER_FD},
            {sources[2], E1_EXPORTER_CAPABILITY_FD},
            {sources[3], E1_CANARY_CAPABILITY_FD},
            {result_pipe[1], E1_RESULT_FD},
            {sources[4], E1_CANARY_SCRIPT_FD},
            {sources[5], E1_RUN_ROOT_FD},
        };
        const int kept[] = {
            STDIN_FILENO,
            STDOUT_FILENO,
            STDERR_FILENO,
            E1_LAUNCH_RECEIPT_FD,
            E1_WRAPPER_FD,
            E1_EXPORTER_CAPABILITY_FD,
            E1_CANARY_CAPABILITY_FD,
            E1_RESULT_FD,
            E1_CANARY_SCRIPT_FD,
            E1_RUN_ROOT_FD,
        };
        if (!remap_descriptors_and_close_others(
                mappings,
                sizeof(mappings) / sizeof(mappings[0]),
                kept,
                sizeof(kept) / sizeof(kept[0]))) {
            _exit(120);
        }
        char *const child_argv[] = {
            (char *)executable,
            (char *)"--fd-report-child-v1",
            NULL,
        };
        char *const clean_environment[] = {
            (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin",
            (char *)"HOME=/tmp",
            (char *)"LANG=C",
            (char *)"LC_ALL=C",
            NULL,
        };
        execve(executable, child_argv, clean_environment);
        _exit(121);
    }
    (void)close(result_pipe[1]);
    for (size_t index = 0U; index < 6U; ++index) {
        (void)close(sources[index]);
    }
    (void)close(leaked_secret);
    size_t length = 0U;
    char *report = read_bounded(result_pipe[0], 255U, &length);
    (void)close(result_pipe[0]);
    int status = 0;
    const bool passed = waitpid(child, &status, 0) == child
        && WIFEXITED(status) && WEXITSTATUS(status) == 0
        && report != NULL
        && strcmp(report, "0,1,2,7,8,9,10,11,12,14") == 0;
    free(report);
    if (!passed) {
        fail_closed("FD isolation self-test failed");
    }
    (void)printf(
        "BIM_LW2_E1_FD_ISOLATION_SELF_TEST_PASS "
        "fds=0,1,2,7,8,9,10,11,12,14\n"
    );
    return 0;
}

static int purpose_fd_report_child(const char *purpose) {
    const char *expected = NULL;
    if (strcmp(purpose, "exporter") == 0) {
        expected = "0,1,2,7,9,14";
    } else if (strcmp(purpose, "canary") == 0) {
        expected = "0,1,2,7,10,12,14";
    } else {
        return 126;
    }
    char descriptors[256];
    return collect_open_descriptors(descriptors, sizeof(descriptors))
            && strcmp(descriptors, expected) == 0
            && write_all(STDOUT_FILENO, descriptors, strlen(descriptors))
        ? 0
        : 127;
}

static char *run_purpose_fd_child(
    const char *executable,
    const char *purpose,
    const int *targets,
    size_t target_count
) {
    int sources[8];
    if (target_count == 0U
            || target_count > sizeof(sources) / sizeof(sources[0])) {
        fail_closed("purpose FD self-test target set is invalid");
    }
    for (size_t index = 0U; index < target_count; ++index) {
        sources[index] = open("/dev/null", O_RDONLY | O_NOFOLLOW);
        if (sources[index] < 0) {
            fail_closed("purpose FD self-test source could not be opened");
        }
    }
    const int leaked_secret = open("/dev/null", O_RDONLY | O_NOFOLLOW);
    int output_pipe[2];
    if (leaked_secret < 0 || pipe(output_pipe) != 0) {
        fail_closed("purpose FD self-test fixture could not be opened");
    }
    const pid_t child = fork();
    if (child < 0) {
        fail_closed("purpose FD self-test fork failed");
    }
    if (child == 0) {
        struct descriptor_mapping mappings[9];
        mappings[0] = (struct descriptor_mapping){
            output_pipe[1], STDOUT_FILENO
        };
        int kept[11] = {STDIN_FILENO, STDOUT_FILENO, STDERR_FILENO};
        for (size_t index = 0U; index < target_count; ++index) {
            mappings[index + 1U] = (struct descriptor_mapping){
                sources[index], targets[index]
            };
            kept[index + 3U] = targets[index];
        }
        if (!remap_descriptors_and_close_others(
                mappings,
                target_count + 1U,
                kept,
                target_count + 3U)) {
            _exit(120);
        }
        char *const child_argv[] = {
            (char *)executable,
            (char *)"--purpose-fd-report-child-v1",
            (char *)purpose,
            NULL,
        };
        char *const clean_environment[] = {
            (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin",
            (char *)"HOME=/var/empty",
            (char *)"LANG=C",
            (char *)"LC_ALL=C",
            NULL,
        };
        execve(executable, child_argv, clean_environment);
        _exit(121);
    }
    (void)close(output_pipe[1]);
    for (size_t index = 0U; index < target_count; ++index) {
        (void)close(sources[index]);
    }
    (void)close(leaked_secret);
    size_t length = 0U;
    char *report = read_bounded(output_pipe[0], 255U, &length);
    (void)close(output_pipe[0]);
    int status = 0;
    if (waitpid(child, &status, 0) != child
            || !WIFEXITED(status) || WEXITSTATUS(status) != 0
            || report == NULL || length == 0U) {
        free(report);
        fail_closed("purpose FD isolation child failed");
    }
    return report;
}

static int purpose_fd_isolation_self_test(const char *executable) {
    const int exporter_targets[] = {
        E1_LAUNCH_RECEIPT_FD,
        E1_EXPORTER_CAPABILITY_FD,
        E1_RUN_ROOT_FD,
    };
    const int canary_targets[] = {
        E1_LAUNCH_RECEIPT_FD,
        E1_CANARY_CAPABILITY_FD,
        E1_CANARY_SCRIPT_FD,
        E1_RUN_ROOT_FD,
    };
    char *exporter = run_purpose_fd_child(
        executable,
        "exporter",
        exporter_targets,
        sizeof(exporter_targets) / sizeof(exporter_targets[0])
    );
    char *canary = run_purpose_fd_child(
        executable,
        "canary",
        canary_targets,
        sizeof(canary_targets) / sizeof(canary_targets[0])
    );
    const bool passed = strcmp(exporter, "0,1,2,7,9,14") == 0
        && strcmp(canary, "0,1,2,7,10,12,14") == 0;
    free(exporter);
    free(canary);
    if (!passed) {
        fail_closed("purpose FD isolation self-test failed");
    }
    (void)printf(
        "BIM_LW2_E1_PURPOSE_FD_ISOLATION_SELF_TEST_PASS "
        "exporter=0,1,2,7,9,14 canary=0,1,2,7,10,12,14\n"
    );
    return 0;
}

static int trusted_helper_echo_child(void) {
    char descriptors[64];
    size_t input_length = 0U;
    char *input = read_bounded(STDIN_FILENO, 128U, &input_length);
    const bool valid = input != NULL
        && strcmp(input, "fd-collision-probe") == 0
        && collect_open_descriptors(descriptors, sizeof(descriptors))
        && strcmp(descriptors, "0,1,2") == 0
        && write_all(STDOUT_FILENO, input, input_length);
    free(input);
    return valid ? 0 : 125;
}

static int trusted_helper_fd_self_test(const char *executable) {
    const int saved_stdout = fcntl(
        STDOUT_FILENO, F_DUPFD_CLOEXEC, 32
    );
    const int saved_stderr = fcntl(
        STDERR_FILENO, F_DUPFD_CLOEXEC, 32
    );
    if (saved_stdout < 0 || saved_stderr < 0
            || close(STDIN_FILENO) != 0
            || close(STDOUT_FILENO) != 0
            || close(STDERR_FILENO) != 0) {
        fail_closed("trusted helper FD self-test setup failed");
    }
    char *const helper_argv[] = {
        (char *)executable,
        (char *)"--trusted-helper-echo-child-v1",
        NULL,
    };
    size_t response_length = 0U;
    char *response = run_trusted_helper(
        executable,
        helper_argv,
        "fd-collision-probe",
        &response_length
    );
    const bool restored = dup2(saved_stdout, STDOUT_FILENO) >= 0
        && dup2(saved_stderr, STDERR_FILENO) >= 0;
    (void)close(saved_stdout);
    (void)close(saved_stderr);
    const bool passed = restored && response != NULL
        && response_length == strlen("fd-collision-probe")
        && strcmp(response, "fd-collision-probe") == 0;
    free(response);
    if (!passed) {
        fail_closed("trusted helper FD self-test failed");
    }
    (void)printf("BIM_LW2_E1_TRUSTED_HELPER_FD_SELF_TEST_PASS\n");
    return 0;
}

static bool configure_offline_formal_guard(
    const char *run_id,
    const char *config_path,
    const char *config_sha256,
    const char *guard_path,
    const char *guard_sha256,
    const char *helper_path,
    const char *helper_sha256,
    const char *state_root_path,
    const char *state_path,
    uid_t owner,
    struct file_binding *config,
    struct file_binding *guard,
    struct file_binding *snapshot_helper,
    struct directory_binding *state_root
) {
    char expected_state_path[PATH_MAX];
    const int expected_state_length = snprintf(
        expected_state_path, sizeof(expected_state_path),
        "%s/%s-formal-state.json", state_root_path, run_id
    );
    if (!is_safe_token(run_id, 12U)
            || !exact_formal_guard_layout(guard_path, helper_path)
            || !bind_user_file(
                config_path, config_sha256, 0600, owner, config)
            || !bind_user_file(
                guard_path, guard_sha256, 0755, owner, guard)
            || !bind_user_file(
                helper_path, helper_sha256, 0644, owner, snapshot_helper)
            || !exact_formal_state_root_layout(
                state_root_path, owner, run_id)
            || !bind_user_directory_identity(
                state_root_path, 0700, owner, state_root)
            || expected_state_length <= 0
            || (size_t)expected_state_length >= sizeof(expected_state_path)
            || strcmp(state_path, expected_state_path) != 0) {
        return false;
    }
    (void)memcpy(formal_guard_run_id, run_id, strlen(run_id) + 1U);
    (void)memcpy(formal_guard_bound_path, guard->path,
        strlen(guard->path) + 1U);
    (void)memcpy(formal_guard_config_path, config->path,
        strlen(config->path) + 1U);
    (void)memcpy(formal_guard_state_path, state_path,
        strlen(state_path) + 1U);
    formal_guard_descriptor = guard->descriptor;
    formal_guard_state_root_descriptor = state_root->descriptor;
    formal_guard_real_uid = owner;
    formal_guard_real_gid = getgid();
    formal_guard_expected_device = (unsigned long long)guard->info.st_dev;
    formal_guard_expected_inode = (unsigned long long)guard->info.st_ino;
    formal_guard_expected_mode = (unsigned)(guard->info.st_mode & 07777U);
    (void)memcpy(formal_guard_expected_sha256, guard->sha256,
        sizeof(formal_guard_expected_sha256));
    (void)memcpy(formal_helper_expected_sha256, snapshot_helper->sha256,
        sizeof(formal_helper_expected_sha256));
    formal_helper_expected_device =
        (unsigned long long)snapshot_helper->info.st_dev;
    formal_helper_expected_inode =
        (unsigned long long)snapshot_helper->info.st_ino;
    formal_helper_expected_mode =
        (unsigned)(snapshot_helper->info.st_mode & 07777U);
    return true;
}

static int formal_guard_offline_probe(
    int argc,
    char *const argv[]
) {
    const bool after = argc == 15 && strcmp(argv[2], "after") == 0;
    const bool before = argc == 12 && strcmp(argv[2], "before") == 0;
    const uid_t owner = getuid();
    if ((!before && !after) || owner != geteuid() || getgid() != getegid()) {
        fail_closed("formal guard offline probe arguments are invalid");
    }
    struct file_binding config = {.descriptor = -1};
    struct file_binding guard = {.descriptor = -1};
    struct file_binding snapshot_helper = {.descriptor = -1};
    struct directory_binding state_root = {.descriptor = -1};
    if (!configure_offline_formal_guard(
            argv[3], argv[4], argv[5], argv[6], argv[7], argv[8], argv[9],
            argv[10], argv[11], owner, &config, &guard, &snapshot_helper,
            &state_root)) {
        fail_closed("formal guard offline binding failed");
    }
    if (after) {
        if (!is_lower_hex(argv[12], 64U)) {
            fail_closed("formal guard offline state digest is invalid");
        }
        (void)memcpy(formal_guard_state_sha256, argv[12], 65U);
        formal_guard_state_device = parse_identity(argv[13]);
        formal_guard_state_inode = parse_identity(argv[14]);
    }
    char *response = NULL;
    size_t response_length = 0U;
    int status = -1;
    const bool executed = run_formal_guard_process(
        after, &response, &response_length, &status
    );
    const bool wrote = executed && response != NULL
        && write_all(STDOUT_FILENO, response, response_length);
    free(response);
    if (!wrote || status < 0 || status > 255) {
        fail_closed("formal guard offline probe execution failed");
    }
    return status;
}

static bool write_offline_marker(
    const char *path,
    const char *payload,
    mode_t mode
) {
    if (path == NULL || path[0] != '/' || strlen(path) >= PATH_MAX) {
        return false;
    }
    const int descriptor = open(
        path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, mode
    );
    const size_t length = strlen(payload);
    const bool valid = descriptor >= 0
        && fchmod(descriptor, mode) == 0
        && write_all(descriptor, payload, length)
        && fsync(descriptor) == 0;
    if (descriptor >= 0) (void)close(descriptor);
    return valid;
}

static bool replace_offline_snapshot_value(const char *path, uid_t owner) {
    if (path == NULL || path[0] != '/' || strlen(path) >= PATH_MAX) {
        return false;
    }
    const int descriptor = open(path, O_WRONLY | O_NOFOLLOW);
    struct stat info;
    static const char changed[] = "changed-snapshot\n";
    const bool valid = descriptor >= 0
        && fstat(descriptor, &info) == 0
        && S_ISREG(info.st_mode)
        && info.st_uid == owner
        && info.st_nlink == 1U
        && (info.st_mode & 07777U) == 0600
        && extended_acl_state(path) == 0
        && ftruncate(descriptor, 0) == 0
        && write_all(descriptor, changed, sizeof(changed) - 1U)
        && fsync(descriptor) == 0;
    if (descriptor >= 0) (void)close(descriptor);
    return valid;
}

static void arm_offline_run_root(const char *run_id, uid_t owner) {
    char name[64];
    const int name_length = snprintf(
        name, sizeof(name), "bim-lw2-e1-%s", run_id
    );
    const int temporary_root = open(
        E1_TMP_ROOT, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    if (name_length <= 0 || (size_t)name_length >= sizeof(name)
            || temporary_root < 0
            || mkdirat(temporary_root, name, 0700) != 0) {
        if (temporary_root >= 0) (void)close(temporary_root);
        fail_closed("offline run root could not be created");
    }
    const int run_root = openat(
        temporary_root, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW
    );
    struct stat info;
    struct stat path_info;
    const bool valid = run_root >= 0
        && fstat(run_root, &info) == 0
        && fstatat(temporary_root, name, &path_info, AT_SYMLINK_NOFOLLOW) == 0
        && S_ISDIR(info.st_mode)
        && info.st_uid == owner
        && (info.st_mode & 07777U) == 0700
        && info.st_dev == path_info.st_dev
        && info.st_ino == path_info.st_ino;
    if (run_root >= 0) (void)close(run_root);
    (void)close(temporary_root);
    if (!valid) {
        fail_closed("offline run root identity could not be frozen");
    }
    arm_run_root_cleanup(run_id, &info);
}

static void arm_offline_formal_lifecycle(
    char *const argv[],
    uid_t owner,
    struct file_binding *config,
    struct file_binding *guard,
    struct file_binding *snapshot_helper,
    struct directory_binding *state_root
) {
    if (!configure_offline_formal_guard(
            argv[3], argv[4], argv[5], argv[6], argv[7], argv[8], argv[9],
            argv[10], argv[11], owner, config, guard, snapshot_helper,
            state_root)) {
        fail_closed("armed formal offline binding failed");
    }
    install_termination_handlers();
    char before_sha256[65];
    if (!run_formal_before(
            state_root, config, guard, snapshot_helper, owner,
            before_sha256)) {
        fail_closed("armed formal offline --before failed");
    }
    arm_offline_run_root(argv[3], owner);
}

static int formal_armed_failure_offline_probe(
    int argc,
    char *const argv[]
) {
    const uid_t owner = getuid();
    if (argc != 14 || owner != geteuid() || getgid() != getegid()
            || !(strcmp(argv[2], "snapshot") == 0
                || strcmp(argv[2], "receipt") == 0)) {
        fail_closed("armed failure offline probe arguments are invalid");
    }
    struct file_binding config = {.descriptor = -1};
    struct file_binding guard = {.descriptor = -1};
    struct file_binding snapshot_helper = {.descriptor = -1};
    struct directory_binding state_root = {.descriptor = -1};
    arm_offline_formal_lifecycle(
        argv, owner, &config, &guard, &snapshot_helper, &state_root
    );
    if (!write_offline_marker(
            argv[13], "AUTHORIZATION_CONSUMED\n", 0600)) {
        fail_closed("offline consumption marker could not be written");
    }
    offline_root_owner = owner;
    if (strcmp(argv[2], "snapshot") == 0) {
        offline_snapshot_root = argv[12];
        (void)create_root_snapshot(
            argv[3], "fault-probe", &config, 0555, true
        );
    } else {
        offline_receipt_root = argv[12];
        char output_path[PATH_MAX];
        char output_sha256[65];
        (void)create_root_file(
            "fault-probe.json", "{}", output_path, output_sha256
        );
    }
    fail_closed("armed failure probe unexpectedly reached success");
    return 1;
}

static int signal_number_for_name(const char *name) {
    if (strcmp(name, "SIGINT") == 0) return SIGINT;
    if (strcmp(name, "SIGTERM") == 0) return SIGTERM;
    if (strcmp(name, "SIGHUP") == 0) return SIGHUP;
    return 0;
}

static int formal_signal_offline_probe(
    int argc,
    char *const argv[]
) {
    const uid_t owner = getuid();
    const int signal_number = argc == 14
        ? signal_number_for_name(argv[2]) : 0;
    if (signal_number == 0 || owner != geteuid() || getgid() != getegid()) {
        fail_closed("formal signal offline probe arguments are invalid");
    }
    struct file_binding config = {.descriptor = -1};
    struct file_binding guard = {.descriptor = -1};
    struct file_binding snapshot_helper = {.descriptor = -1};
    struct directory_binding state_root = {.descriptor = -1};
    arm_offline_formal_lifecycle(
        argv, owner, &config, &guard, &snapshot_helper, &state_root
    );
    const pid_t child = fork();
    if (child < 0) {
        fail_closed("signal probe child could not start");
    }
    if (child == 0) {
        struct sigaction default_action;
        (void)memset(&default_action, 0, sizeof(default_action));
        default_action.sa_handler = SIG_DFL;
        (void)sigemptyset(&default_action.sa_mask);
        if (sigaction(SIGINT, &default_action, NULL) != 0
                || sigaction(SIGTERM, &default_action, NULL) != 0
                || sigaction(SIGHUP, &default_action, NULL) != 0) {
            _exit(119);
        }
        if (!write_offline_marker(argv[12], "READY\n", 0600)) {
            _exit(120);
        }
        for (;;) pause();
    }
    active_child_pid = child;
    int status = 0;
    pid_t waited;
    do {
        waited = waitpid(child, &status, 0);
    } while (waited < 0 && errno == EINTR);
    active_child_pid = -1;
    char observed[64];
    const int observed_length = snprintf(
        observed, sizeof(observed), "FORWARDED:%d\n", signal_number
    );
    if (waited != child || !WIFSIGNALED(status)
            || WTERMSIG(status) != signal_number
            || termination_signal != signal_number
            || observed_length <= 0
            || (size_t)observed_length >= sizeof(observed)
            || !write_offline_marker(argv[13], observed, 0600)) {
        fail_closed("termination signal was not forwarded exactly");
    }
    fail_closed("termination signal completed without a PASS summary");
    return 1;
}

static int formal_canonical_fail_offline_probe(
    int argc,
    char *const argv[]
) {
    const uid_t owner = getuid();
    if (argc != 14 || strcmp(argv[2], "changed") != 0
            || owner != geteuid() || getgid() != getegid()) {
        fail_closed("canonical FAIL offline probe arguments are invalid");
    }
    struct file_binding config = {.descriptor = -1};
    struct file_binding guard = {.descriptor = -1};
    struct file_binding snapshot_helper = {.descriptor = -1};
    struct directory_binding state_root = {.descriptor = -1};
    arm_offline_formal_lifecycle(
        argv, owner, &config, &guard, &snapshot_helper, &state_root
    );
    if (!replace_offline_snapshot_value(argv[12], owner)) {
        fail_closed("canonical FAIL snapshot mutation failed");
    }
    char fail_receipt_sha256[65];
    const bool pass = run_formal_after(false, fail_receipt_sha256);
    cleanup_active_run_root();
    if (pass || !formal_guard_last_failure_canonical
            || !is_lower_hex(fail_receipt_sha256, 64U)
            || !write_offline_marker(
                argv[13], "CANONICAL_FAIL_VALIDATED\n", 0600)) {
        fail_closed("canonical FAIL was not fully validated");
    }
    fail_closed("canonical FAIL remained fail closed");
    return 1;
}

int main(int argc, char *const argv[]) {
    if (argc == 2 && strcmp(argv[1], "--fd-report-child-v1") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed("FD report child is forbidden while privileged");
        }
        return fd_report_child();
    }
    if (argc == 2
            && strcmp(argv[1], "--trusted-helper-echo-child-v1") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed("trusted helper echo child is forbidden while privileged");
        }
        return trusted_helper_echo_child();
    }
    if (argc == 3
            && strcmp(argv[1], "--purpose-fd-report-child-v1") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed("purpose FD report child is forbidden while privileged");
        }
        return purpose_fd_report_child(argv[2]);
    }
    if (argc == 2 && strcmp(argv[1], "--fd-isolation-self-test") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed("FD isolation diagnostic is forbidden while privileged");
        }
        return fd_isolation_self_test(argv[0]);
    }
    if (argc == 2
            && strcmp(argv[1], "--trusted-helper-fd-self-test") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed("trusted helper diagnostic is forbidden while privileged");
        }
        return trusted_helper_fd_self_test(argv[0]);
    }
    if (argc == 2
            && strcmp(argv[1], "--purpose-fd-isolation-self-test") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed("purpose FD diagnostic is forbidden while privileged");
        }
        return purpose_fd_isolation_self_test(argv[0]);
    }
    if (argc == 2 && strcmp(argv[1], "--self-test") == 0) {
        return self_test();
    }
    if (argc >= 2
            && strcmp(
                argv[1], "--process-isolation-offline-probe-v1") == 0) {
        return process_isolation_offline_probe(argc, argv);
    }
    if (argc == 2
            && strcmp(argv[1], "--worker-quiescence-self-test-v1") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed(
                "worker quiescence diagnostic is forbidden while privileged"
            );
        }
        return worker_quiescence_self_test();
    }
    if (argc >= 2
            && strcmp(argv[1], "--formal-guard-offline-probe-v1") == 0) {
        return formal_guard_offline_probe(argc, argv);
    }
    if (argc >= 2
            && strcmp(argv[1],
                "--formal-armed-failure-offline-probe-v1") == 0) {
        return formal_armed_failure_offline_probe(argc, argv);
    }
    if (argc >= 2
            && strcmp(argv[1], "--formal-signal-offline-probe-v1") == 0) {
        return formal_signal_offline_probe(argc, argv);
    }
    if (argc >= 2
            && strcmp(
                argv[1], "--formal-canonical-fail-offline-probe-v1") == 0) {
        return formal_canonical_fail_offline_probe(argc, argv);
    }
    if (argc == 3 && strcmp(argv[1], "--acl-state-v1") == 0) {
        if (getuid() != geteuid() || getgid() != getegid()) {
            fail_closed("ACL diagnostic is forbidden in a privileged process");
        }
        const int state = extended_acl_state(argv[2]);
        if (state < 0) {
            fail_closed("ACL diagnostic failed closed");
        }
        (void)printf("%s\n", state == 0 ? "CLEAR" : "EXTENDED");
        return state == 0 ? 0 : 3;
    }
    if (argc == 10 && strcmp(argv[1], "--cleanup-owned-tree-v1") == 0) {
        int index = 2;
        const char *kind = required_argument(argc, argv, &index, "--kind");
        if (strcmp(kind, "e1") == 0) {
            fail_closed("E1 run-root cleanup is parent-owned");
        }
        const char *run_id = required_argument(
            argc, argv, &index, "--run-id");
        const char *device = required_argument(
            argc, argv, &index, "--device");
        const char *inode = required_argument(argc, argv, &index, "--inode");
        return cleanup_owned_tree(kind, run_id, device, inode, true);
    }
    return run_launch(argc, argv);
}
