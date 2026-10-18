#define _DARWIN_C_SOURCE 1
#define _POSIX_C_SOURCE 200809L

#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>

#if defined(__APPLE__)
#include <sys/acl.h>
#endif

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#ifndef O_DIRECTORY
#error "E1 authorization helper requires O_DIRECTORY"
#endif
#ifndef O_NOFOLLOW
#error "E1 authorization helper requires O_NOFOLLOW"
#endif
#ifndef AT_SYMLINK_NOFOLLOW
#error "E1 authorization helper requires AT_SYMLINK_NOFOLLOW"
#endif
#ifndef F_DUPFD_CLOEXEC
#error "E1 authorization helper requires F_DUPFD_CLOEXEC"
#endif

#ifndef E1_ISSUER_KEY_PATH
#define E1_ISSUER_KEY_PATH \
    "/etc/zhuoyu/acceptance/bim-lw2-mainagent-issuer-public.pem"
#endif
#ifndef E1_ISSUER_KEY_SHA256
#define E1_ISSUER_KEY_SHA256 "UNCONFIGURED"
#endif
#ifndef E1_ISSUER_KEY_ID
#define E1_ISSUER_KEY_ID "UNCONFIGURED"
#endif
#ifndef E1_FORMAL_STATE_ANCHOR
#define E1_FORMAL_STATE_ANCHOR \
    "/private/var/db/zhuoyu/acceptance/bim-lw2-e1-formal-state"
#endif

#define E1_DEFAULT_LEDGER_ROOT \
    "/private/var/db/zhuoyu/acceptance/bim-lw2-e1-consumption"
#define E1_REQUEST_LIMIT (64U * 1024U)
#define E1_EVIDENCE_LIMIT (256U * 1024U)
#define E1_SIGNATURE_LIMIT (16U * 1024U)
#define E1_AUTHORIZATION_NONCE_DOMAIN \
    "BIM_LW2_E1_AUTHORIZATION_NONCE_V1"

struct sha256_context {
    uint32_t state[8];
    uint64_t bits;
    unsigned char block[64];
    size_t used;
};

struct evidence_binding {
    char path[PATH_MAX];
    char sha256[65];
    char identity_sha256[65];
    unsigned char *payload;
    size_t payload_length;
    struct stat info;
};

struct request_fields {
    char run_id[32];
    char git_head[65];
    char authorization_snapshot[PATH_MAX];
    char authorization_sha256[65];
    char iam_snapshot[PATH_MAX];
    char iam_sha256[65];
    char e0_snapshot[PATH_MAX];
    char e0_sha256[65];
    char formal_config[PATH_MAX];
    char formal_config_path_sha256[65];
    char formal_config_sha256[65];
    char formal_state_root[PATH_MAX];
    char formal_state_root_path_sha256[65];
    unsigned long long formal_state_root_device;
    unsigned long long formal_state_root_inode;
    char formal_guard[PATH_MAX];
    char formal_guard_path_sha256[65];
    char formal_guard_sha256[65];
    unsigned long long formal_guard_device;
    unsigned long long formal_guard_inode;
    char formal_snapshot_helper[PATH_MAX];
    char formal_snapshot_helper_path_sha256[65];
    char formal_snapshot_helper_sha256[65];
    unsigned long long formal_snapshot_helper_device;
    unsigned long long formal_snapshot_helper_inode;
    char canary_executor_path_sha256[65];
    char canary_executor_sha256[65];
    unsigned long long canary_executor_device;
    unsigned long long canary_executor_inode;
    unsigned long long canary_executor_size;
    unsigned long long canary_executor_mode;
    char canary_runner_path_sha256[65];
    char canary_runner_sha256[65];
    unsigned long long canary_runner_device;
    unsigned long long canary_runner_inode;
    unsigned long long canary_runner_size;
    unsigned long long canary_runner_mode;
};

struct authorization_fields {
    char run_id[32];
    char git_head[65];
    char e0_run_id[32];
    char e0_git_head[65];
    char e0_sha256[65];
    char formal_config_path_sha256[65];
    char formal_config_sha256[65];
    char formal_state_root_path_sha256[65];
    unsigned long long formal_state_root_device;
    unsigned long long formal_state_root_inode;
    char formal_guard_path_sha256[65];
    char formal_guard_sha256[65];
    unsigned long long formal_guard_device;
    unsigned long long formal_guard_inode;
    char formal_snapshot_helper_path_sha256[65];
    char formal_snapshot_helper_sha256[65];
    unsigned long long formal_snapshot_helper_device;
    unsigned long long formal_snapshot_helper_inode;
    char canary_executor_path_sha256[65];
    char canary_executor_sha256[65];
    unsigned long long canary_executor_device;
    unsigned long long canary_executor_inode;
    unsigned long long canary_executor_size;
    unsigned long long canary_executor_mode;
    char canary_runner_path_sha256[65];
    char canary_runner_sha256[65];
    unsigned long long canary_runner_device;
    unsigned long long canary_runner_inode;
    unsigned long long canary_runner_size;
    unsigned long long canary_runner_mode;
    char issued_at[32];
    char expires_at[32];
    char nonce[65];
    char iam_sha256[65];
    char principal_sha256[65];
    char bucket_scope_sha256[65];
    char source_one_sha256[65];
    char source_two_sha256[65];
    unsigned long long source_one_size;
    unsigned long long source_two_size;
};

struct cursor {
    const char *at;
    const char *end;
};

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

static void refuse(const char *code, const char *reason, int status) {
    (void)fprintf(stderr, "%s: %s worker=OFF release=NOT_RELEASED\n",
        code, reason);
    exit(status);
}

static bool write_all(int descriptor, const void *payload, size_t length) {
    const unsigned char *cursor_bytes = payload;
    while (length > 0U) {
        const ssize_t count = write(descriptor, cursor_bytes, length);
        if (count <= 0) {
            return false;
        }
        cursor_bytes += (size_t)count;
        length -= (size_t)count;
    }
    return true;
}

static uint32_t rotate_right(uint32_t value, unsigned int bits) {
    return (value >> bits) | (value << (32U - bits));
}

static void sha256_transform(
    struct sha256_context *context,
    const unsigned char block[64]
) {
    uint32_t words[64];
    for (size_t index = 0U; index < 16U; ++index) {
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
    for (size_t index = 0U; index < 64U; ++index) {
        const uint32_t sum1 = rotate_right(e, 6U)
            ^ rotate_right(e, 11U) ^ rotate_right(e, 25U);
        const uint32_t choice = (e & f) ^ ((~e) & g);
        const uint32_t temporary1 = h + sum1 + choice
            + SHA256_K[index] + words[index];
        const uint32_t sum0 = rotate_right(a, 2U)
            ^ rotate_right(a, 13U) ^ rotate_right(a, 22U);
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
    const unsigned char *bytes = payload;
    context->bits += (uint64_t)length * 8U;
    while (length > 0U) {
        const size_t available = sizeof(context->block) - context->used;
        const size_t count = length < available ? length : available;
        (void)memcpy(context->block + context->used, bytes, count);
        context->used += count;
        bytes += count;
        length -= count;
        if (context->used == sizeof(context->block)) {
            sha256_transform(context, context->block);
            context->used = 0U;
        }
    }
}

static void bytes_to_hex(const unsigned char *bytes, size_t length, char *out) {
    static const char digits[] = "0123456789abcdef";
    for (size_t index = 0U; index < length; ++index) {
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
    for (size_t index = 0U; index < 8U; ++index) {
        context->block[63U - index] =
            (unsigned char)(context->bits >> (index * 8U));
    }
    sha256_transform(context, context->block);
    unsigned char digest[32];
    for (size_t index = 0U; index < 8U; ++index) {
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

static bool lower_hex(const char *value, size_t length) {
    if (strlen(value) != length) {
        return false;
    }
    for (size_t index = 0U; index < length; ++index) {
        if (!((value[index] >= '0' && value[index] <= '9')
                || (value[index] >= 'a' && value[index] <= 'f'))) {
            return false;
        }
    }
    return true;
}

static bool safe_token(const char *value, size_t minimum, size_t maximum) {
    const size_t length = strlen(value);
    if (length < minimum || length > maximum) {
        return false;
    }
    for (size_t index = 0U; index < length; ++index) {
        if (!((value[index] >= 'a' && value[index] <= 'z')
                || (value[index] >= 'A' && value[index] <= 'Z')
                || (value[index] >= '0' && value[index] <= '9')
                || value[index] == '-' || value[index] == '_'
                || value[index] == '.')) {
            return false;
        }
    }
    return true;
}

static bool safe_run_id(const char *value) {
    return safe_token(value, 6U, 12U);
}

static bool same_snapshot(const struct stat *left, const struct stat *right) {
    if (left->st_dev != right->st_dev || left->st_ino != right->st_ino
            || left->st_mode != right->st_mode || left->st_uid != right->st_uid
            || left->st_gid != right->st_gid || left->st_nlink != right->st_nlink
            || left->st_size != right->st_size) {
        return false;
    }
#if defined(__APPLE__)
    return left->st_mtimespec.tv_sec == right->st_mtimespec.tv_sec
        && left->st_mtimespec.tv_nsec == right->st_mtimespec.tv_nsec
        && left->st_flags == right->st_flags;
#else
    return left->st_mtim.tv_sec == right->st_mtim.tv_sec
        && left->st_mtim.tv_nsec == right->st_mtim.tv_nsec;
#endif
}

static void identity_sha256(const struct stat *info, char output[65]) {
    char identity[512];
#if defined(__APPLE__)
    const long seconds = info->st_mtimespec.tv_sec;
    const long nanoseconds = info->st_mtimespec.tv_nsec;
    const unsigned long flags = info->st_flags;
#else
    const long seconds = info->st_mtim.tv_sec;
    const long nanoseconds = info->st_mtim.tv_nsec;
    const unsigned long flags = 0UL;
#endif
    const int length = snprintf(
        identity, sizeof(identity),
        "%llu:%llu:%llu:%u:%u:%u:%llu:%lld:%ld:%ld:%lu",
        (unsigned long long)info->st_dev,
        (unsigned long long)info->st_ino,
        (unsigned long long)info->st_size,
        (unsigned)(info->st_mode & 07777U),
        (unsigned)info->st_uid,
        (unsigned)info->st_gid,
        (unsigned long long)info->st_nlink,
        (long long)info->st_blocks,
        seconds,
        nanoseconds,
        flags
    );
    if (length <= 0 || (size_t)length >= sizeof(identity)) {
        output[0] = '\0';
        return;
    }
    sha256_bytes(identity, (size_t)length, output);
}

static bool has_extended_acl_path(const char *path) {
#if defined(__APPLE__)
    errno = 0;
    acl_t acl = acl_get_file(path, ACL_TYPE_EXTENDED);
    if (acl == NULL) {
        return errno != 0 && errno != ENOENT;
    }
    acl_entry_t entry;
    errno = 0;
    const int result = acl_get_entry(acl, ACL_FIRST_ENTRY, &entry);
    const int saved_errno = errno;
    (void)acl_free(acl);
    return result == 0 || (saved_errno != 0 && saved_errno != ENOENT);
#else
    (void)path;
    return false;
#endif
}

static bool has_extended_acl_fd(int descriptor) {
#if defined(__APPLE__)
    errno = 0;
    acl_t acl = acl_get_fd_np(descriptor, ACL_TYPE_EXTENDED);
    if (acl == NULL) {
        return errno != 0 && errno != ENOENT;
    }
    acl_entry_t entry;
    errno = 0;
    const int result = acl_get_entry(acl, ACL_FIRST_ENTRY, &entry);
    const int saved_errno = errno;
    (void)acl_free(acl);
    return result == 0 || (saved_errno != 0 && saved_errno != ENOENT);
#else
    (void)descriptor;
    return false;
#endif
}

static bool safe_parent_directory(const char *path, uid_t owner) {
    char parent[PATH_MAX];
    const size_t length = strlen(path);
    if (length == 0U || length >= sizeof(parent)) {
        return false;
    }
    (void)memcpy(parent, path, length + 1U);
    char *slash = strrchr(parent, '/');
    if (slash == NULL || slash == parent) {
        if (slash == parent) {
            slash[1] = '\0';
        } else {
            return false;
        }
    } else {
        *slash = '\0';
    }
    char canonical[PATH_MAX];
    struct stat info;
    const int descriptor = realpath(parent, canonical) == NULL
        ? -1 : open(parent, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    const bool valid = descriptor >= 0
        && strcmp(parent, canonical) == 0
        && fstat(descriptor, &info) == 0
        && S_ISDIR(info.st_mode)
        && info.st_uid == owner
        && (info.st_mode & 0022U) == 0U
        && !has_extended_acl_path(parent)
        && !has_extended_acl_fd(descriptor);
    if (descriptor >= 0) {
        (void)close(descriptor);
    }
    return valid;
}

static bool exact_directory_identity(
    const char *path,
    uid_t owner,
    mode_t mode
) {
    char canonical[PATH_MAX];
    struct stat path_info;
    const int descriptor = realpath(path, canonical) == NULL
        ? -1 : open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    struct stat descriptor_info;
    const bool valid = descriptor >= 0
        && strcmp(path, canonical) == 0
        && lstat(path, &path_info) == 0
        && fstat(descriptor, &descriptor_info) == 0
        && same_snapshot(&path_info, &descriptor_info)
        && S_ISDIR(descriptor_info.st_mode)
        && descriptor_info.st_uid == owner
        && (descriptor_info.st_mode & 07777U) == mode
        && !has_extended_acl_path(path)
        && !has_extended_acl_fd(descriptor);
    if (descriptor >= 0) (void)close(descriptor);
    return valid;
}

static bool root_owned_parent_chain(const char *path) {
    char current[PATH_MAX];
    const char *slash = strrchr(path, '/');
    const size_t length = slash == NULL ? 0U : (size_t)(slash - path);
    if (length == 0U || length >= sizeof(current)) return false;
    (void)memcpy(current, path, length);
    current[length] = '\0';
    for (;;) {
        struct stat info;
        if (lstat(current, &info) != 0 || !S_ISDIR(info.st_mode)
                || info.st_uid != 0 || (info.st_mode & 0022U) != 0U
                || has_extended_acl_path(current)) {
            return false;
        }
        if (strcmp(current, "/") == 0) return true;
        char *parent = strrchr(current, '/');
        if (parent == NULL) return false;
        if (parent == current) current[1] = '\0';
        else *parent = '\0';
    }
}

static bool exact_formal_state_root_layout(
    const char *path,
    const char *run_id,
    uid_t owner,
    bool test_mode
) {
    char expected[PATH_MAX];
    char user_parent[PATH_MAX];
    const int parent_length = snprintf(
        user_parent, sizeof(user_parent), "%s/%llu",
        E1_FORMAL_STATE_ANCHOR, (unsigned long long)owner
    );
    const int expected_length = snprintf(
        expected, sizeof(expected), "%s/%s", user_parent, run_id
    );
    const uid_t anchor_owner = test_mode ? owner : 0;
    return parent_length > 0
        && (size_t)parent_length < sizeof(user_parent)
        && expected_length > 0
        && (size_t)expected_length < sizeof(expected)
        && strcmp(path, expected) == 0
        && exact_directory_identity(
            E1_FORMAL_STATE_ANCHOR, anchor_owner, 0711)
        && (test_mode || root_owned_parent_chain(E1_FORMAL_STATE_ANCHOR))
        && exact_directory_identity(user_parent, owner, 0700)
        && exact_directory_identity(path, owner, 0700);
}

static unsigned char *read_bounded_fd(
    int descriptor,
    size_t maximum,
    size_t *length,
    bool rewind
) {
    unsigned char *payload = calloc(maximum + 1U, 1U);
    if (payload == NULL || (rewind && lseek(descriptor, 0, SEEK_SET) < 0)) {
        free(payload);
        return NULL;
    }
    size_t used = 0U;
    while (used <= maximum) {
        const ssize_t count = read(
            descriptor, payload + used, maximum + 1U - used
        );
        if (count == 0) {
            break;
        }
        if (count < 0) {
            free(payload);
            return NULL;
        }
        used += (size_t)count;
        if (used > maximum) {
            free(payload);
            return NULL;
        }
    }
    payload[used] = '\0';
    *length = used;
    return payload;
}

static bool bind_evidence_file(
    const char *path,
    const char *expected_sha256,
    mode_t expected_mode,
    uid_t owner,
    struct evidence_binding *binding
) {
    if (path == NULL || path[0] != '/' || !lower_hex(expected_sha256, 64U)) {
        return false;
    }
    char canonical[PATH_MAX];
    struct stat path_before;
    const bool canonical_ok = realpath(path, canonical) != NULL
        && strcmp(path, canonical) == 0;
    const bool stat_ok = lstat(path, &path_before) == 0;
    const bool parent_ok = safe_parent_directory(path, owner);
    const bool path_acl = has_extended_acl_path(path);
    if (!canonical_ok || !stat_ok
            || !S_ISREG(path_before.st_mode) || path_before.st_uid != owner
            || (path_before.st_mode & 07777U) != expected_mode
            || path_before.st_nlink != 1U
            || !parent_ok || path_acl) {
        return false;
    }
    const int descriptor = open(path, O_RDONLY | O_NOFOLLOW);
    struct stat before;
    struct stat after;
    struct stat path_after;
    size_t payload_length = 0U;
    unsigned char *payload = NULL;
    char digest[65];
    bool valid = descriptor >= 0
        && fstat(descriptor, &before) == 0
        && same_snapshot(&path_before, &before)
        && !has_extended_acl_fd(descriptor);
    if (valid) {
        payload = read_bounded_fd(
            descriptor, E1_EVIDENCE_LIMIT, &payload_length, true
        );
        valid = payload != NULL && payload_length > 0U;
    }
    if (valid) {
        sha256_bytes(payload, payload_length, digest);
        valid = strcmp(digest, expected_sha256) == 0
            && fstat(descriptor, &after) == 0
            && lstat(path, &path_after) == 0
            && same_snapshot(&before, &after)
            && same_snapshot(&after, &path_after)
            && !has_extended_acl_path(path)
            && !has_extended_acl_fd(descriptor);
    }
    if (descriptor >= 0) {
        (void)close(descriptor);
    }
    if (!valid) {
        free(payload);
        return false;
    }
    (void)memset(binding, 0, sizeof(*binding));
    (void)memcpy(binding->path, path, strlen(path) + 1U);
    (void)memcpy(binding->sha256, digest, sizeof(digest));
    binding->payload = payload;
    binding->payload_length = payload_length;
    binding->info = after;
    identity_sha256(&after, binding->identity_sha256);
    return lower_hex(binding->identity_sha256, 64U);
}

static bool bind_private_directory(
    const char *path,
    unsigned long long expected_device,
    unsigned long long expected_inode,
    uid_t owner,
    const char *run_id,
    bool test_mode,
    struct stat *bound
) {
    if (path == NULL || path[0] != '/' || expected_device == 0U
            || expected_inode == 0U) {
        return false;
    }
    char canonical[PATH_MAX];
    struct stat path_before;
    const bool canonical_ok = realpath(path, canonical) != NULL
        && strcmp(path, canonical) == 0;
    const bool stat_ok = lstat(path, &path_before) == 0;
    const bool parent_ok = exact_formal_state_root_layout(
        path, run_id, owner, test_mode
    );
    if (!canonical_ok || !stat_ok || !S_ISDIR(path_before.st_mode)
            || path_before.st_uid != owner
            || (path_before.st_mode & 07777U) != 0700
            || path_before.st_nlink < 1U
            || (unsigned long long)path_before.st_dev != expected_device
            || (unsigned long long)path_before.st_ino != expected_inode
            || !parent_ok || has_extended_acl_path(path)) {
        return false;
    }
    const int descriptor = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    struct stat descriptor_info;
    struct stat path_after;
    const bool valid = descriptor >= 0
        && fstat(descriptor, &descriptor_info) == 0
        && same_snapshot(&path_before, &descriptor_info)
        && fstatat(descriptor, ".", &path_after, AT_SYMLINK_NOFOLLOW) == 0
        && same_snapshot(&descriptor_info, &path_after)
        && !has_extended_acl_fd(descriptor)
        && !has_extended_acl_path(path);
    if (descriptor >= 0) {
        (void)close(descriptor);
    }
    if (!valid) {
        return false;
    }
    *bound = descriptor_info;
    return true;
}

static bool exact_formal_guard_layout(
    const char *guard_path,
    const char *snapshot_helper_path
) {
    if (guard_path == NULL || snapshot_helper_path == NULL) {
        return false;
    }
    const char *guard_name = strrchr(guard_path, '/');
    const char *helper_name = strrchr(snapshot_helper_path, '/');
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

static void release_binding(struct evidence_binding *binding) {
    if (binding->payload != NULL) {
        (void)memset(binding->payload, 0, binding->payload_length + 1U);
        free(binding->payload);
        binding->payload = NULL;
    }
}

static bool expect_literal(struct cursor *cursor, const char *literal) {
    const size_t length = strlen(literal);
    if ((size_t)(cursor->end - cursor->at) < length
            || memcmp(cursor->at, literal, length) != 0) {
        return false;
    }
    cursor->at += length;
    return true;
}

static bool parse_string(
    struct cursor *cursor,
    char *output,
    size_t capacity
) {
    if (cursor->at >= cursor->end || *cursor->at != '"') {
        return false;
    }
    ++cursor->at;
    const char *start = cursor->at;
    while (cursor->at < cursor->end && *cursor->at != '"') {
        const unsigned char character = (unsigned char)*cursor->at;
        if (character < 0x20U || character == '\\') {
            return false;
        }
        ++cursor->at;
    }
    const size_t length = (size_t)(cursor->at - start);
    if (cursor->at >= cursor->end || length == 0U || length >= capacity) {
        return false;
    }
    (void)memcpy(output, start, length);
    output[length] = '\0';
    ++cursor->at;
    return true;
}

static bool parse_unsigned(
    struct cursor *cursor,
    unsigned long long *output
) {
    if (cursor->at >= cursor->end || *cursor->at < '0'
            || *cursor->at > '9') {
        return false;
    }
    if (*cursor->at == '0'
            && cursor->at + 1 < cursor->end
            && cursor->at[1] >= '0' && cursor->at[1] <= '9') {
        return false;
    }
    errno = 0;
    char *end = NULL;
    const unsigned long long value = strtoull(cursor->at, &end, 10);
    if (errno != 0 || end == cursor->at || end > cursor->end) {
        return false;
    }
    cursor->at = end;
    *output = value;
    return true;
}

static bool parse_request(const char *payload, struct request_fields *fields) {
    struct cursor cursor = {payload, payload + strlen(payload)};
    return expect_literal(&cursor,
            "{\"schemaVersion\":\"BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_REQUEST_V3\","
            "\"runId\":")
        && parse_string(&cursor, fields->run_id, sizeof(fields->run_id))
        && expect_literal(&cursor, ",\"gitHead\":")
        && parse_string(&cursor, fields->git_head, sizeof(fields->git_head))
        && expect_literal(&cursor, ",\"authorizationSnapshot\":")
        && parse_string(&cursor, fields->authorization_snapshot,
            sizeof(fields->authorization_snapshot))
        && expect_literal(&cursor, ",\"authorizationSha256\":")
        && parse_string(&cursor, fields->authorization_sha256,
            sizeof(fields->authorization_sha256))
        && expect_literal(&cursor, ",\"signedIamReceiptSnapshot\":")
        && parse_string(&cursor, fields->iam_snapshot,
            sizeof(fields->iam_snapshot))
        && expect_literal(&cursor, ",\"signedIamReceiptSha256\":")
        && parse_string(&cursor, fields->iam_sha256,
            sizeof(fields->iam_sha256))
        && expect_literal(&cursor, ",\"e0ReceiptSnapshot\":")
        && parse_string(&cursor, fields->e0_snapshot,
            sizeof(fields->e0_snapshot))
        && expect_literal(&cursor, ",\"e0ReceiptSha256\":")
        && parse_string(&cursor, fields->e0_sha256,
            sizeof(fields->e0_sha256))
        && expect_literal(&cursor, ",\"formalSnapshotConfig\":")
        && parse_string(&cursor, fields->formal_config,
            sizeof(fields->formal_config))
        && expect_literal(&cursor, ",\"formalSnapshotConfigPathSha256\":")
        && parse_string(&cursor, fields->formal_config_path_sha256,
            sizeof(fields->formal_config_path_sha256))
        && expect_literal(&cursor, ",\"formalSnapshotConfigSha256\":")
        && parse_string(&cursor, fields->formal_config_sha256,
            sizeof(fields->formal_config_sha256))
        && expect_literal(&cursor, ",\"formalStateRoot\":")
        && parse_string(&cursor, fields->formal_state_root,
            sizeof(fields->formal_state_root))
        && expect_literal(&cursor, ",\"formalStateRootPathSha256\":")
        && parse_string(&cursor, fields->formal_state_root_path_sha256,
            sizeof(fields->formal_state_root_path_sha256))
        && expect_literal(&cursor, ",\"formalStateRootDevice\":")
        && parse_unsigned(&cursor, &fields->formal_state_root_device)
        && expect_literal(&cursor, ",\"formalStateRootInode\":")
        && parse_unsigned(&cursor, &fields->formal_state_root_inode)
        && expect_literal(&cursor, ",\"formalGuard\":")
        && parse_string(&cursor, fields->formal_guard,
            sizeof(fields->formal_guard))
        && expect_literal(&cursor, ",\"formalGuardPathSha256\":")
        && parse_string(&cursor, fields->formal_guard_path_sha256,
            sizeof(fields->formal_guard_path_sha256))
        && expect_literal(&cursor, ",\"formalGuardSha256\":")
        && parse_string(&cursor, fields->formal_guard_sha256,
            sizeof(fields->formal_guard_sha256))
        && expect_literal(&cursor, ",\"formalGuardDevice\":")
        && parse_unsigned(&cursor, &fields->formal_guard_device)
        && expect_literal(&cursor, ",\"formalGuardInode\":")
        && parse_unsigned(&cursor, &fields->formal_guard_inode)
        && expect_literal(&cursor, ",\"formalSnapshotHelper\":")
        && parse_string(&cursor, fields->formal_snapshot_helper,
            sizeof(fields->formal_snapshot_helper))
        && expect_literal(&cursor,
            ",\"formalSnapshotHelperPathSha256\":")
        && parse_string(&cursor,
            fields->formal_snapshot_helper_path_sha256,
            sizeof(fields->formal_snapshot_helper_path_sha256))
        && expect_literal(&cursor, ",\"formalSnapshotHelperSha256\":")
        && parse_string(&cursor, fields->formal_snapshot_helper_sha256,
            sizeof(fields->formal_snapshot_helper_sha256))
        && expect_literal(&cursor, ",\"formalSnapshotHelperDevice\":")
        && parse_unsigned(&cursor, &fields->formal_snapshot_helper_device)
        && expect_literal(&cursor, ",\"formalSnapshotHelperInode\":")
        && parse_unsigned(&cursor, &fields->formal_snapshot_helper_inode)
        && expect_literal(&cursor, ",\"canaryExecutorPathSha256\":")
        && parse_string(&cursor, fields->canary_executor_path_sha256,
            sizeof(fields->canary_executor_path_sha256))
        && expect_literal(&cursor, ",\"canaryExecutorSha256\":")
        && parse_string(&cursor, fields->canary_executor_sha256,
            sizeof(fields->canary_executor_sha256))
        && expect_literal(&cursor, ",\"canaryExecutorDevice\":")
        && parse_unsigned(&cursor, &fields->canary_executor_device)
        && expect_literal(&cursor, ",\"canaryExecutorInode\":")
        && parse_unsigned(&cursor, &fields->canary_executor_inode)
        && expect_literal(&cursor, ",\"canaryExecutorSize\":")
        && parse_unsigned(&cursor, &fields->canary_executor_size)
        && expect_literal(&cursor, ",\"canaryExecutorMode\":")
        && parse_unsigned(&cursor, &fields->canary_executor_mode)
        && expect_literal(&cursor, ",\"prebuiltTestRunnerPathSha256\":")
        && parse_string(&cursor, fields->canary_runner_path_sha256,
            sizeof(fields->canary_runner_path_sha256))
        && expect_literal(&cursor, ",\"prebuiltTestRunnerSha256\":")
        && parse_string(&cursor, fields->canary_runner_sha256,
            sizeof(fields->canary_runner_sha256))
        && expect_literal(&cursor, ",\"prebuiltTestRunnerDevice\":")
        && parse_unsigned(&cursor, &fields->canary_runner_device)
        && expect_literal(&cursor, ",\"prebuiltTestRunnerInode\":")
        && parse_unsigned(&cursor, &fields->canary_runner_inode)
        && expect_literal(&cursor, ",\"prebuiltTestRunnerSize\":")
        && parse_unsigned(&cursor, &fields->canary_runner_size)
        && expect_literal(&cursor, ",\"prebuiltTestRunnerMode\":")
        && parse_unsigned(&cursor, &fields->canary_runner_mode)
        && expect_literal(&cursor,
            ",\"projectId\":505,\"sourceFileIds\":[18497,18498],"
            "\"sourceObjectVersionIds\":[11458,11459]}")
        && cursor.at == cursor.end
        && safe_run_id(fields->run_id)
        && (lower_hex(fields->git_head, 40U)
            || lower_hex(fields->git_head, 64U))
        && lower_hex(fields->authorization_sha256, 64U)
        && lower_hex(fields->iam_sha256, 64U)
        && lower_hex(fields->e0_sha256, 64U)
        && lower_hex(fields->formal_config_path_sha256, 64U)
        && lower_hex(fields->formal_config_sha256, 64U)
        && lower_hex(fields->formal_state_root_path_sha256, 64U)
        && fields->formal_state_root_device > 0U
        && fields->formal_state_root_inode > 0U
        && lower_hex(fields->formal_guard_path_sha256, 64U)
        && lower_hex(fields->formal_guard_sha256, 64U)
        && fields->formal_guard_device > 0U
        && fields->formal_guard_inode > 0U
        && lower_hex(fields->formal_snapshot_helper_path_sha256, 64U)
        && lower_hex(fields->formal_snapshot_helper_sha256, 64U)
        && fields->formal_snapshot_helper_device > 0U
        && fields->formal_snapshot_helper_inode > 0U
        && lower_hex(fields->canary_executor_path_sha256, 64U)
        && lower_hex(fields->canary_executor_sha256, 64U)
        && fields->canary_executor_device > 0U
        && fields->canary_executor_inode > 0U
        && fields->canary_executor_size > 0U
        && fields->canary_executor_mode == 0555U
        && lower_hex(fields->canary_runner_path_sha256, 64U)
        && lower_hex(fields->canary_runner_sha256, 64U)
        && fields->canary_runner_device > 0U
        && fields->canary_runner_inode > 0U
        && fields->canary_runner_size > 0U
        && fields->canary_runner_mode == 0555U
        && fields->authorization_snapshot[0] == '/'
        && fields->iam_snapshot[0] == '/'
        && fields->e0_snapshot[0] == '/'
        && fields->formal_config[0] == '/'
        && fields->formal_state_root[0] == '/'
        && fields->formal_guard[0] == '/'
        && fields->formal_snapshot_helper[0] == '/';
}

static bool base64_decode(
    const char *input,
    unsigned char **output,
    size_t *output_length
) {
    static const char alphabet[] =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    int decoding[256] = {0};
    for (size_t index = 0U; index < sizeof(alphabet) - 1U; ++index) {
        decoding[(unsigned char)alphabet[index]] = (int)index + 1;
    }
    const size_t length = strlen(input);
    if (length == 0U || length % 4U != 0U
            || length > E1_SIGNATURE_LIMIT * 2U) {
        return false;
    }
    unsigned char *decoded = calloc(length / 4U * 3U + 1U, 1U);
    if (decoded == NULL) {
        return false;
    }
    size_t used = 0U;
    for (size_t offset = 0U; offset < length; offset += 4U) {
        unsigned int values[4];
        size_t padding = 0U;
        for (size_t index = 0U; index < 4U; ++index) {
            const unsigned char character = (unsigned char)input[offset + index];
            if (character == '=') {
                values[index] = 0U;
                ++padding;
            } else if (decoding[character] != 0) {
                values[index] = (unsigned int)(decoding[character] - 1);
            } else {
                free(decoded);
                return false;
            }
        }
        if (padding > 2U || (padding != 0U && offset + 4U != length)
                || (padding == 1U && input[offset + 3U] != '=')
                || (padding == 2U && (input[offset + 2U] != '='
                    || input[offset + 3U] != '='))) {
            free(decoded);
            return false;
        }
        decoded[used++] =
            (unsigned char)((values[0] << 2U) | (values[1] >> 4U));
        if (padding < 2U) {
            decoded[used++] =
                (unsigned char)((values[1] << 4U) | (values[2] >> 2U));
        }
        if (padding == 0U) {
            decoded[used++] =
                (unsigned char)((values[2] << 6U) | values[3]);
        }
    }
    if (used == 0U || used > E1_SIGNATURE_LIMIT) {
        free(decoded);
        return false;
    }
    *output = decoded;
    *output_length = used;
    return true;
}

static void close_except_verifier_descriptors(void) {
    long maximum = sysconf(_SC_OPEN_MAX);
    if (maximum < 0 || maximum > 65536) {
        maximum = 65536;
    }
    for (int descriptor = 5; descriptor < maximum; ++descriptor) {
        (void)close(descriptor);
    }
}

static bool verify_rsa_sha256(
    const unsigned char *public_key,
    size_t public_key_length,
    const unsigned char *signature,
    size_t signature_length,
    const unsigned char *payload,
    size_t payload_length
) {
    int key_pipe[2] = {-1, -1};
    int signature_pipe[2] = {-1, -1};
    int input_pipe[2] = {-1, -1};
    if (pipe(key_pipe) != 0 || pipe(signature_pipe) != 0
            || pipe(input_pipe) != 0) {
        goto failed;
    }
    const pid_t child = fork();
    if (child < 0) {
        goto failed;
    }
    if (child == 0) {
        const int key_fd = fcntl(key_pipe[0], F_DUPFD_CLOEXEC, 20);
        const int signature_fd = fcntl(
            signature_pipe[0], F_DUPFD_CLOEXEC, 20
        );
        const int input_fd = fcntl(input_pipe[0], F_DUPFD_CLOEXEC, 20);
        if (key_fd < 0 || signature_fd < 0 || input_fd < 0
                || dup2(input_fd, STDIN_FILENO) < 0
                || dup2(key_fd, 3) < 0 || dup2(signature_fd, 4) < 0) {
            _exit(120);
        }
        close_except_verifier_descriptors();
        const int null_fd = open("/dev/null", O_WRONLY | O_NOFOLLOW);
        if (null_fd < 0 || dup2(null_fd, STDOUT_FILENO) < 0
                || dup2(null_fd, STDERR_FILENO) < 0
                || setgid(getgid()) != 0 || setuid(getuid()) != 0) {
            _exit(121);
        }
        if (null_fd > 4) {
            (void)close(null_fd);
        }
        char *const arguments[] = {
            (char *)"/usr/bin/openssl", (char *)"dgst", (char *)"-sha256",
            (char *)"-verify", (char *)"/dev/fd/3",
            (char *)"-signature", (char *)"/dev/fd/4", NULL,
        };
        char *const environment[] = {
            (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin",
            (char *)"HOME=/var/empty", (char *)"LANG=C",
            (char *)"LC_ALL=C", NULL,
        };
        execve("/usr/bin/openssl", arguments, environment);
        _exit(122);
    }
    (void)close(key_pipe[0]);
    key_pipe[0] = -1;
    (void)close(signature_pipe[0]);
    signature_pipe[0] = -1;
    (void)close(input_pipe[0]);
    input_pipe[0] = -1;
    const bool wrote = write_all(key_pipe[1], public_key, public_key_length)
        && write_all(signature_pipe[1], signature, signature_length)
        && write_all(input_pipe[1], payload, payload_length);
    (void)close(key_pipe[1]);
    key_pipe[1] = -1;
    (void)close(signature_pipe[1]);
    signature_pipe[1] = -1;
    (void)close(input_pipe[1]);
    input_pipe[1] = -1;
    int status = 0;
    return waitpid(child, &status, 0) == child && wrote
        && WIFEXITED(status) && WEXITSTATUS(status) == 0;

failed:
    for (size_t index = 0U; index < 2U; ++index) {
        if (key_pipe[index] >= 0) (void)close(key_pipe[index]);
        if (signature_pipe[index] >= 0) (void)close(signature_pipe[index]);
        if (input_pipe[index] >= 0) (void)close(input_pipe[index]);
    }
    return false;
}

static bool parse_seal_and_verify(
    struct cursor *cursor,
    const char *payload,
    const char *seal_start,
    const struct evidence_binding *issuer
) {
    char key_id[129];
    char algorithm[32];
    char signed_sha256[65];
    char signature_base64[E1_SIGNATURE_LIMIT * 2U + 1U];
    if (!expect_literal(cursor, ",\"issuerSeal\":{\"keyId\":")
            || !parse_string(cursor, key_id, sizeof(key_id))
            || !expect_literal(cursor, ",\"algorithm\":")
            || !parse_string(cursor, algorithm, sizeof(algorithm))
            || !expect_literal(cursor, ",\"signedPayloadSha256\":")
            || !parse_string(cursor, signed_sha256, sizeof(signed_sha256))
            || !expect_literal(cursor, ",\"signatureBase64\":")
            || !parse_string(cursor, signature_base64,
                sizeof(signature_base64))
            || !expect_literal(cursor, "}}")
            || cursor->at != cursor->end
            || strcmp(key_id, E1_ISSUER_KEY_ID) != 0
            || strcmp(algorithm, "RSA-SHA256") != 0
            || !lower_hex(signed_sha256, 64U)) {
        return false;
    }
    const size_t prefix_length = (size_t)(seal_start - payload);
    unsigned char *unsigned_payload = malloc(prefix_length + 2U);
    if (unsigned_payload == NULL) {
        return false;
    }
    (void)memcpy(unsigned_payload, payload, prefix_length);
    unsigned_payload[prefix_length] = '}';
    unsigned_payload[prefix_length + 1U] = '\0';
    char actual_sha256[65];
    sha256_bytes(unsigned_payload, prefix_length + 1U, actual_sha256);
    unsigned char *signature = NULL;
    size_t signature_length = 0U;
    const bool valid = strcmp(actual_sha256, signed_sha256) == 0
        && base64_decode(signature_base64, &signature, &signature_length)
        && verify_rsa_sha256(
            issuer->payload, issuer->payload_length,
            signature, signature_length,
            unsigned_payload, prefix_length + 1U
        );
    if (signature != NULL) {
        (void)memset(signature, 0, signature_length);
        free(signature);
    }
    (void)memset(unsigned_payload, 0, prefix_length + 2U);
    free(unsigned_payload);
    return valid;
}

static bool parse_utc(const char *value, time_t *result) {
    int year = 0;
    int month = 0;
    int day = 0;
    int hour = 0;
    int minute = 0;
    int second = 0;
    char tail = '\0';
    if (strlen(value) != 20U
            || sscanf(value, "%4d-%2d-%2dT%2d:%2d:%2dZ%c",
                &year, &month, &day, &hour, &minute, &second, &tail) != 6) {
        return false;
    }
    struct tm parts = {
        .tm_sec = second,
        .tm_min = minute,
        .tm_hour = hour,
        .tm_mday = day,
        .tm_mon = month - 1,
        .tm_year = year - 1900,
        .tm_isdst = 0,
    };
    const time_t timestamp = timegm(&parts);
    struct tm verified;
    if (timestamp == (time_t)-1 || gmtime_r(&timestamp, &verified) == NULL
            || verified.tm_year != parts.tm_year
            || verified.tm_mon != parts.tm_mon
            || verified.tm_mday != parts.tm_mday
            || verified.tm_hour != parts.tm_hour
            || verified.tm_min != parts.tm_min
            || verified.tm_sec != parts.tm_sec) {
        return false;
    }
    *result = timestamp;
    return true;
}

static bool validate_authorization(
    const struct evidence_binding *authorization,
    const struct evidence_binding *issuer,
    const struct request_fields *request,
    struct authorization_fields *values
) {
    const char *payload = (const char *)authorization->payload;
    struct cursor cursor = {
        payload,
        payload + authorization->payload_length
    };
    unsigned long long size_one = 0U;
    unsigned long long size_two = 0U;
    if (!expect_literal(&cursor,
            "{\"schemaVersion\":\"BIM_LW2_E1_TWO_IFC_AUTHORIZATION_V2\","
            "\"component\":\"E1_TWO_IFC_REGENERATION\","
            "\"status\":\"PASS\",\"authorized\":true,"
            "\"releaseState\":\"NOT_RELEASED\",\"runId\":")
            || !parse_string(&cursor, values->run_id, sizeof(values->run_id))
            || !expect_literal(&cursor, ",\"gitHead\":")
            || !parse_string(&cursor, values->git_head, sizeof(values->git_head))
            || !expect_literal(&cursor, ",\"e0RunId\":")
            || !parse_string(&cursor, values->e0_run_id,
                sizeof(values->e0_run_id))
            || !expect_literal(&cursor, ",\"e0GitHead\":")
            || !parse_string(&cursor, values->e0_git_head,
                sizeof(values->e0_git_head))
            || !expect_literal(&cursor, ",\"e0ReceiptSha256\":")
            || !parse_string(&cursor, values->e0_sha256,
                sizeof(values->e0_sha256))
            || !expect_literal(&cursor,
                ",\"formalSnapshotConfigPathSha256\":")
            || !parse_string(&cursor, values->formal_config_path_sha256,
                sizeof(values->formal_config_path_sha256))
            || !expect_literal(&cursor,
                ",\"formalSnapshotConfigSha256\":")
            || !parse_string(&cursor, values->formal_config_sha256,
                sizeof(values->formal_config_sha256))
            || !expect_literal(&cursor,
                ",\"formalStateRootPathSha256\":")
            || !parse_string(&cursor,
                values->formal_state_root_path_sha256,
                sizeof(values->formal_state_root_path_sha256))
            || !expect_literal(&cursor, ",\"formalStateRootDevice\":")
            || !parse_unsigned(&cursor, &values->formal_state_root_device)
            || !expect_literal(&cursor, ",\"formalStateRootInode\":")
            || !parse_unsigned(&cursor, &values->formal_state_root_inode)
            || !expect_literal(&cursor, ",\"formalGuardPathSha256\":")
            || !parse_string(&cursor, values->formal_guard_path_sha256,
                sizeof(values->formal_guard_path_sha256))
            || !expect_literal(&cursor, ",\"formalGuardSha256\":")
            || !parse_string(&cursor, values->formal_guard_sha256,
                sizeof(values->formal_guard_sha256))
            || !expect_literal(&cursor, ",\"formalGuardDevice\":")
            || !parse_unsigned(&cursor, &values->formal_guard_device)
            || !expect_literal(&cursor, ",\"formalGuardInode\":")
            || !parse_unsigned(&cursor, &values->formal_guard_inode)
            || !expect_literal(&cursor,
                ",\"formalSnapshotHelperPathSha256\":")
            || !parse_string(&cursor,
                values->formal_snapshot_helper_path_sha256,
                sizeof(values->formal_snapshot_helper_path_sha256))
            || !expect_literal(&cursor,
                ",\"formalSnapshotHelperSha256\":")
            || !parse_string(&cursor, values->formal_snapshot_helper_sha256,
                sizeof(values->formal_snapshot_helper_sha256))
            || !expect_literal(&cursor,
                ",\"formalSnapshotHelperDevice\":")
            || !parse_unsigned(&cursor,
                &values->formal_snapshot_helper_device)
            || !expect_literal(&cursor,
                ",\"formalSnapshotHelperInode\":")
            || !parse_unsigned(&cursor,
                &values->formal_snapshot_helper_inode)
            || !expect_literal(&cursor,
                ",\"canaryExecutorPathSha256\":")
            || !parse_string(&cursor, values->canary_executor_path_sha256,
                sizeof(values->canary_executor_path_sha256))
            || !expect_literal(&cursor, ",\"canaryExecutorSha256\":")
            || !parse_string(&cursor, values->canary_executor_sha256,
                sizeof(values->canary_executor_sha256))
            || !expect_literal(&cursor, ",\"canaryExecutorDevice\":")
            || !parse_unsigned(&cursor, &values->canary_executor_device)
            || !expect_literal(&cursor, ",\"canaryExecutorInode\":")
            || !parse_unsigned(&cursor, &values->canary_executor_inode)
            || !expect_literal(&cursor, ",\"canaryExecutorSize\":")
            || !parse_unsigned(&cursor, &values->canary_executor_size)
            || !expect_literal(&cursor, ",\"canaryExecutorMode\":")
            || !parse_unsigned(&cursor, &values->canary_executor_mode)
            || !expect_literal(&cursor,
                ",\"prebuiltTestRunnerPathSha256\":")
            || !parse_string(&cursor, values->canary_runner_path_sha256,
                sizeof(values->canary_runner_path_sha256))
            || !expect_literal(&cursor, ",\"prebuiltTestRunnerSha256\":")
            || !parse_string(&cursor, values->canary_runner_sha256,
                sizeof(values->canary_runner_sha256))
            || !expect_literal(&cursor, ",\"prebuiltTestRunnerDevice\":")
            || !parse_unsigned(&cursor, &values->canary_runner_device)
            || !expect_literal(&cursor, ",\"prebuiltTestRunnerInode\":")
            || !parse_unsigned(&cursor, &values->canary_runner_inode)
            || !expect_literal(&cursor, ",\"prebuiltTestRunnerSize\":")
            || !parse_unsigned(&cursor, &values->canary_runner_size)
            || !expect_literal(&cursor, ",\"prebuiltTestRunnerMode\":")
            || !parse_unsigned(&cursor, &values->canary_runner_mode)
            || !expect_literal(&cursor,
                ",\"projectId\":505,\"sources\":[{\"fileId\":18497,"
                "\"objectVersionId\":11458,\"checksum\":")
            || !parse_string(&cursor, values->source_one_sha256,
                sizeof(values->source_one_sha256))
            || !expect_literal(&cursor, ",\"sizeBytes\":")
            || !parse_unsigned(&cursor, &size_one)
            || !expect_literal(&cursor,
                "},{\"fileId\":18498,\"objectVersionId\":11459,"
                "\"checksum\":")
            || !parse_string(&cursor, values->source_two_sha256,
                sizeof(values->source_two_sha256))
            || !expect_literal(&cursor, ",\"sizeBytes\":")
            || !parse_unsigned(&cursor, &size_two)
            || !expect_literal(&cursor, "}],\"issuedAt\":")
            || !parse_string(&cursor, values->issued_at,
                sizeof(values->issued_at))
            || !expect_literal(&cursor, ",\"expiresAt\":")
            || !parse_string(&cursor, values->expires_at,
                sizeof(values->expires_at))
            || !expect_literal(&cursor, ",\"authorizationNonce\":")
            || !parse_string(&cursor, values->nonce, sizeof(values->nonce))
            || !expect_literal(&cursor, ",\"signedIamReceiptSha256\":")
            || !parse_string(&cursor, values->iam_sha256,
                sizeof(values->iam_sha256))
            || !expect_literal(&cursor, ",\"stsPrincipalSha256\":")
            || !parse_string(&cursor, values->principal_sha256,
                sizeof(values->principal_sha256))
            || !expect_literal(&cursor, ",\"bucketScopeSha256\":")
            || !parse_string(&cursor, values->bucket_scope_sha256,
                sizeof(values->bucket_scope_sha256))
            || !expect_literal(&cursor,
                ",\"allowedActions\":[\"s3:GetObject\",\"s3:ListBucket\"],"
                "\"deniedActions\":[\"s3:PutObject\",\"s3:DeleteObject\","
                "\"s3:Admin\"]")) {
        return false;
    }
    const char *seal_start = cursor.at;
    time_t issued = 0;
    time_t expires = 0;
    const time_t now = time(NULL);
    const bool valid = parse_seal_and_verify(
            &cursor, payload, seal_start, issuer)
        && strcmp(values->run_id, request->run_id) == 0
        && strcmp(values->git_head, request->git_head) == 0
        && strcmp(values->e0_sha256, request->e0_sha256) == 0
        && strcmp(values->iam_sha256, request->iam_sha256) == 0
        && strcmp(values->formal_config_path_sha256,
            request->formal_config_path_sha256) == 0
        && strcmp(values->formal_config_sha256,
            request->formal_config_sha256) == 0
        && strcmp(values->formal_state_root_path_sha256,
            request->formal_state_root_path_sha256) == 0
        && values->formal_state_root_device
            == request->formal_state_root_device
        && values->formal_state_root_inode
            == request->formal_state_root_inode
        && strcmp(values->formal_guard_path_sha256,
            request->formal_guard_path_sha256) == 0
        && strcmp(values->formal_guard_sha256,
            request->formal_guard_sha256) == 0
        && values->formal_guard_device == request->formal_guard_device
        && values->formal_guard_inode == request->formal_guard_inode
        && strcmp(values->formal_snapshot_helper_path_sha256,
            request->formal_snapshot_helper_path_sha256) == 0
        && strcmp(values->formal_snapshot_helper_sha256,
            request->formal_snapshot_helper_sha256) == 0
        && values->formal_snapshot_helper_device
            == request->formal_snapshot_helper_device
        && values->formal_snapshot_helper_inode
            == request->formal_snapshot_helper_inode
        && strcmp(values->canary_executor_path_sha256,
            request->canary_executor_path_sha256) == 0
        && strcmp(values->canary_executor_sha256,
            request->canary_executor_sha256) == 0
        && values->canary_executor_device == request->canary_executor_device
        && values->canary_executor_inode == request->canary_executor_inode
        && values->canary_executor_size == request->canary_executor_size
        && values->canary_executor_mode == request->canary_executor_mode
        && strcmp(values->canary_runner_path_sha256,
            request->canary_runner_path_sha256) == 0
        && strcmp(values->canary_runner_sha256,
            request->canary_runner_sha256) == 0
        && values->canary_runner_device == request->canary_runner_device
        && values->canary_runner_inode == request->canary_runner_inode
        && values->canary_runner_size == request->canary_runner_size
        && values->canary_runner_mode == request->canary_runner_mode
        && safe_run_id(values->run_id)
        && safe_run_id(values->e0_run_id)
        && (lower_hex(values->git_head, 40U)
            || lower_hex(values->git_head, 64U))
        && (lower_hex(values->e0_git_head, 40U)
            || lower_hex(values->e0_git_head, 64U))
        && lower_hex(values->e0_sha256, 64U)
        && lower_hex(values->iam_sha256, 64U)
        && lower_hex(values->formal_config_path_sha256, 64U)
        && lower_hex(values->formal_config_sha256, 64U)
        && lower_hex(values->formal_state_root_path_sha256, 64U)
        && values->formal_state_root_device > 0U
        && values->formal_state_root_inode > 0U
        && lower_hex(values->formal_guard_path_sha256, 64U)
        && lower_hex(values->formal_guard_sha256, 64U)
        && values->formal_guard_device > 0U
        && values->formal_guard_inode > 0U
        && lower_hex(values->formal_snapshot_helper_path_sha256, 64U)
        && lower_hex(values->formal_snapshot_helper_sha256, 64U)
        && values->formal_snapshot_helper_device > 0U
        && values->formal_snapshot_helper_inode > 0U
        && lower_hex(values->canary_executor_path_sha256, 64U)
        && lower_hex(values->canary_executor_sha256, 64U)
        && values->canary_executor_device > 0U
        && values->canary_executor_inode > 0U
        && values->canary_executor_size > 0U
        && values->canary_executor_mode == 0555U
        && lower_hex(values->canary_runner_path_sha256, 64U)
        && lower_hex(values->canary_runner_sha256, 64U)
        && values->canary_runner_device > 0U
        && values->canary_runner_inode > 0U
        && values->canary_runner_size > 0U
        && values->canary_runner_mode == 0555U
        && lower_hex(values->nonce, 64U)
        && lower_hex(values->principal_sha256, 64U)
        && lower_hex(values->bucket_scope_sha256, 64U)
        && lower_hex(values->source_one_sha256, 64U)
        && lower_hex(values->source_two_sha256, 64U)
        && size_one > 0U && size_two > 0U
        && parse_utc(values->issued_at, &issued)
        && parse_utc(values->expires_at, &expires)
        && issued <= now && expires >= now
        && expires > issued && expires - issued <= 900;
    values->source_one_size = size_one;
    values->source_two_size = size_two;
    return valid;
}

static bool validate_iam(
    const struct evidence_binding *iam,
    const struct evidence_binding *issuer,
    const struct authorization_fields *authorization
) {
    const char *payload = (const char *)iam->payload;
    struct cursor cursor = {payload, payload + iam->payload_length};
    char run_id[32];
    char principal_sha256[65];
    char bucket_scope_sha256[65];
    char expires_at[32];
    if (!expect_literal(&cursor,
            "{\"schemaVersion\":\"BIM_LW2_FORMAL_IAM_ATTESTATION_V1\","
            "\"status\":\"PASS\",\"runId\":")
            || !parse_string(&cursor, run_id, sizeof(run_id))
            || !expect_literal(&cursor, ",\"principalSha256\":")
            || !parse_string(&cursor, principal_sha256,
                sizeof(principal_sha256))
            || !expect_literal(&cursor, ",\"bucketScopeSha256\":")
            || !parse_string(&cursor, bucket_scope_sha256,
                sizeof(bucket_scope_sha256))
            || !expect_literal(&cursor, ",\"expiresAt\":")
            || !parse_string(&cursor, expires_at, sizeof(expires_at))
            || !expect_literal(&cursor,
                ",\"signatureVerified\":true,"
                "\"credentialClaimSource\":\"MAIN_AGENT_SIGNED_ISSUER_RECEIPT\","
                "\"privilegeCoverage\":\"ISSUER_ATTESTED_READ_ONLY\","
                "\"allowedActions\":[\"s3:GetObject\",\"s3:ListBucket\"],"
                "\"writeAllowed\":false,\"deleteAllowed\":false,"
                "\"adminAllowed\":false")) {
        return false;
    }
    const char *seal_start = cursor.at;
    time_t iam_expiry = 0;
    time_t authorization_expiry = 0;
    return parse_seal_and_verify(&cursor, payload, seal_start, issuer)
        && strcmp(run_id, authorization->run_id) == 0
        && strcmp(principal_sha256, authorization->principal_sha256) == 0
        && strcmp(bucket_scope_sha256,
            authorization->bucket_scope_sha256) == 0
        && strcmp(expires_at, authorization->expires_at) == 0
        && lower_hex(principal_sha256, 64U)
        && lower_hex(bucket_scope_sha256, 64U)
        && parse_utc(expires_at, &iam_expiry)
        && parse_utc(authorization->expires_at, &authorization_expiry)
        && iam_expiry >= authorization_expiry
        && iam_expiry >= time(NULL);
}

static bool parse_hash_string(struct cursor *cursor, char output[65]) {
    return parse_string(cursor, output, 65U) && lower_hex(output, 64U);
}

static bool parse_nonempty_string(struct cursor *cursor) {
    char value[PATH_MAX];
    return parse_string(cursor, value, sizeof(value));
}

static bool validate_e0_receipt(
    const struct evidence_binding *e0,
    const struct authorization_fields *authorization
) {
    const char *payload = (const char *)e0->payload;
    struct cursor cursor = {payload, payload + e0->payload_length};
    char git_head[65];
    char run_id[32];
    char script_sha256[65];
    char issuer_identity[65];
    char issuer_path[PATH_MAX];
    char issuer_sha256[65];
    char hash[65];
    unsigned long long pass_count = 0U;
    unsigned long long test_count = 0U;
    if (!expect_literal(&cursor,
            "{\"cleanup\":\"PASS\",\"component\":\"E0_V82_V83_MYSQL\","
            "\"dockerDaemonId\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, ",\"dockerDaemonSessionSha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"dockerSocketIdentitySha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor,
                ",\"eligible\":false,\"failCount\":0,"
                "\"finalSummary\":false,\"formalEnvironmentConnected\":false,"
                "\"gitHead\":")
            || !parse_string(&cursor, git_head, sizeof(git_head))
            || !expect_literal(&cursor, ",\"mavenExitCode\":\"0\","
                "\"mavenImage\":{\"id\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, ",\"repoDigest\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, "},\"mysqlImage\":{\"id\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, ",\"repoDigest\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, "},\"passCount\":")
            || !parse_unsigned(&cursor, &pass_count)
            || !expect_literal(&cursor,
                ",\"phase\":\"combined\",\"releaseState\":\"NOT_RELEASED\","
                "\"runId\":")
            || !parse_string(&cursor, run_id, sizeof(run_id))
            || !expect_literal(&cursor,
                ",\"schemaVersion\":"
                "\"BIM_LW2_V82_V83_MYSQL_COMPONENT_RECEIPT_V1\","
                "\"scriptSha256\":")
            || !parse_hash_string(&cursor, script_sha256)
            || !expect_literal(&cursor,
                ",\"stageEligible\":false,\"status\":\"COMPONENT_PASS\","
                "\"testOnly\":false,\"tests\":{\"contract\":")
            || !parse_unsigned(&cursor, &test_count) || test_count == 0U
            || !expect_literal(&cursor, ",\"legacyDirectoryV82\":")
            || !parse_unsigned(&cursor, &test_count) || test_count == 0U
            || !expect_literal(&cursor, ",\"migration\":")
            || !parse_unsigned(&cursor, &test_count) || test_count == 0U
            || !expect_literal(&cursor, ",\"workerIsolation\":")
            || !parse_unsigned(&cursor, &test_count) || test_count == 0U
            || !expect_literal(&cursor,
                "},\"trust\":{\"issuerKeyIdentitySha256\":")
            || !parse_hash_string(&cursor, issuer_identity)
            || !expect_literal(&cursor, ",\"issuerKeyPath\":")
            || !parse_string(&cursor, issuer_path, sizeof(issuer_path))
            || !expect_literal(&cursor, ",\"issuerKeySha256\":")
            || !parse_hash_string(&cursor, issuer_sha256)
            || !expect_literal(&cursor,
                "},\"wrapperReceipts\":{\"authorization\":{"
                "\"consumptionHelperIdentitySha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"consumptionHelperPath\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, ",\"consumptionHelperSha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor,
                ",\"consumptionLedgerIdentitySha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor,
                ",\"consumptionMarkerIdentitySha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"consumptionReceiptSha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"expiresAt\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, ",\"issuedAt\":")
            || !parse_nonempty_string(&cursor)
            || !expect_literal(&cursor, ",\"nonceSha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"sha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, "},\"iam\":{\"sha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor,
                "},\"nativeLaunch\":{\"componentScriptIdentitySha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"launcherIdentitySha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"receiptIdentitySha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, ",\"receiptSha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, "},\"toolchain\":{\"sha256\":")
            || !parse_hash_string(&cursor, hash)
            || !expect_literal(&cursor, "}}}")
            || cursor.at != cursor.end) {
        return false;
    }
    return pass_count > 0U
        && strcmp(run_id, authorization->e0_run_id) == 0
        && strcmp(git_head, authorization->e0_git_head) == 0
        && (lower_hex(git_head, 40U) || lower_hex(git_head, 64U))
        && strcmp(issuer_path, E1_ISSUER_KEY_PATH) == 0
        && strcmp(issuer_sha256, E1_ISSUER_KEY_SHA256) == 0
        && lower_hex(issuer_identity, 64U)
        && lower_hex(script_sha256, 64U);
}

static int open_ledger_root(const char *path, bool test_mode) {
    if (path == NULL || path[0] != '/') {
        return -1;
    }
    char canonical[PATH_MAX];
    if (realpath(path, canonical) == NULL || strcmp(path, canonical) != 0) {
        return -1;
    }
    const int descriptor = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW);
    struct stat info;
    const uid_t expected_owner = test_mode ? getuid() : 0;
    const int stat_result = descriptor < 0 ? -1 : fstat(descriptor, &info);
    const bool path_acl = has_extended_acl_path(path);
    const bool descriptor_acl = descriptor < 0
        || has_extended_acl_fd(descriptor);
    if (descriptor < 0 || stat_result != 0
            || !S_ISDIR(info.st_mode) || info.st_uid != expected_owner
            || (info.st_mode & 07777U) != 0700
            || path_acl || descriptor_acl) {
        if (descriptor >= 0) {
            (void)close(descriptor);
        }
        return -1;
    }
    return descriptor;
}

static void nonce_key(const char *nonce, char output[65]) {
    struct sha256_context context;
    sha256_init(&context);
    sha256_update(
        &context,
        E1_AUTHORIZATION_NONCE_DOMAIN,
        sizeof(E1_AUTHORIZATION_NONCE_DOMAIN)
    );
    sha256_update(&context, nonce, strlen(nonce));
    sha256_final(&context, output);
}

static int consume(const char *root, bool test_mode) {
    if ((!test_mode && (geteuid() != 0 || getuid() == 0))
            || (test_mode && getuid() != geteuid())) {
        refuse("NOT_PROVISIONED", "invalid helper privilege mode", 2);
    }
    if (!lower_hex(E1_ISSUER_KEY_SHA256, 64U)
            || !safe_token(E1_ISSUER_KEY_ID, 8U, 128U)
            || E1_ISSUER_KEY_PATH[0] != '/') {
        refuse("NOT_PROVISIONED", "issuer trust anchor is unconfigured", 2);
    }
    const int root_fd = open_ledger_root(root, test_mode);
    if (root_fd < 0) {
        refuse("NOT_PROVISIONED", "consumption ledger is unavailable", 2);
    }
    unsigned char *request_payload = NULL;
    size_t request_length = 0U;
    request_payload = read_bounded_fd(
        STDIN_FILENO, E1_REQUEST_LIMIT, &request_length, false
    );
    if (request_payload == NULL || request_length == 0U) {
        free(request_payload);
        (void)close(root_fd);
        refuse("REQUEST_REJECTED", "request is unavailable", 3);
    }
    while (request_length > 0U
            && (request_payload[request_length - 1U] == '\n'
                || request_payload[request_length - 1U] == '\r')) {
        request_payload[--request_length] = '\0';
    }
    struct request_fields request;
    if (strchr((const char *)request_payload, '\n') != NULL
            || strchr((const char *)request_payload, '\r') != NULL
            || !parse_request((const char *)request_payload, &request)) {
        free(request_payload);
        (void)close(root_fd);
        refuse("REQUEST_REJECTED", "request is not exact canonical JSON", 3);
    }
    free(request_payload);

    struct evidence_binding issuer = {0};
    struct evidence_binding authorization = {0};
    struct evidence_binding iam = {0};
    struct evidence_binding e0 = {0};
    struct evidence_binding formal_config = {0};
    struct evidence_binding formal_guard = {0};
    struct evidence_binding formal_snapshot_helper = {0};
    struct stat formal_state_root_info;
    struct authorization_fields authorization_values = {0};
    char formal_config_path_sha256[65];
    char formal_state_root_path_sha256[65];
    char formal_guard_path_sha256[65];
    char formal_snapshot_helper_path_sha256[65];
    sha256_bytes(
        request.formal_config,
        strlen(request.formal_config),
        formal_config_path_sha256
    );
    sha256_bytes(
        request.formal_guard,
        strlen(request.formal_guard),
        formal_guard_path_sha256
    );
    sha256_bytes(
        request.formal_state_root,
        strlen(request.formal_state_root),
        formal_state_root_path_sha256
    );
    sha256_bytes(
        request.formal_snapshot_helper,
        strlen(request.formal_snapshot_helper),
        formal_snapshot_helper_path_sha256
    );
    const uid_t evidence_owner = test_mode ? getuid() : 0;
    const bool issuer_bound = bind_evidence_file(
        E1_ISSUER_KEY_PATH, E1_ISSUER_KEY_SHA256, 0400,
        evidence_owner, &issuer
    );
    const bool authorization_bound = issuer_bound && bind_evidence_file(
        request.authorization_snapshot,
        request.authorization_sha256,
        0400,
        evidence_owner,
        &authorization
    );
    const bool iam_bound = authorization_bound && bind_evidence_file(
        request.iam_snapshot, request.iam_sha256, 0400, evidence_owner, &iam
    );
    const bool e0_bound = iam_bound && bind_evidence_file(
        request.e0_snapshot, request.e0_sha256, 0400, evidence_owner, &e0
    );
    const bool formal_config_bound = e0_bound
        && strcmp(formal_config_path_sha256,
            request.formal_config_path_sha256) == 0
        && bind_evidence_file(
            request.formal_config,
            request.formal_config_sha256,
            0600,
            getuid(),
            &formal_config
        );
    const bool formal_state_root_bound = formal_config_bound
        && strcmp(formal_state_root_path_sha256,
            request.formal_state_root_path_sha256) == 0
        && bind_private_directory(
            request.formal_state_root,
            request.formal_state_root_device,
            request.formal_state_root_inode,
            getuid(),
            request.run_id,
            test_mode,
            &formal_state_root_info
        );
    const bool formal_guard_bound = formal_state_root_bound
        && exact_formal_guard_layout(
            request.formal_guard, request.formal_snapshot_helper)
        && strcmp(formal_guard_path_sha256,
            request.formal_guard_path_sha256) == 0
        && bind_evidence_file(
            request.formal_guard,
            request.formal_guard_sha256,
            0755,
            getuid(),
            &formal_guard
        )
        && (unsigned long long)formal_guard.info.st_dev
            == request.formal_guard_device
        && (unsigned long long)formal_guard.info.st_ino
            == request.formal_guard_inode;
    const bool formal_snapshot_helper_bound = formal_guard_bound
        && strcmp(formal_snapshot_helper_path_sha256,
            request.formal_snapshot_helper_path_sha256) == 0
        && bind_evidence_file(
            request.formal_snapshot_helper,
            request.formal_snapshot_helper_sha256,
            0644,
            getuid(),
            &formal_snapshot_helper
        )
        && (unsigned long long)formal_snapshot_helper.info.st_dev
            == request.formal_snapshot_helper_device
        && (unsigned long long)formal_snapshot_helper.info.st_ino
            == request.formal_snapshot_helper_inode;
    const bool bound = issuer_bound && authorization_bound && iam_bound
        && e0_bound && formal_config_bound && formal_state_root_bound
        && formal_guard_bound && formal_snapshot_helper_bound;
    const bool authorization_valid = bound && validate_authorization(
        &authorization, &issuer, &request, &authorization_values
    );
    const bool iam_valid = authorization_valid
        && validate_iam(&iam, &issuer, &authorization_values);
    const bool e0_valid = iam_valid
        && validate_e0_receipt(&e0, &authorization_values);
    const bool authorized = bound && authorization_valid && iam_valid && e0_valid;
    if (!authorized) {
        release_binding(&formal_snapshot_helper);
        release_binding(&formal_guard);
        release_binding(&formal_config);
        release_binding(&e0);
        release_binding(&iam);
        release_binding(&authorization);
        release_binding(&issuer);
        (void)close(root_fd);
        refuse("AUTHORIZATION_REJECTED",
            "signed authorization or prerequisite evidence is invalid", 3);
    }

    char nonce_sha256[65];
    nonce_key(authorization_values.nonce, nonce_sha256);
    char marker_name[96];
    char ledger_name[112];
    const int marker_length = snprintf(
        marker_name, sizeof(marker_name), "%s.consumed", nonce_sha256
    );
    const int ledger_length = snprintf(
        ledger_name, sizeof(ledger_name), "%s.ledger.json", nonce_sha256
    );
    if (marker_length <= 0 || (size_t)marker_length >= sizeof(marker_name)
            || ledger_length <= 0
            || (size_t)ledger_length >= sizeof(ledger_name)) {
        release_binding(&formal_snapshot_helper);
        release_binding(&formal_guard);
        release_binding(&formal_config);
        release_binding(&e0);
        release_binding(&iam);
        release_binding(&authorization);
        release_binding(&issuer);
        (void)close(root_fd);
        refuse("CONSUMPTION_FAILED", "global marker identity is invalid", 5);
    }
    const int marker_fd = openat(
        root_fd, marker_name,
        O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0400
    );
    if (marker_fd < 0) {
        const int saved_errno = errno;
        release_binding(&formal_snapshot_helper);
        release_binding(&formal_guard);
        release_binding(&formal_config);
        release_binding(&e0);
        release_binding(&iam);
        release_binding(&authorization);
        release_binding(&issuer);
        (void)close(root_fd);
        if (saved_errno == EEXIST) {
            refuse("REPLAY_REJECTED", "authorization nonce already consumed", 4);
        }
        refuse("CONSUMPTION_FAILED", "marker creation failed closed", 5);
    }
    char marker_payload[5120];
    const int marker_payload_length = snprintf(
        marker_payload, sizeof(marker_payload),
        "{\"schemaVersion\":\"BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_MARKER_V1\","
        "\"status\":\"CONSUMED\",\"authorizationNonceSha256\":\"%s\","
        "\"authorizationSha256\":\"%s\","
        "\"signedIamReceiptSha256\":\"%s\","
        "\"e0ReceiptSha256\":\"%s\","
        "\"formalSnapshotConfigPathSha256\":\"%s\","
        "\"formalSnapshotConfigSha256\":\"%s\","
        "\"formalStateRootPathSha256\":\"%s\","
        "\"formalStateRootDevice\":%llu,"
        "\"formalStateRootInode\":%llu,"
        "\"formalGuardPathSha256\":\"%s\","
        "\"formalGuardSha256\":\"%s\","
        "\"formalGuardDevice\":%llu,\"formalGuardInode\":%llu,"
        "\"formalSnapshotHelperPathSha256\":\"%s\","
        "\"formalSnapshotHelperSha256\":\"%s\","
        "\"formalSnapshotHelperDevice\":%llu,"
        "\"formalSnapshotHelperInode\":%llu,"
        "\"canaryExecutorPathSha256\":\"%s\","
        "\"canaryExecutorSha256\":\"%s\","
        "\"canaryExecutorDevice\":%llu,\"canaryExecutorInode\":%llu,"
        "\"canaryExecutorSize\":%llu,\"canaryExecutorMode\":%llu,"
        "\"prebuiltTestRunnerPathSha256\":\"%s\","
        "\"prebuiltTestRunnerSha256\":\"%s\","
        "\"prebuiltTestRunnerDevice\":%llu,"
        "\"prebuiltTestRunnerInode\":%llu,"
        "\"prebuiltTestRunnerSize\":%llu,"
        "\"prebuiltTestRunnerMode\":%llu,\"runId\":\"%s\","
        "\"gitHead\":\"%s\",\"expiresAt\":\"%s\"}",
        nonce_sha256, authorization.sha256, iam.sha256, e0.sha256,
        formal_config_path_sha256, formal_config.sha256,
        formal_state_root_path_sha256,
        (unsigned long long)formal_state_root_info.st_dev,
        (unsigned long long)formal_state_root_info.st_ino,
        formal_guard_path_sha256, formal_guard.sha256,
        (unsigned long long)formal_guard.info.st_dev,
        (unsigned long long)formal_guard.info.st_ino,
        formal_snapshot_helper_path_sha256, formal_snapshot_helper.sha256,
        (unsigned long long)formal_snapshot_helper.info.st_dev,
        (unsigned long long)formal_snapshot_helper.info.st_ino,
        authorization_values.canary_executor_path_sha256,
        authorization_values.canary_executor_sha256,
        authorization_values.canary_executor_device,
        authorization_values.canary_executor_inode,
        authorization_values.canary_executor_size,
        authorization_values.canary_executor_mode,
        authorization_values.canary_runner_path_sha256,
        authorization_values.canary_runner_sha256,
        authorization_values.canary_runner_device,
        authorization_values.canary_runner_inode,
        authorization_values.canary_runner_size,
        authorization_values.canary_runner_mode,
        authorization_values.run_id, authorization_values.git_head,
        authorization_values.expires_at
    );
    struct stat marker_info;
    struct stat marker_entry;
    bool durable = marker_payload_length > 0
        && (size_t)marker_payload_length < sizeof(marker_payload)
        && write_all(marker_fd, marker_payload, (size_t)marker_payload_length)
        && fchmod(marker_fd, 0400) == 0
        && fsync(marker_fd) == 0
        && fstat(marker_fd, &marker_info) == 0
        && S_ISREG(marker_info.st_mode)
        && marker_info.st_uid == (test_mode ? getuid() : 0)
        && marker_info.st_nlink == 1U
        && (marker_info.st_mode & 07777U) == 0400
        && !has_extended_acl_fd(marker_fd)
        && fstatat(root_fd, marker_name, &marker_entry,
            AT_SYMLINK_NOFOLLOW) == 0
        && same_snapshot(&marker_info, &marker_entry);
    char marker_identity_sha256[65];
    identity_sha256(&marker_info, marker_identity_sha256);
    durable = durable && lower_hex(marker_identity_sha256, 64U);
    (void)close(marker_fd);

    struct stat ledger_root_info;
    char ledger_identity_sha256[65];
    if (fstat(root_fd, &ledger_root_info) == 0) {
        identity_sha256(&ledger_root_info, ledger_identity_sha256);
    } else {
        ledger_identity_sha256[0] = '\0';
    }
    char receipt[8192];
    const int receipt_length = snprintf(
        receipt, sizeof(receipt),
        "{\"schemaVersion\":"
        "\"BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_RECEIPT_V3\","
        "\"status\":\"CONSUMED\",\"purpose\":"
        "\"E1_TWO_IFC_REGENERATION\",\"runId\":\"%s\","
        "\"gitHead\":\"%s\",\"authorizationNonceSha256\":\"%s\","
        "\"authorizationSha256\":\"%s\","
        "\"signedIamReceiptSha256\":\"%s\","
        "\"e0ReceiptSha256\":\"%s\","
        "\"formalSnapshotConfigPathSha256\":\"%s\","
        "\"formalSnapshotConfigSha256\":\"%s\","
        "\"formalStateRootPathSha256\":\"%s\","
        "\"formalStateRootDevice\":%llu,"
        "\"formalStateRootInode\":%llu,"
        "\"formalGuardPathSha256\":\"%s\","
        "\"formalGuardSha256\":\"%s\","
        "\"formalGuardDevice\":%llu,\"formalGuardInode\":%llu,"
        "\"formalSnapshotHelperPathSha256\":\"%s\","
        "\"formalSnapshotHelperSha256\":\"%s\","
        "\"formalSnapshotHelperDevice\":%llu,"
        "\"formalSnapshotHelperInode\":%llu,"
        "\"canaryExecutorPathSha256\":\"%s\","
        "\"canaryExecutorSha256\":\"%s\","
        "\"canaryExecutorDevice\":%llu,\"canaryExecutorInode\":%llu,"
        "\"canaryExecutorSize\":%llu,\"canaryExecutorMode\":%llu,"
        "\"prebuiltTestRunnerPathSha256\":\"%s\","
        "\"prebuiltTestRunnerSha256\":\"%s\","
        "\"prebuiltTestRunnerDevice\":%llu,"
        "\"prebuiltTestRunnerInode\":%llu,"
        "\"prebuiltTestRunnerSize\":%llu,"
        "\"prebuiltTestRunnerMode\":%llu,\"issuerKeyId\":\"%s\","
        "\"issuerKeySha256\":\"%s\","
        "\"ledgerIdentitySha256\":\"%s\","
        "\"markerIdentitySha256\":\"%s\",\"expiresAt\":\"%s\"}",
        authorization_values.run_id, authorization_values.git_head,
        nonce_sha256, authorization.sha256, iam.sha256, e0.sha256,
        formal_config_path_sha256, formal_config.sha256,
        formal_state_root_path_sha256,
        (unsigned long long)formal_state_root_info.st_dev,
        (unsigned long long)formal_state_root_info.st_ino,
        formal_guard_path_sha256, formal_guard.sha256,
        (unsigned long long)formal_guard.info.st_dev,
        (unsigned long long)formal_guard.info.st_ino,
        formal_snapshot_helper_path_sha256, formal_snapshot_helper.sha256,
        (unsigned long long)formal_snapshot_helper.info.st_dev,
        (unsigned long long)formal_snapshot_helper.info.st_ino,
        authorization_values.canary_executor_path_sha256,
        authorization_values.canary_executor_sha256,
        authorization_values.canary_executor_device,
        authorization_values.canary_executor_inode,
        authorization_values.canary_executor_size,
        authorization_values.canary_executor_mode,
        authorization_values.canary_runner_path_sha256,
        authorization_values.canary_runner_sha256,
        authorization_values.canary_runner_device,
        authorization_values.canary_runner_inode,
        authorization_values.canary_runner_size,
        authorization_values.canary_runner_mode,
        E1_ISSUER_KEY_ID, issuer.sha256, ledger_identity_sha256,
        marker_identity_sha256, authorization_values.expires_at
    );
    const int ledger_fd = durable ? openat(
        root_fd, ledger_name,
        O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0400
    ) : -1;
    durable = durable && receipt_length > 0
        && (size_t)receipt_length < sizeof(receipt)
        && lower_hex(ledger_identity_sha256, 64U)
        && ledger_fd >= 0
        && write_all(ledger_fd, receipt, (size_t)receipt_length)
        && write_all(ledger_fd, "\n", 1U)
        && fchmod(ledger_fd, 0400) == 0
        && fsync(ledger_fd) == 0
        && fsync(root_fd) == 0;
    if (ledger_fd >= 0) {
        (void)close(ledger_fd);
    }
    release_binding(&formal_snapshot_helper);
    release_binding(&formal_guard);
    release_binding(&formal_config);
    release_binding(&e0);
    release_binding(&iam);
    release_binding(&authorization);
    release_binding(&issuer);
    (void)close(root_fd);
    if (!durable) {
        refuse("CONSUMPTION_FAILED", "marker or ledger fsync failed closed", 5);
    }
    if (!write_all(STDOUT_FILENO, receipt, (size_t)receipt_length)
            || write(STDOUT_FILENO, "\n", 1U) != 1) {
        refuse("CONSUMPTION_FAILED", "receipt output failed", 5);
    }
    return 0;
}

int main(int argc, char *const argv[]) {
    (void)signal(SIGPIPE, SIG_IGN);
    if (argc == 2 && strcmp(argv[1], "--consume-v1") == 0) {
        return consume(E1_DEFAULT_LEDGER_ROOT, false);
    }
    if (argc == 4 && strcmp(argv[1], "--consume-v1") == 0
            && strcmp(argv[2], "--self-test-root") == 0) {
        return consume(argv[3], true);
    }
    refuse("NOT_PROVISIONED", "expected fixed consume mode", 2);
    return 2;
}
