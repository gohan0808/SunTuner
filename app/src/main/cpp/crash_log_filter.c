#define _GNU_SOURCE
#define _POSIX_C_SOURCE 200809L
#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/xattr.h>
#include <time.h>
#include <unistd.h>

#define MAX_ARCHIVE_BYTES (32U * 1024U * 1024U)
#define DATE_BYTES 19U

struct out_buf {
    char *data;
    size_t len;
    size_t cap;
};

static bool starts_with(const char *line, size_t length, const char *prefix) {
    size_t prefix_length = strlen(prefix);
    return length >= prefix_length && memcmp(line, prefix, prefix_length) == 0;
}

static bool is_delimiter_line(const char *line, size_t length, const char *token) {
    size_t tlen = strlen(token);
    if (length < tlen || memcmp(line, token, tlen) != 0) return false;
    for (size_t i = tlen; i < length; i++) {
        if (line[i] != ' ' && line[i] != '\t') return false;
    }
    return true;
}

static bool line_contains_date(const char *line, size_t length, const char *date) {
    if (length < DATE_BYTES) return false;
    for (size_t i = 0; i + DATE_BYTES <= length; i++) {
        if (memcmp(line + i, date, DATE_BYTES) == 0) {
            bool left_ok = (i == 0) || !isdigit((unsigned char)line[i - 1]);
            bool right_ok = (i + DATE_BYTES == length) || !isdigit((unsigned char)line[i + DATE_BYTES]);
            if (left_ok && right_ok) return true;
        }
    }
    return false;
}

static bool append_span(struct out_buf *out, const char *start, const char *end) {
    size_t length = (size_t)(end - start);
    if (length == 0) return true;
    if (out->len > SIZE_MAX - length) return false;
    if (out->len + length > out->cap) {
        size_t new_cap = out->cap ? out->cap : 4096U;
        while (new_cap < out->len + length) {
            if (new_cap > SIZE_MAX / 2U) {
                new_cap = out->len + length;
                break;
            }
            new_cap *= 2U;
        }
        char *grown = realloc(out->data, new_cap);
        if (!grown) return false;
        out->data = grown;
        out->cap = new_cap;
    }
    memcpy(out->data + out->len, start, length);
    out->len += length;
    return true;
}

static int filter_to_buf(const char *data, size_t length, const char *date, const char *marker, struct out_buf *out) {
    const char *end = data + length;
    const char *copy_from = data;
    const char *block = NULL;
    bool saw_log_time = false;
    bool saw_marker = false;
    bool date_matches = false;
    bool marker_matches = false;
    bool removed = false;
    size_t marker_length = marker ? strlen(marker) : 0;

    for (const char *line = data; line < end;) {
        const char *newline = memchr(line, '\n', (size_t)(end - line));
        const char *next = newline ? newline + 1 : end;
        size_t bytes = (size_t)((newline ? newline : end) - line);
        if (bytes > 0 && line[bytes - 1] == '\r') {
            bytes--;
        }

        if (is_delimiter_line(line, bytes, "<kernel-panic-begin>")) {
            block = line;
            saw_log_time = false;
            saw_marker = false;
            date_matches = date == NULL;
            marker_matches = false;
        } else if (block != NULL && !saw_log_time && starts_with(line, bytes, "log-time:")) {
            saw_log_time = true;
            if (date != NULL && line_contains_date(line + 9, bytes - 9, date)) {
                date_matches = true;
            }
        } else if (block != NULL && !saw_marker && starts_with(line, bytes, "kernel_panic")) {
            saw_marker = true;
            if (marker == NULL || (bytes == marker_length && memcmp(line, marker, bytes) == 0)) {
                marker_matches = true;
            }
        } else if (block != NULL && is_delimiter_line(line, bytes, "<kernel-panic-end>")) {
            if (date_matches && marker_matches) {
                if (!append_span(out, copy_from, block)) {
                    return 1;
                }
                copy_from = next;
                removed = true;
            }
            block = NULL;
        }
        line = next;
    }

    if (!removed) {
        return 3;
    }
    return append_span(out, copy_from, end) ? 0 : 1;
}

static bool write_all_fd(int fd, const char *buf, size_t len) {
    size_t done = 0;
    while (done < len) {
        ssize_t n = write(fd, buf + done, len - done);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (n == 0) return false;
        done += (size_t)n;
    }
    return true;
}

static bool read_exact_fd(int fd, char *buf, size_t len) {
    size_t done = 0;
    while (done < len) {
        ssize_t n = read(fd, buf + done, len - done);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (n == 0) return false;
        done += (size_t)n;
    }
    char extra;
    ssize_t tail;
    do {
        tail = read(fd, &extra, 1);
    } while (tail < 0 && errno == EINTR);
    return tail == 0;
}

static bool same_file_meta(const struct stat *a, const struct stat *b) {
    return a->st_dev == b->st_dev &&
           a->st_ino == b->st_ino &&
           a->st_size == b->st_size &&
           a->st_mtim.tv_sec == b->st_mtim.tv_sec &&
           a->st_mtim.tv_nsec == b->st_mtim.tv_nsec &&
           a->st_ctim.tv_sec == b->st_ctim.tv_sec &&
           a->st_ctim.tv_nsec == b->st_ctim.tv_nsec;
}

static int replace_in_place(const char *path, const char *date, const char *marker) {
    const char *slash = strrchr(path, '/');
    if (!slash || slash == path || slash[1] == '\0') return 2;
    size_t dir_len = (size_t)(slash - path);
    if (dir_len >= 1024U) return 1;
    char dir_path[1024];
    memcpy(dir_path, path, dir_len);
    dir_path[dir_len] = '\0';
    const char *base = slash + 1;
    if (strchr(base, '/') != NULL || strcmp(base, ".") == 0 || strcmp(base, "..") == 0) return 2;

    int dirfd = open(dir_path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (dirfd < 0) return errno == ENOENT ? 3 : 1;

    int src_fd = openat(dirfd, base, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (src_fd < 0) {
        int err = errno;
        close(dirfd);
        return err == ENOENT ? 3 : 1;
    }

    struct stat st;
    if (fstat(src_fd, &st) != 0 || !S_ISREG(st.st_mode) ||
        st.st_size < 0 || (unsigned long long)st.st_size > MAX_ARCHIVE_BYTES) {
        close(src_fd);
        close(dirfd);
        return 1;
    }
    if (flock(src_fd, LOCK_EX | LOCK_NB) != 0) {
        int busy = (errno == EWOULDBLOCK || errno == EAGAIN);
        close(src_fd);
        close(dirfd);
        return busy ? 4 : 1;
    }
    if (st.st_size == 0) {
        close(src_fd);
        close(dirfd);
        return 3;
    }

    size_t length = (size_t)st.st_size;
    char *data = malloc(length);
    if (!data) {
        close(src_fd);
        close(dirfd);
        return 1;
    }
    if (!read_exact_fd(src_fd, data, length)) {
        free(data);
        close(src_fd);
        close(dirfd);
        return 5;
    }

    struct out_buf out = {0};
    int rc = filter_to_buf(data, length, date, marker, &out);
    free(data);
    if (rc != 0) {
        free(out.data);
        close(src_fd);
        close(dirfd);
        return rc;
    }

    char selinux_ctx[256];
    ssize_t selinux_len = fgetxattr(src_fd, "security.selinux", selinux_ctx, sizeof(selinux_ctx));
    bool have_selinux = selinux_len > 0 && (size_t)selinux_len <= sizeof(selinux_ctx);

    char tmp_name[96];
    int tmp_fd = -1;
    struct timespec ts = {0};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    uint64_t seed = ((uint64_t)getpid() << 32) ^ (uint64_t)ts.tv_nsec ^ (uint64_t)ts.tv_sec;
    for (unsigned attempt = 0; attempt < 32; attempt++) {
        seed = seed * UINT64_C(6364136223846793005) + 1U;
        snprintf(tmp_name, sizeof(tmp_name), ".suntuner-crash.%08x%04x",
                 (unsigned)(seed >> 32), (unsigned)((seed >> 16) & 0xffffU));
        tmp_fd = openat(dirfd, tmp_name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
        if (tmp_fd >= 0) break;
        if (errno != EEXIST) break;
    }
    if (tmp_fd < 0) {
        free(out.data);
        close(src_fd);
        close(dirfd);
        return 6;
    }

    bool ok = write_all_fd(tmp_fd, out.data, out.len);
    free(out.data);
    if (ok && fchown(tmp_fd, st.st_uid, st.st_gid) != 0) ok = false;
    if (ok && fchmod(tmp_fd, st.st_mode & 07777U) != 0) ok = false;
    if (ok && have_selinux) {
        if (fsetxattr(tmp_fd, "security.selinux", selinux_ctx, (size_t)selinux_len, 0) != 0 &&
            errno != ENOTSUP && errno != EOPNOTSUPP) {
            ok = false;
        }
    }
    if (ok) {
        int frc;
        do { frc = fsync(tmp_fd); } while (frc < 0 && errno == EINTR);
        if (frc != 0) ok = false;
    }
    if (close(tmp_fd) != 0) ok = false;

    int final_rc = 0;
    if (!ok) {
        unlinkat(dirfd, tmp_name, 0);
        final_rc = 6;
    } else {
        struct stat st_now;
        if (fstatat(dirfd, base, &st_now, AT_SYMLINK_NOFOLLOW) != 0 ||
            !S_ISREG(st_now.st_mode) || !same_file_meta(&st, &st_now)) {
            unlinkat(dirfd, tmp_name, 0);
            final_rc = 5;
        } else if (renameat(dirfd, tmp_name, dirfd, base) != 0) {
            unlinkat(dirfd, tmp_name, 0);
            final_rc = 6;
        } else {
            int drc;
            do { drc = fsync(dirfd); } while (drc < 0 && errno == EINTR);
        }
    }

    close(src_fd);
    close(dirfd);
    return final_rc;
}

int main(int argc, char **argv) {
    if (argc >= 3 && strcmp(argv[1], "--replace") == 0) {
        if (argc != 3 && (argc != 5 || strlen(argv[3]) != DATE_BYTES)) {
            return 2;
        }
        return replace_in_place(argv[2], argc == 5 ? argv[3] : NULL, argc == 5 ? argv[4] : NULL);
    }

    if (argc != 1 && (argc != 3 || strlen(argv[1]) != DATE_BYTES)) {
        return 2;
    }
    struct stat info;
    if (fstat(STDIN_FILENO, &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_size < 0 || (unsigned long long)info.st_size > MAX_ARCHIVE_BYTES) {
        return 1;
    }
    size_t length = (size_t)info.st_size;
    if (length == 0) {
        return 3;
    }
    char *data = malloc(length);
    if (data == NULL) {
        return 1;
    }
    int result = 1;
    if (fread(data, 1, length, stdin) == length && fgetc(stdin) == EOF && !ferror(stdin)) {
        struct out_buf out = {0};
        result = filter_to_buf(data, length, argc == 3 ? argv[1] : NULL, argc == 3 ? argv[2] : NULL, &out);
        if (result == 0) {
            if (out.len > 0 && fwrite(out.data, 1, out.len, stdout) != out.len) {
                result = 1;
            } else if (fflush(stdout) != 0) {
                result = 1;
            }
        }
        free(out.data);
    }
    free(data);
    return result;
}
