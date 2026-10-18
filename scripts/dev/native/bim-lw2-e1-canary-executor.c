#define _DARWIN_C_SOURCE 1
#define _POSIX_C_SOURCE 200809L

#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>

#if defined(__APPLE__)
#include <sys/acl.h>
#include <mach-o/dyld.h>
#endif
#if defined(__linux__)
#include <sys/prctl.h>
#include <sys/xattr.h>
#endif

#include <errno.h>
#include <dirent.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdbool.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#ifndef O_NOFOLLOW
#error "BIM-LW2 E1 canary executor requires O_NOFOLLOW"
#endif
#ifndef O_DIRECTORY
#error "BIM-LW2 E1 canary executor requires O_DIRECTORY"
#endif
#ifndef AT_SYMLINK_NOFOLLOW
#error "BIM-LW2 E1 canary executor requires AT_SYMLINK_NOFOLLOW"
#endif
#ifndef F_DUPFD_CLOEXEC
#error "BIM-LW2 E1 canary executor requires F_DUPFD_CLOEXEC"
#endif

#define E1_LAUNCH_RECEIPT_FD 7
#define E1_CANARY_CAPABILITY_FD 10
#define E1_CANARY_SCRIPT_FD 12
#define E1_RUN_ROOT_FD 14
#define E1_MAX_RECEIPT (64U * 1024U)
#define E1_BASH_PATH "/bin/bash"
#if defined(__APPLE__)
#define E1_TMP_ROOT "/private/tmp"
#else
#define E1_TMP_ROOT "/tmp"
#endif

#define SOURCE_18497_SHA256 \
    "77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1"
#define SOURCE_18498_SHA256 \
    "c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9"
#define SOURCE_18497_SIZE 34639036ULL
#define SOURCE_18498_SIZE 35589609ULL
#define E1_ARTIFACT_COUNT 9U

struct sha256_context {
    uint32_t state[8];
    uint64_t bits;
    unsigned char block[64];
    size_t used;
};

struct file_identity {
    char path[PATH_MAX];
    char path_sha256[65];
    char sha256[65];
    struct stat info;
};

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

struct options {
    const char *native_launcher;
    const char *rootless_runtime;
    const char *prebuilt_runner;
    const char *run_id;
    const char *git_head;
    const char *mysql_image;
    const char *minio_image;
    const char *ifc_image;
    const char *ifc_build;
    const char *fragments_image;
    const char *source_18497;
    const char *source_18498;
};

static volatile sig_atomic_t active_child = -1;
static volatile sig_atomic_t termination_signal = 0;

static void secure_clear(void *memory, size_t length) {
    volatile unsigned char *cursor = memory;
    while (length-- > 0U) {
        *cursor++ = 0U;
    }
}

static void reject(const char *reason) {
    (void)reason;
    (void)fprintf(
        stderr,
        "BIM-LW2 E1 canary executor rejected worker=OFF release=NOT_RELEASED\n"
    );
    exit(1);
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
    if (result == 0) return 1;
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

static uint32_t rotate_right(uint32_t value, unsigned count) {
    return (value >> count) | (value << (32U - count));
}

static void sha256_transform(
    struct sha256_context *context,
    const unsigned char block[64]
) {
    static const uint32_t constants[64] = {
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
        0x90befffaU, 0xa4506cebU, 0xbef9a3f7U, 0xc67178f2U,
    };
    uint32_t words[64];
    for (size_t index = 0U; index < 16U; ++index) {
        words[index] = ((uint32_t)block[index * 4U] << 24U)
            | ((uint32_t)block[index * 4U + 1U] << 16U)
            | ((uint32_t)block[index * 4U + 2U] << 8U)
            | (uint32_t)block[index * 4U + 3U];
    }
    for (size_t index = 16U; index < 64U; ++index) {
        const uint32_t left = words[index - 15U];
        const uint32_t right = words[index - 2U];
        const uint32_t small0 = rotate_right(left, 7U)
            ^ rotate_right(left, 18U) ^ (left >> 3U);
        const uint32_t small1 = rotate_right(right, 17U)
            ^ rotate_right(right, 19U) ^ (right >> 10U);
        words[index] = words[index - 16U] + small0
            + words[index - 7U] + small1;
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
        const uint32_t big1 = rotate_right(e, 6U)
            ^ rotate_right(e, 11U) ^ rotate_right(e, 25U);
        const uint32_t choose = (e & f) ^ ((~e) & g);
        const uint32_t temporary1 = h + big1 + choose
            + constants[index] + words[index];
        const uint32_t big0 = rotate_right(a, 2U)
            ^ rotate_right(a, 13U) ^ rotate_right(a, 22U);
        const uint32_t majority = (a & b) ^ (a & c) ^ (b & c);
        const uint32_t temporary2 = big0 + majority;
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
        0x510e527fU, 0x9b05688cU, 0x1f83d9abU, 0x5be0cd19U,
    };
    (void)memcpy(context->state, initial, sizeof(initial));
    context->bits = 0U;
    context->used = 0U;
}

static void sha256_update(
    struct sha256_context *context,
    const unsigned char *input,
    size_t length
) {
    context->bits += (uint64_t)length * 8U;
    while (length > 0U) {
        const size_t available = 64U - context->used;
        const size_t amount = length < available ? length : available;
        (void)memcpy(context->block + context->used, input, amount);
        context->used += amount;
        input += amount;
        length -= amount;
        if (context->used == 64U) {
            sha256_transform(context, context->block);
            context->used = 0U;
        }
    }
}

static void sha256_final(
    struct sha256_context *context,
    unsigned char digest[32]
) {
    context->block[context->used++] = 0x80U;
    if (context->used > 56U) {
        while (context->used < 64U) context->block[context->used++] = 0U;
        sha256_transform(context, context->block);
        context->used = 0U;
    }
    while (context->used < 56U) context->block[context->used++] = 0U;
    for (size_t index = 0U; index < 8U; ++index) {
        context->block[63U - index] =
            (unsigned char)(context->bits >> (index * 8U));
    }
    sha256_transform(context, context->block);
    for (size_t index = 0U; index < 8U; ++index) {
        digest[index * 4U] = (unsigned char)(context->state[index] >> 24U);
        digest[index * 4U + 1U] =
            (unsigned char)(context->state[index] >> 16U);
        digest[index * 4U + 2U] =
            (unsigned char)(context->state[index] >> 8U);
        digest[index * 4U + 3U] = (unsigned char)context->state[index];
    }
    secure_clear(context, sizeof(*context));
}

static void hex_digest(const unsigned char digest[32], char output[65]) {
    static const char alphabet[] = "0123456789abcdef";
    for (size_t index = 0U; index < 32U; ++index) {
        output[index * 2U] = alphabet[digest[index] >> 4U];
        output[index * 2U + 1U] = alphabet[digest[index] & 0x0fU];
    }
    output[64] = '\0';
}

static void sha256_bytes(const void *payload, size_t length, char output[65]) {
    struct sha256_context context;
    unsigned char digest[32];
    sha256_init(&context);
    sha256_update(&context, payload, length);
    sha256_final(&context, digest);
    hex_digest(digest, output);
    secure_clear(digest, sizeof(digest));
}

static bool sha256_fd(int descriptor, char output[65]) {
    struct sha256_context context;
    unsigned char buffer[65536];
    unsigned char digest[32];
    if (lseek(descriptor, 0, SEEK_SET) < 0) return false;
    sha256_init(&context);
    for (;;) {
        const ssize_t count = read(descriptor, buffer, sizeof(buffer));
        if (count == 0) break;
        if (count < 0) {
            if (errno == EINTR) continue;
            secure_clear(&context, sizeof(context));
            return false;
        }
        sha256_update(&context, buffer, (size_t)count);
    }
    sha256_final(&context, digest);
    hex_digest(digest, output);
    secure_clear(buffer, sizeof(buffer));
    secure_clear(digest, sizeof(digest));
    return lseek(descriptor, 0, SEEK_SET) >= 0;
}

static bool is_lower_hex(const char *value, size_t length) {
    if (value == NULL || strlen(value) != length) return false;
    for (size_t index = 0U; index < length; ++index) {
        if (!((value[index] >= '0' && value[index] <= '9')
                || (value[index] >= 'a' && value[index] <= 'f'))) {
            return false;
        }
    }
    return true;
}

static bool safe_token(const char *value) {
    if (value == NULL) return false;
    const size_t length = strlen(value);
    if (length < 6U || length > 12U) return false;
    for (size_t index = 0U; index < length; ++index) {
        const char current = value[index];
        if (!((current >= 'a' && current <= 'z')
                || (current >= '0' && current <= '9')
                || current == '_' || current == '-')) {
            return false;
        }
    }
    return true;
}

static bool digest_image(const char *value) {
    const char *marker = value == NULL ? NULL : strstr(value, "@sha256:");
    return marker != NULL && marker != value
        && is_lower_hex(marker + strlen("@sha256:"), 64U)
        && strchr(marker + strlen("@sha256:"), '@') == NULL
        && strlen(value) < 480U;
}

static bool build_id(const char *value) {
    if (value == NULL) return false;
    const size_t length = strlen(value);
    if (length == 0U || length > 96U) return false;
    for (size_t index = 0U; index < length; ++index) {
        const char current = value[index];
        if (!((current >= 'A' && current <= 'Z')
                || (current >= 'a' && current <= 'z')
                || (current >= '0' && current <= '9')
                || current == '.' || current == '_' || current == '-')) {
            return false;
        }
    }
    return true;
}

static char *read_bounded(int descriptor, size_t limit, size_t *length) {
    char *payload = calloc(limit + 1U, 1U);
    if (payload == NULL || lseek(descriptor, 0, SEEK_SET) < 0) {
        free(payload);
        return NULL;
    }
    size_t used = 0U;
    while (used <= limit) {
        const ssize_t count = read(descriptor, payload + used, limit + 1U - used);
        if (count == 0) break;
        if (count < 0) {
            if (errno == EINTR) continue;
            free(payload);
            return NULL;
        }
        used += (size_t)count;
        if (used > limit) {
            free(payload);
            return NULL;
        }
    }
    payload[used] = '\0';
    *length = used;
    return payload;
}

static bool occurs_once(const char *payload, const char *fragment) {
    const char *first = strstr(payload, fragment);
    return first != NULL && strstr(first + strlen(fragment), fragment) == NULL;
}

static bool extract_unique_string(
    const char *payload,
    const char *key,
    char *output,
    size_t capacity
) {
    char marker[160];
    const int marker_length = snprintf(marker, sizeof(marker), "\"%s\":\"", key);
    if (marker_length <= 0 || (size_t)marker_length >= sizeof(marker)) return false;
    const char *start = strstr(payload, marker);
    if (start == NULL || strstr(start + marker_length, marker) != NULL) return false;
    start += marker_length;
    const char *end = strchr(start, '"');
    if (end == NULL || end == start || memchr(start, '\\', (size_t)(end - start)) != NULL
            || (size_t)(end - start) >= capacity) return false;
    (void)memcpy(output, start, (size_t)(end - start));
    output[end - start] = '\0';
    return true;
}

static bool resolve_running_executable(char output[PATH_MAX]) {
    char unresolved[PATH_MAX];
#if defined(__APPLE__)
    uint32_t capacity = (uint32_t)sizeof(unresolved);
    if (_NSGetExecutablePath(unresolved, &capacity) != 0) return false;
#else
    const ssize_t count = readlink(
        "/proc/self/exe", unresolved, sizeof(unresolved) - 1U
    );
    if (count <= 0 || (size_t)count >= sizeof(unresolved) - 1U) return false;
    unresolved[count] = '\0';
#endif
    return realpath(unresolved, output) != NULL && output[0] == '/';
}

static bool bind_path(
    const char *path,
    uid_t owner,
    mode_t mode,
    struct file_identity *identity
) {
    char canonical[PATH_MAX];
    if (path == NULL || path[0] != '/' || realpath(path, canonical) == NULL
            || strcmp(path, canonical) != 0 || strlen(path) >= PATH_MAX) {
        return false;
    }
    const int descriptor = open(path, O_RDONLY | O_NOFOLLOW);
    struct stat before;
    struct stat after;
    struct stat current;
    char digest[65];
    if (descriptor < 0 || fstat(descriptor, &before) != 0
            || !S_ISREG(before.st_mode) || before.st_uid != owner
            || (before.st_mode & 07777U) != mode
            || !sha256_fd(descriptor, digest)
            || fstat(descriptor, &after) != 0 || lstat(path, &current) != 0
            || before.st_dev != after.st_dev || before.st_ino != after.st_ino
            || before.st_size != after.st_size || before.st_mtime != after.st_mtime
            || before.st_dev != current.st_dev || before.st_ino != current.st_ino) {
        if (descriptor >= 0) (void)close(descriptor);
        return false;
    }
    (void)close(descriptor);
    (void)memcpy(identity->path, path, strlen(path) + 1U);
    sha256_bytes(path, strlen(path), identity->path_sha256);
    (void)memcpy(identity->sha256, digest, sizeof(digest));
    identity->info = before;
    return true;
}

static bool bind_descriptor(
    int descriptor,
    uid_t owner,
    mode_t mode,
    struct file_identity *identity
) {
    struct stat before;
    struct stat after;
    char digest[65];
    if (fstat(descriptor, &before) != 0 || !S_ISREG(before.st_mode)
            || before.st_uid != owner || (before.st_mode & 07777U) != mode
            || !sha256_fd(descriptor, digest)
            || fstat(descriptor, &after) != 0
            || before.st_dev != after.st_dev || before.st_ino != after.st_ino
            || before.st_size != after.st_size || before.st_mtime != after.st_mtime) {
        return false;
    }
    identity->path[0] = '\0';
    identity->path_sha256[0] = '\0';
    (void)memcpy(identity->sha256, digest, sizeof(digest));
    identity->info = before;
    return true;
}

static bool exact_identity_fragment(
    const char *receipt,
    const char *field,
    const struct file_identity *identity,
    bool include_path
) {
    char fragment[768];
    int count;
    if (include_path) {
        count = snprintf(
            fragment, sizeof(fragment),
            "\"%s\":{\"pathSha256\":\"%s\",\"sha256\":\"%s\","
            "\"device\":%llu,\"inode\":%llu,\"size\":%llu,\"mode\":%u}",
            field, identity->path_sha256, identity->sha256,
            (unsigned long long)identity->info.st_dev,
            (unsigned long long)identity->info.st_ino,
            (unsigned long long)identity->info.st_size,
            (unsigned)(identity->info.st_mode & 07777U)
        );
    } else {
        count = snprintf(
            fragment, sizeof(fragment),
            "\"%s\":{\"sha256\":\"%s\",\"device\":%llu,"
            "\"inode\":%llu,\"size\":%llu,\"mode\":%u}",
            field, identity->sha256,
            (unsigned long long)identity->info.st_dev,
            (unsigned long long)identity->info.st_ino,
            (unsigned long long)identity->info.st_size,
            (unsigned)(identity->info.st_mode & 07777U)
        );
    }
    return count > 0 && (size_t)count < sizeof(fragment)
        && occurs_once(receipt, fragment);
}

static const char *argument(
    int argc,
    char *const argv[],
    int *index,
    const char *name
) {
    if (*index + 1 >= argc || strcmp(argv[*index], name) != 0) {
        reject("invalid fixed argument order");
    }
    const char *value = argv[*index + 1];
    *index += 2;
    return value;
}

static struct options parse_options(int argc, char *const argv[]) {
    if (argc != 36 || strcmp(argv[1], "--consume-purpose-v1") != 0) {
        reject("fixed invocation required");
    }
    int index = 2;
    const char *purpose = argument(argc, argv, &index, "--purpose");
    const char *capability_fd = argument(argc, argv, &index, "--capability-fd");
    const char *launch_fd = argument(argc, argv, &index, "--launch-receipt-fd");
    const char *script_fd = argument(argc, argv, &index, "--canary-script-fd");
    const char *root_fd = argument(argc, argv, &index, "--run-root-fd");
    const struct options options = {
        .native_launcher = argument(argc, argv, &index, "--native-launcher"),
        .rootless_runtime = argument(argc, argv, &index, "--rootless-runtime"),
        .prebuilt_runner = argument(argc, argv, &index, "--prebuilt-test-runner"),
        .run_id = argument(argc, argv, &index, "--run-id"),
        .git_head = argument(argc, argv, &index, "--git-head"),
        .mysql_image = argument(argc, argv, &index, "--mysql-image"),
        .minio_image = argument(argc, argv, &index, "--minio-image"),
        .ifc_image = argument(argc, argv, &index, "--ifcopenshell-image"),
        .ifc_build = argument(argc, argv, &index, "--ifcopenshell-build"),
        .fragments_image = argument(argc, argv, &index, "--fragments-image"),
        .source_18497 = argument(argc, argv, &index, "--source-18497"),
        .source_18498 = argument(argc, argv, &index, "--source-18498"),
    };
    if (index != argc || strcmp(purpose, "RUN_TWO_IFC_CANARY") != 0
            || strcmp(capability_fd, "10") != 0
            || strcmp(launch_fd, "7") != 0
            || strcmp(script_fd, "12") != 0
            || strcmp(root_fd, "14") != 0 || !safe_token(options.run_id)
            || !(is_lower_hex(options.git_head, 40U)
                || is_lower_hex(options.git_head, 64U))
            || !digest_image(options.mysql_image)
            || !digest_image(options.minio_image)
            || !digest_image(options.ifc_image)
            || !digest_image(options.fragments_image)
            || !build_id(options.ifc_build)) {
        reject("invalid fixed invocation value");
    }
    return options;
}

static bool exact_source(
    const char *path,
    const char *expected_path,
    const char *checksum,
    unsigned long long expected_size,
    uid_t owner
) {
    struct file_identity identity;
    const int descriptor = open(path, O_RDONLY | O_NOFOLLOW);
    unsigned char header[12];
    const ssize_t count = descriptor < 0 ? -1 : read(descriptor, header, sizeof(header));
    if (descriptor >= 0) (void)close(descriptor);
    return strcmp(path, expected_path) == 0
        && bind_path(path, owner, 0400, &identity)
        && strcmp(identity.sha256, checksum) == 0
        && (unsigned long long)identity.info.st_size == expected_size
        && count == (ssize_t)sizeof(header)
        && memcmp(header, "ISO-10303-21", sizeof(header)) == 0;
}

static bool exact_launch_string(
    const char *receipt,
    const char *key,
    const char *expected
) {
    char actual[512];
    return extract_unique_string(receipt, key, actual, sizeof(actual))
        && strcmp(actual, expected) == 0;
}

static void write_all(int descriptor, const char *payload, size_t length) {
    size_t used = 0U;
    while (used < length) {
        const ssize_t count = write(descriptor, payload + used, length - used);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) reject("receipt write failed");
        used += (size_t)count;
    }
}

static void publish_consumption_receipt(
    const struct options *options,
    const char capability[65],
    const struct file_identity *executor,
    const struct file_identity *runner
) {
    char payload[2048];
    const int count = snprintf(
        payload, sizeof(payload),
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
        options->run_id, capability,
        executor->path_sha256, executor->sha256,
        (unsigned long long)executor->info.st_dev,
        (unsigned long long)executor->info.st_ino,
        (unsigned)(executor->info.st_mode & 07777U),
        runner->path_sha256, runner->sha256,
        (unsigned long long)runner->info.st_dev,
        (unsigned long long)runner->info.st_ino,
        (unsigned)(runner->info.st_mode & 07777U)
    );
    if (count <= 0 || (size_t)count >= sizeof(payload)) {
        reject("receipt is too large");
    }
    const int receipt_fd = openat(
        E1_RUN_ROOT_FD,
        "canary-capability.receipt.json",
        O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW,
        0400
    );
    if (receipt_fd < 0 || fchmod(receipt_fd, 0400) != 0
            || extended_acl_fd_state(receipt_fd) != 0) {
        if (receipt_fd >= 0) (void)close(receipt_fd);
        reject("receipt publication failed");
    }
    write_all(receipt_fd, payload, (size_t)count);
    struct stat persisted;
    struct stat current;
    const bool durable = fsync(receipt_fd) == 0
        && fstat(receipt_fd, &persisted) == 0
        && fstatat(E1_RUN_ROOT_FD, "canary-capability.receipt.json",
            &current, AT_SYMLINK_NOFOLLOW) == 0
        && S_ISREG(persisted.st_mode)
        && persisted.st_uid == getuid()
        && persisted.st_nlink == 1U
        && (persisted.st_mode & 07777U) == 0400
        && (unsigned long long)persisted.st_size == (size_t)count
        && same_artifact_identity(&persisted, &current)
        && extended_acl_fd_state(receipt_fd) == 0;
    const bool closed = close(receipt_fd) == 0;
    if (!durable || !closed || fsync(E1_RUN_ROOT_FD) != 0) {
        reject("receipt durability failed");
    }
}

static bool append_format(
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

static int open_owned_directory_at(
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

static int open_package_directory(
    int run_root_fd,
    unsigned long long file_id,
    uid_t owner
) {
    char file_component[32];
    const int count = snprintf(
        file_component, sizeof(file_component), "%llu", file_id
    );
    if (count <= 0 || (size_t)count >= sizeof(file_component)) return -1;
    int current = open_owned_directory_at(run_root_fd, "attempts", owner);
    if (current < 0) return -1;
    const char *const components[] = {
        file_component,
        "output",
        "fragments-candidate-stage",
        "candidate-package",
    };
    for (size_t index = 0U;
            index < sizeof(components) / sizeof(components[0]); ++index) {
        const int next = open_owned_directory_at(
            current, components[index], owner
        );
        (void)close(current);
        if (next < 0) return -1;
        current = next;
    }
    return current;
}

static bool is_expected_artifact_name(const char *name) {
    for (size_t index = 0U; index < E1_ARTIFACT_COUNT; ++index) {
        if (strcmp(name, E1_ARTIFACT_NAMES[index]) == 0) return true;
    }
    return false;
}

static bool package_has_exact_artifact_names(int package_fd) {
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
        if (!is_expected_artifact_name(entry->d_name)) {
            valid = false;
            break;
        }
        ++count;
    }
    if (closedir(directory) != 0) valid = false;
    return valid && count == E1_ARTIFACT_COUNT;
}

static bool package_identity_is_stable(
    int run_root_fd,
    unsigned long long file_id,
    uid_t owner,
    int package_fd,
    const struct stat *before
) {
    struct stat after;
    struct stat current;
    const int current_fd = open_package_directory(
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
        && package_has_exact_artifact_names(package_fd)
        && package_has_exact_artifact_names(current_fd);
    if (current_fd >= 0) (void)close(current_fd);
    return stable;
}

static bool load_artifact_identities(
    int run_root_fd,
    unsigned long long file_id,
    int package_fd,
    uid_t owner,
    struct artifact_identity artifacts[E1_ARTIFACT_COUNT]
) {
    struct stat package_before;
    if (fstat(package_fd, &package_before) != 0
            || extended_acl_fd_state(package_fd) != 0
            || !package_has_exact_artifact_names(package_fd)) {
        return false;
    }
    for (size_t index = 0U; index < E1_ARTIFACT_COUNT; ++index) {
        const char *name = E1_ARTIFACT_NAMES[index];
        const int descriptor = openat(
            package_fd, name, O_RDONLY | O_NOFOLLOW
        );
        struct stat before;
        struct stat after;
        struct stat current;
        const bool valid = descriptor >= 0
            && fstat(descriptor, &before) == 0
            && S_ISREG(before.st_mode)
            && before.st_uid == owner
            && before.st_nlink == 1U
            && before.st_size > 0
            && (before.st_mode & 0022U) == 0U
            && extended_acl_fd_state(descriptor) == 0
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
    return package_has_exact_artifact_names(package_fd)
        && package_identity_is_stable(
            run_root_fd, file_id, owner, package_fd, &package_before
        );
}

static bool append_artifact_package(
    char *payload,
    size_t capacity,
    size_t *used,
    unsigned long long file_id,
    unsigned long long source_object_version_id,
    const struct artifact_identity artifacts[E1_ARTIFACT_COUNT]
) {
    if (!append_format(
            payload, capacity, used,
            "{\"fileId\":%llu,\"sourceObjectVersionId\":%llu,"
            "\"artifactCount\":9,\"artifacts\":[",
            file_id, source_object_version_id)) {
        return false;
    }
    for (size_t index = 0U; index < E1_ARTIFACT_COUNT; ++index) {
        if (!append_format(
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
    return append_format(payload, capacity, used, "]}");
}

static void publish_artifact_receipt(
    int run_root_fd,
    const struct options *options,
    uid_t owner
) {
    struct artifact_identity artifacts_18497[E1_ARTIFACT_COUNT];
    struct artifact_identity artifacts_18498[E1_ARTIFACT_COUNT];
    const int package_18497 = open_package_directory(
        run_root_fd, 18497ULL, owner
    );
    const int package_18498 = open_package_directory(
        run_root_fd, 18498ULL, owner
    );
    const bool loaded = package_18497 >= 0 && package_18498 >= 0
        && load_artifact_identities(
            run_root_fd, 18497ULL, package_18497, owner, artifacts_18497)
        && load_artifact_identities(
            run_root_fd, 18498ULL, package_18498, owner, artifacts_18498);
    if (package_18497 >= 0) (void)close(package_18497);
    if (package_18498 >= 0) (void)close(package_18498);
    if (!loaded) reject("artifact package identity is invalid");

    char payload[8192];
    size_t used = 0U;
    const bool canonical = append_format(
            payload, sizeof(payload), &used,
            "{\"schemaVersion\":\"BIM_LW2_E1_ARTIFACT_RECEIPT_V1\","
            "\"status\":\"ARTIFACTS_VERIFIED\",\"runId\":\"%s\","
            "\"packageCount\":2,\"packages\":[",
            options->run_id)
        && append_artifact_package(
            payload, sizeof(payload), &used,
            18497ULL, 11458ULL, artifacts_18497)
        && append_format(payload, sizeof(payload), &used, ",")
        && append_artifact_package(
            payload, sizeof(payload), &used,
            18498ULL, 11459ULL, artifacts_18498)
        && append_format(
            payload, sizeof(payload), &used,
            "],\"worker\":\"OFF\",\"release\":\"NOT_RELEASED\"}"
        );
    if (!canonical) reject("artifact receipt is too large");
    const int receipt_fd = openat(
        run_root_fd,
        "artifact-package.receipt.json",
        O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW,
        0400
    );
    if (receipt_fd < 0 || fchmod(receipt_fd, 0400) != 0) {
        if (receipt_fd >= 0) (void)close(receipt_fd);
        reject("artifact receipt publication failed");
    }
    write_all(receipt_fd, payload, used);
    struct stat persisted;
    struct stat current;
    const bool durable = extended_acl_fd_state(receipt_fd) == 0
        && fsync(receipt_fd) == 0
        && fstat(receipt_fd, &persisted) == 0
        && fstatat(run_root_fd, "artifact-package.receipt.json",
            &current, AT_SYMLINK_NOFOLLOW) == 0
        && S_ISREG(persisted.st_mode)
        && persisted.st_uid == owner
        && persisted.st_nlink == 1U
        && (persisted.st_mode & 07777U) == 0400
        && (unsigned long long)persisted.st_size == used
        && same_artifact_identity(&persisted, &current)
        && extended_acl_fd_state(receipt_fd) == 0;
    const bool closed = close(receipt_fd) == 0;
    if (!durable || !closed || fsync(run_root_fd) != 0) {
        reject("artifact receipt durability failed");
    }
}

static void close_all_except(int first_kept, int second_kept) {
    long maximum = sysconf(_SC_OPEN_MAX);
    if (maximum < 0 || maximum > 1048576L) maximum = 65536L;
    for (int descriptor = 3; descriptor < (int)maximum; ++descriptor) {
        if (descriptor != first_kept && descriptor != second_kept) {
            (void)close(descriptor);
        }
    }
}

static void close_sensitive_descriptors(void) {
    (void)close(E1_LAUNCH_RECEIPT_FD);
    (void)close(E1_CANARY_CAPABILITY_FD);
    (void)close(E1_RUN_ROOT_FD);
}

static void signal_handler(int signal_number) {
    termination_signal = signal_number;
    const pid_t child_pid = (pid_t)active_child;
    if (child_pid > 0) {
        (void)kill(-child_pid, signal_number);
    }
}

static void install_signal_handlers(void) {
    struct sigaction action;
    (void)memset(&action, 0, sizeof(action));
    action.sa_handler = signal_handler;
    (void)sigemptyset(&action.sa_mask);
    if (sigaction(SIGINT, &action, NULL) != 0
            || sigaction(SIGTERM, &action, NULL) != 0
            || sigaction(SIGHUP, &action, NULL) != 0) {
        reject("signal handlers unavailable");
    }
}

static int run_fixed_process(
    const char *executable,
    char *const arguments[],
    char *const environment[],
    int script_descriptor
) {
    const pid_t child_pid = fork();
    if (child_pid < 0) reject("child creation failed");
    if (child_pid == 0) {
        if (setpgid(0, 0) != 0) _exit(120);
        if (script_descriptor >= 0) {
            if (dup2(script_descriptor, 3) < 0
                    || fcntl(3, F_SETFD, 0) != 0) {
                _exit(121);
            }
            close_all_except(3, -1);
        } else {
            close_all_except(-1, -1);
        }
        execve(executable, arguments, environment);
        _exit(122);
    }
    (void)setpgid(child_pid, child_pid);
    active_child = child_pid;
    int status = 0;
    pid_t waited;
    do {
        waited = waitpid(child_pid, &status, 0);
    } while (waited < 0 && errno == EINTR);
    active_child = -1;
    if (waited != child_pid) return 123;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 124;
}

static bool stdio_is_the_only_open_descriptor(void) {
    for (int descriptor = 0; descriptor < 64; ++descriptor) {
        errno = 0;
        const bool open_descriptor = fcntl(descriptor, F_GETFD) >= 0
            || errno != EBADF;
        if (open_descriptor != (descriptor <= STDERR_FILENO)) return false;
    }
    return true;
}

static int downstream_fd_child(void) {
    return stdio_is_the_only_open_descriptor() ? 0 : 1;
}

static int downstream_fd_self_test(void) {
    char canonical[PATH_MAX];
    if (!resolve_running_executable(canonical)) {
        reject("FD self-test executable is not canonical");
    }
    const int seed = open("/dev/null", O_RDONLY | O_NOFOLLOW);
    if (seed < 0) reject("FD self-test seed failed");
    const int sensitive[] = {
        E1_LAUNCH_RECEIPT_FD,
        E1_CANARY_CAPABILITY_FD,
        E1_CANARY_SCRIPT_FD,
        E1_RUN_ROOT_FD,
    };
    for (size_t index = 0U;
            index < sizeof(sensitive) / sizeof(sensitive[0]); ++index) {
        if (dup2(seed, sensitive[index]) != sensitive[index]) {
            (void)close(seed);
            reject("FD self-test setup failed");
        }
    }
    if (seed > STDERR_FILENO) (void)close(seed);
    char *const arguments[] = {
        (char *)canonical,
        (char *)"--downstream-fd-child-v1",
        NULL,
    };
    char *const environment[] = {
        (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin",
        (char *)"LANG=C",
        (char *)"LC_ALL=C",
        NULL,
    };
    const int status = run_fixed_process(
        canonical, arguments, environment, -1
    );
    close_sensitive_descriptors();
    if (status != 0) reject("sensitive FD reached downstream child");
    (void)printf(
        "BIM_LW2_E1_CANARY_EXECUTOR_FD_SELF_TEST_PASS "
        "downstreamFds=0,1,2 grantFdsInherited=false\n"
    );
    return 0;
}

static unsigned long hex_prefix(const char *value, size_t offset) {
    unsigned long result = 0UL;
    for (size_t index = offset; index < offset + 8U; ++index) {
        const char current = value[index];
        result = result * 16UL + (unsigned long)(
            current <= '9' ? current - '0' : current - 'a' + 10
        );
    }
    return result;
}

static void derive_secret(
    const char *domain,
    const char *capability,
    char output[65]
) {
    char payload[256];
    const int count = snprintf(payload, sizeof(payload), "%s:%s", domain, capability);
    if (count <= 0 || (size_t)count >= sizeof(payload)) reject("secret derivation failed");
    sha256_bytes(payload, (size_t)count, output);
    secure_clear(payload, sizeof(payload));
}

static int self_test(void) {
    const char *grant =
        "{\"schemaVersion\":\"BIM_LW2_E1_PURPOSE_CAPABILITY_V1\","
        "\"purpose\":\"RUN_TWO_IFC_CANARY\",\"runId\":\"e1test01\","
        "\"capability\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\","
        "\"authorizationConsumptionSha256\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}";
    char value[65];
    int tests = 0;
    if (!safe_token("e1test01") || safe_token("../escape")) reject("token self-test");
    ++tests;
    if (!digest_image(
            "registry.invalid/image@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")) {
        reject("image self-test");
    }
    ++tests;
    if (!extract_unique_string(grant, "capability", value, sizeof(value))
            || !is_lower_hex(value, 64U)) reject("grant self-test");
    ++tests;
    if (!occurs_once(grant, "\"projectId\"")
            && occurs_once(grant, "RUN_TWO_IFC_CANARY")) ++tests;
    else reject("purpose self-test");
    char left[65];
    char right[65];
    derive_secret("left", value, left);
    derive_secret("right", value, right);
    if (strcmp(left, right) == 0) reject("secret domain self-test");
    ++tests;
    if (hex_prefix(value, 0U) == hex_prefix(value, 8U)) ++tests;
    else reject("deterministic port self-test");
    (void)printf(
        "BIM_LW2_E1_CANARY_EXECUTOR_SELF_TEST_PASS tests=%d "
        "externalResourcesTouched=false\n",
        tests
    );
    return 0;
}

static int run_executor(int argc, char *const argv[]) {
    if (getuid() == 0 || getuid() != geteuid() || getgid() != getegid()) {
        reject("executor must be an ordinary non-root process");
    }
    const uid_t real_uid = getuid();
    const gid_t real_gid = getgid();
    const struct options options = parse_options(argc, argv);

    struct stat run_info;
    struct stat run_path_info;
    char run_root[PATH_MAX];
    const int root_count = snprintf(
        run_root, sizeof(run_root), "%s/bim-lw2-e1-%s", E1_TMP_ROOT, options.run_id
    );
    if (root_count <= 0 || (size_t)root_count >= sizeof(run_root)
            || fstat(E1_RUN_ROOT_FD, &run_info) != 0
            || lstat(run_root, &run_path_info) != 0
            || !S_ISDIR(run_info.st_mode) || run_info.st_uid != real_uid
            || run_info.st_gid != real_gid || (run_info.st_mode & 07777U) != 0700
            || extended_acl_fd_state(E1_RUN_ROOT_FD) != 0
            || run_info.st_dev != run_path_info.st_dev
            || run_info.st_ino != run_path_info.st_ino) {
        reject("run root identity is invalid");
    }

    char expected_source_18497[PATH_MAX];
    char expected_source_18498[PATH_MAX];
    if (snprintf(expected_source_18497, sizeof(expected_source_18497),
            "%s/attempts/18497/input/source.ifc", run_root) <= 0
            || snprintf(expected_source_18498, sizeof(expected_source_18498),
                "%s/attempts/18498/input/source.ifc", run_root) <= 0
            || !exact_source(options.source_18497, expected_source_18497,
                SOURCE_18497_SHA256, SOURCE_18497_SIZE, real_uid)
            || !exact_source(options.source_18498, expected_source_18498,
                SOURCE_18498_SHA256, SOURCE_18498_SIZE, real_uid)) {
        reject("exact two-IFC source set is invalid");
    }

    char self_path[PATH_MAX];
    struct file_identity executor;
    struct file_identity launcher;
    struct file_identity runtime;
    struct file_identity runner;
    struct file_identity canary_script;
    if (!resolve_running_executable(self_path)
            || !bind_path(self_path, 0, 0555, &executor)
            || !bind_path(options.native_launcher, 0, 04555, &launcher)
            || !bind_path(options.rootless_runtime, 0, 0555, &runtime)
            || !bind_path(options.prebuilt_runner, 0, 0555, &runner)
            || !bind_descriptor(E1_CANARY_SCRIPT_FD, 0, 0400, &canary_script)) {
        reject("bound executable identity is invalid");
    }

    struct file_identity launch_descriptor;
    struct file_identity capability_descriptor;
    if (!bind_descriptor(E1_LAUNCH_RECEIPT_FD, 0, 0400, &launch_descriptor)
            || !bind_descriptor(E1_CANARY_CAPABILITY_FD, 0, 0400,
                &capability_descriptor)) {
        reject("authorization descriptor identity is invalid");
    }
    size_t launch_length = 0U;
    size_t grant_length = 0U;
    char *launch_receipt = read_bounded(
        E1_LAUNCH_RECEIPT_FD, E1_MAX_RECEIPT, &launch_length
    );
    char *grant = read_bounded(
        E1_CANARY_CAPABILITY_FD, E1_MAX_RECEIPT, &grant_length
    );
    char capability[65];
    char authorization_sha[65];
    if (launch_receipt == NULL || grant == NULL || launch_length == 0U
            || grant_length == 0U
            || strchr(launch_receipt, '\n') != NULL || strchr(grant, '\n') != NULL
            || !extract_unique_string(grant, "capability", capability,
                sizeof(capability))
            || !extract_unique_string(grant, "authorizationConsumptionSha256",
                authorization_sha, sizeof(authorization_sha))
            || !is_lower_hex(capability, 64U)
            || !is_lower_hex(authorization_sha, 64U)) {
        free(launch_receipt);
        free(grant);
        reject("capability grant is invalid");
    }
    char canonical_grant[512];
    const int canonical_count = snprintf(
        canonical_grant, sizeof(canonical_grant),
        "{\"schemaVersion\":\"BIM_LW2_E1_PURPOSE_CAPABILITY_V1\","
        "\"purpose\":\"RUN_TWO_IFC_CANARY\",\"runId\":\"%s\","
        "\"capability\":\"%s\",\"authorizationConsumptionSha256\":\"%s\"}",
        options.run_id, capability, authorization_sha
    );
    if (canonical_count <= 0 || (size_t)canonical_count != grant_length
            || memcmp(canonical_grant, grant, grant_length) != 0
            || !exact_launch_string(launch_receipt, "schemaVersion",
                "BIM_LW2_E1_NATIVE_LAUNCH_RECEIPT_V1")
            || !exact_launch_string(launch_receipt, "runId", options.run_id)
            || !exact_launch_string(launch_receipt, "gitHead", options.git_head)
            || !exact_launch_string(launch_receipt, "purpose",
                "E1_TWO_IFC_REGENERATION")
            || !exact_launch_string(launch_receipt,
                "authorizationConsumptionSha256", authorization_sha)
            || !exact_launch_string(launch_receipt,
                "canaryCapabilitySha256", capability)
            || !exact_launch_string(launch_receipt, "mysqlImage",
                options.mysql_image)
            || !exact_launch_string(launch_receipt, "minioImage",
                options.minio_image)
            || !exact_launch_string(launch_receipt, "ifcImage",
                options.ifc_image)
            || !exact_launch_string(launch_receipt, "ifcBuild",
                options.ifc_build)
            || !exact_launch_string(launch_receipt, "fragmentsImage",
                options.fragments_image)
            || !occurs_once(launch_receipt, "\"projectId\":505")
            || !occurs_once(launch_receipt,
                "\"sourceFileIds\":[18497,18498]")
            || !occurs_once(launch_receipt,
                "\"sourceObjectVersionIds\":[11458,11459]")
            || !exact_identity_fragment(launch_receipt, "launcher", &launcher, false)
            || !exact_identity_fragment(launch_receipt, "rootlessRuntime", &runtime, false)
            || !exact_identity_fragment(launch_receipt, "canaryExecutor", &executor, true)
            || !exact_identity_fragment(launch_receipt, "prebuiltTestRunner", &runner, true)
            || !exact_identity_fragment(launch_receipt, "canaryScript", &canary_script, false)) {
        free(launch_receipt);
        secure_clear(grant, grant_length);
        free(grant);
        reject("launch receipt binding is invalid");
    }

    publish_consumption_receipt(&options, capability, &executor, &runner);
    const int artifact_receipt_root_fd = fcntl(
        E1_RUN_ROOT_FD, F_DUPFD_CLOEXEC, 32
    );
    if (artifact_receipt_root_fd < 0) {
        reject("artifact receipt root could not be frozen");
    }
    char mysql_password[65];
    char mysql_root_password[65];
    char minio_secret[65];
    derive_secret("mysql-user", capability, mysql_password);
    derive_secret("mysql-root", capability, mysql_root_password);
    derive_secret("minio-root", capability, minio_secret);
    const unsigned long raw_mysql_port = hex_prefix(capability, 0U);
    const unsigned long raw_minio_port = hex_prefix(capability, 8U);
    unsigned mysql_port = 20000U + (unsigned)(raw_mysql_port % 41000UL);
    unsigned minio_port = 20000U + (unsigned)(raw_minio_port % 41000UL);
    if (mysql_port == minio_port) {
        minio_port = minio_port == 60999U ? 20000U : minio_port + 1U;
    }

    secure_clear(grant, grant_length);
    free(grant);
    free(launch_receipt);
    secure_clear(capability, sizeof(capability));
    secure_clear(authorization_sha, sizeof(authorization_sha));

    const int frozen_script_fd = fcntl(
        E1_CANARY_SCRIPT_FD, F_DUPFD_CLOEXEC, 32
    );
    if (frozen_script_fd < 0) reject("canary script could not be frozen");
    (void)close(E1_CANARY_SCRIPT_FD);
    close_sensitive_descriptors();

#if defined(__linux__)
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) {
        reject("no_new_privs unavailable");
    }
#endif
    if (setgid(real_gid) != 0 || setuid(real_uid) != 0
            || getgid() != real_gid || getegid() != real_gid
            || getuid() != real_uid || geteuid() != real_uid) {
        reject("permanent real-user identity failed");
    }
    install_signal_handlers();

    char home[PATH_MAX + 16U];
    char live_run_id[64];
    char live_root[PATH_MAX + 32U];
    char live_runtime[PATH_MAX + 48U];
    char live_ifc_image[600];
    char live_ifc_build[180];
    char live_fragments_image[600];
    char live_source_18497[PATH_MAX + 48U];
    char live_source_18498[PATH_MAX + 48U];
    char runner_marker[64];
    char canary_run_id[64];
    char canary_launcher[PATH_MAX + 64U];
    char canary_runner[PATH_MAX + 64U];
    char canary_runtime[PATH_MAX + 64U];
    char mysql_image[600];
    char minio_image[600];
    char mysql_container[128];
    char minio_container[128];
    char mysql_port_env[64];
    char minio_port_env[64];
    char mysql_schema[128];
    char mysql_user[128];
    char mysql_password_env[128];
    char mysql_root_password_env[128];
    char mysql_url[512];
    char minio_endpoint[128];
    char minio_access_key[128];
    char minio_secret_env[128];
    char minio_bucket[128];
    char minio_source_bucket[128];
    char canary_fragments_image[600];
    char input_root[PATH_MAX + 32U];
    char package_18497[PATH_MAX + 96U];
    char package_18498[PATH_MAX + 96U];
    char source_18497[PATH_MAX + 48U];
    char source_18498[PATH_MAX + 48U];
    char work_root[PATH_MAX + 32U];
    char probe_root[PATH_MAX + 48U];
    char host_uid[64];
    char host_gid[64];
    char host_home[PATH_MAX + 48U];
    char xdg_root[PATH_MAX + 48U];

#define FORMAT_ENV(buffer, format, ...) do { \
    const int format_count = snprintf((buffer), sizeof(buffer), (format), __VA_ARGS__); \
    if (format_count <= 0 || (size_t)format_count >= sizeof(buffer)) \
        reject("environment construction failed"); \
} while (0)

    FORMAT_ENV(home, "HOME=%s/home", run_root);
    FORMAT_ENV(live_run_id, "BIM_LW_LIVE_RUN_ID=%s", options.run_id);
    FORMAT_ENV(live_root, "BIM_LW_LIVE_RUN_ROOT=%s", run_root);
    FORMAT_ENV(live_runtime, "BIM_LW_LIVE_CONTAINER_RUNTIME=%s", options.rootless_runtime);
    FORMAT_ENV(live_ifc_image, "BIM_LW_LIVE_IFC_IMAGE=%s", options.ifc_image);
    FORMAT_ENV(live_ifc_build, "BIM_LW_LIVE_IFC_BUILD=%s", options.ifc_build);
    FORMAT_ENV(live_fragments_image, "BIM_LW_LIVE_FRAGMENTS_IMAGE=%s", options.fragments_image);
    FORMAT_ENV(live_source_18497, "BIM_LW_LIVE_IFC_SOURCE_18497=%s", options.source_18497);
    FORMAT_ENV(live_source_18498, "BIM_LW_LIVE_IFC_SOURCE_18498=%s", options.source_18498);
    FORMAT_ENV(runner_marker, "BIM_LW_CANARY2_NATIVE_EXECUTOR=%s", "1");
    FORMAT_ENV(canary_run_id, "BIM_LW_CANARY2_RUN_ID=%s", options.run_id);
    FORMAT_ENV(canary_launcher, "BIM_LW_CANARY2_NATIVE_LAUNCHER=%s", options.native_launcher);
    FORMAT_ENV(canary_runner, "BIM_LW_CANARY2_PREBUILT_TEST_RUNNER=%s", options.prebuilt_runner);
    FORMAT_ENV(canary_runtime, "BIM_LW_CANARY2_DOCKER_BIN=%s", options.rootless_runtime);
    FORMAT_ENV(mysql_image, "BIM_LW_CANARY2_MYSQL_IMAGE=%s", options.mysql_image);
    FORMAT_ENV(minio_image, "BIM_LW_CANARY2_MINIO_IMAGE=%s", options.minio_image);
    FORMAT_ENV(mysql_container, "BIM_LW_CANARY2_MYSQL_CONTAINER=bim-lw-canary2-mysql-%s", options.run_id);
    FORMAT_ENV(minio_container, "BIM_LW_CANARY2_MINIO_CONTAINER=bim-lw-canary2-minio-%s", options.run_id);
    FORMAT_ENV(mysql_port_env, "BIM_LW_CANARY2_MYSQL_PORT=%u", mysql_port);
    FORMAT_ENV(minio_port_env, "BIM_LW_CANARY2_MINIO_PORT=%u", minio_port);
    FORMAT_ENV(mysql_schema, "BIM_LW_CANARY2_MYSQL_SCHEMA=bim_lw_canary2_%s", options.run_id);
    FORMAT_ENV(mysql_user, "BIM_LW_CANARY2_MYSQL_USER=bim_lw_canary2_%s", options.run_id);
    FORMAT_ENV(mysql_password_env, "BIM_LW_CANARY2_MYSQL_PASSWORD=%s", mysql_password);
    FORMAT_ENV(mysql_root_password_env, "BIM_LW_CANARY2_MYSQL_ROOT_PASSWORD=%s", mysql_root_password);
    FORMAT_ENV(mysql_url,
        "BIM_LW_CANARY2_MYSQL_URL=jdbc:mysql://127.0.0.1:%u/bim_lw_canary2_%s?allowPublicKeyRetrieval=true&serverTimezone=UTC&useSSL=false",
        mysql_port, options.run_id);
    FORMAT_ENV(minio_endpoint, "BIM_LW_CANARY2_MINIO_ENDPOINT=http://127.0.0.1:%u", minio_port);
    FORMAT_ENV(minio_access_key, "BIM_LW_CANARY2_MINIO_ACCESS_KEY=canary2-%.12s", mysql_password);
    FORMAT_ENV(minio_secret_env, "BIM_LW_CANARY2_MINIO_SECRET_KEY=%s", minio_secret);
    FORMAT_ENV(minio_bucket, "BIM_LW_CANARY2_MINIO_BUCKET=bim-lw-canary2-%s-bim-lw", options.run_id);
    FORMAT_ENV(minio_source_bucket, "BIM_LW_CANARY2_MINIO_SOURCE_BUCKET=bim-lw-canary2-%s-source", options.run_id);
    FORMAT_ENV(canary_fragments_image, "BIM_LW_CANARY2_FRAGMENTS_IMAGE=%s", options.fragments_image);
    FORMAT_ENV(input_root, "BIM_LW_CANARY2_INPUT_ROOT=%s", run_root);
    FORMAT_ENV(package_18497, "BIM_LW_CANARY2_PACKAGE_18497=%s/attempts/18497/output/fragments-candidate-stage/candidate-package", run_root);
    FORMAT_ENV(package_18498, "BIM_LW_CANARY2_PACKAGE_18498=%s/attempts/18498/output/fragments-candidate-stage/candidate-package", run_root);
    FORMAT_ENV(source_18497, "BIM_LW_CANARY2_SOURCE_18497=%s", options.source_18497);
    FORMAT_ENV(source_18498, "BIM_LW_CANARY2_SOURCE_18498=%s", options.source_18498);
    FORMAT_ENV(work_root, "BIM_LW_CANARY2_WORK_ROOT=%s/bim-lw-canary2-%s", E1_TMP_ROOT, options.run_id);
    FORMAT_ENV(probe_root, "BIM_LW_CANARY2_PROBE_WORK_ROOT=%s/bim-lw-canary2-%s/probe", E1_TMP_ROOT, options.run_id);
    FORMAT_ENV(host_uid, "BIM_LW_CANARY2_HOST_UID=%u", (unsigned)real_uid);
    FORMAT_ENV(host_gid, "BIM_LW_CANARY2_HOST_GID=%u", (unsigned)real_gid);
    FORMAT_ENV(host_home, "BIM_LW_CANARY2_HOST_HOME=%s/home", run_root);
    FORMAT_ENV(xdg_root, "BIM_LW_CANARY2_XDG_RUNTIME_DIR=%s/bim-lw-canary2-%s/xdg", E1_TMP_ROOT, options.run_id);
#undef FORMAT_ENV

    /* JAVA_TOOL_OPTIONS, JDK_JAVA_OPTIONS, MAVEN_OPTS and every caller
     * variable are intentionally absent from both clean allow-lists. */
    char *const live_environment[] = {
        (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin", home,
        (char *)"LANG=C", (char *)"LC_ALL=C",
        live_run_id, live_root, live_runtime,
        (char *)"BIM_LW_LIVE_RUNTIME_KIND=PODMAN_ROOTLESS",
        live_ifc_image, live_ifc_build, live_fragments_image,
        live_source_18497, live_source_18498, NULL,
    };
    char *const regenerate_arguments[] = {
        (char *)options.prebuilt_runner,
        (char *)"--regenerate-two-ifc-v1",
        (char *)"--run-id",
        (char *)options.run_id,
        NULL,
    };
    int status = run_fixed_process(
        options.prebuilt_runner, regenerate_arguments, live_environment, -1
    );
    if (status != 0 || termination_signal != 0) {
        (void)close(frozen_script_fd);
        reject("two-IFC regeneration failed");
    }

    char *const canary_environment[] = {
        (char *)"PATH=/usr/bin:/bin:/usr/sbin:/sbin", home,
        (char *)"LANG=C", (char *)"LC_ALL=C", runner_marker,
        canary_launcher, canary_runner,
        (char *)"BIM_LW_CANARY2_E2E_ENABLED=true", canary_run_id,
        canary_runtime, mysql_image, mysql_container, mysql_port_env,
        mysql_schema, mysql_user, mysql_password_env, mysql_root_password_env,
        mysql_url, minio_image, minio_container, minio_port_env,
        minio_endpoint, minio_access_key, minio_secret_env, minio_bucket,
        minio_source_bucket, canary_fragments_image, input_root,
        package_18497, package_18498, source_18497, source_18498,
        work_root, probe_root, host_uid, host_gid, host_home, xdg_root, NULL,
    };
    char *const canary_arguments[] = {
        (char *)E1_BASH_PATH,
        (char *)"-p",
        (char *)"/dev/fd/3",
        (char *)"--execute-two-ifc-v1",
        NULL,
    };
    status = run_fixed_process(
        E1_BASH_PATH, canary_arguments, canary_environment, frozen_script_fd
    );
    (void)close(frozen_script_fd);
    secure_clear(mysql_password, sizeof(mysql_password));
    secure_clear(mysql_root_password, sizeof(mysql_root_password));
    secure_clear(minio_secret, sizeof(minio_secret));
    secure_clear(mysql_password_env, sizeof(mysql_password_env));
    secure_clear(mysql_root_password_env, sizeof(mysql_root_password_env));
    secure_clear(minio_secret_env, sizeof(minio_secret_env));
    if (status != 0 || termination_signal != 0) {
        reject("two-IFC canary failed");
    }
    publish_artifact_receipt(
        artifact_receipt_root_fd, &options, real_uid
    );
    if (close(artifact_receipt_root_fd) != 0) {
        reject("artifact receipt root close failed");
    }
    return 0;
}

int main(int argc, char *const argv[]) {
    if (argc == 2 && strcmp(argv[1], "--downstream-fd-child-v1") == 0) {
        return downstream_fd_child();
    }
    if (argc == 2 && strcmp(argv[1], "--downstream-fd-self-test") == 0) {
        return downstream_fd_self_test();
    }
    if (argc == 2 && strcmp(argv[1], "--self-test") == 0) {
        return self_test();
    }
    return run_executor(argc, argv);
}
