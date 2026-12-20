/* Supply the platform identity on a host without Android's boot log or soc0. */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int open_with_platform_fixture(const char *path, int flags, ...) {
    if (strcmp(path, "/dev/block/by-name/xbl_sc_logs") == 0 ||
        strcmp(path, "/dev/block/bootdevice/by-name/xbl_sc_logs") == 0) {
        const char *fixture = getenv("SUNTUNER_XBL_SC_LOG");
        if (fixture) return open(fixture, flags);
        errno = ENOENT;
        return -1;
    }
    const char *root = getenv("CDT_TEST_PLATFORM_ROOT");
    if (strcmp(path, "/proc/bootloader_log") == 0) {
        const char *fixture = getenv("CDT_TEST_PROC_LOG");
        if (fixture) return open(fixture, flags);
        errno = ENOENT;
        return -1;
    }
    const char soc0[] = "/sys/devices/soc0/";
    if (root && strncmp(path, soc0, sizeof(soc0) - 1) == 0) {
        char fixture[1024];
        int size = snprintf(fixture, sizeof(fixture), "%s/%s", root, path + sizeof(soc0) - 1);
        if (size < 0 || (size_t)size >= sizeof(fixture)) {
            errno = ENAMETOOLONG;
            return -1;
        }
        return open(fixture, flags);
    }
    if (!(flags & O_CREAT)) return open(path, flags);
    va_list args;
    va_start(args, flags);
    int mode = va_arg(args, int);
    va_end(args);
    return open(path, flags, mode);
}

#define open open_with_platform_fixture
#define main cdt_tool_main
#include "cdt_tool.c"
#undef main
#undef open

int __system_property_get(const char *name, char *value) {
    const char *soc = getenv("CDT_TEST_SOC_MODEL");
    if (!soc || strcmp(name, "ro.soc.model") != 0) return 0;
    return snprintf(value, PROP_VALUE_MAX, "%s", soc);
}

int main(int argc, char **argv) {
    int build = argc >= 2 && strcmp(argv[1], "build-for-platform") == 0;
    int inspect = argc >= 2 && strcmp(argv[1], "status-for-platform") == 0;
    int enable = argc >= 2 && strcmp(argv[1], "enable-for-platform") == 0;
    int expected_base = build ? 10 : 9;
    if ((!build && !inspect && !enable) || (argc != expected_base && argc != expected_base + 1)) {
        return cdt_tool_main(argc, argv);
    }

    int field_start = build ? 5 : 4;
    uint8_t fields[5];
    for (size_t i = 0; i < sizeof(fields); ++i) {
        char *end;
        unsigned long value = strtoul(argv[field_start + (int)i], &end, 10);
        if (end == argv[field_start + (int)i] || *end != '\0' || value > UINT8_MAX) return 2;
        fields[i] = (uint8_t)value;
    }
    const platform_hint_t hint = {
        .state = PLATFORM_IDENTIFIED,
        .ver = fields[0],
        .platform_id = fields[1],
        .major = fields[2],
        .minor = fields[3],
        .subtype = fields[4],
        .requires_template = argc == expected_base + 1 && strcmp(argv[expected_base], "--require-template") == 0,
    };
    if (build) return cmd_build_with_hint(argv[2], argv[3], argv[4], &hint);
    return inspect ? cmd_status_with_hint(argv[2], argv[3], &hint)
                   : cmd_enable_with_hint(argv[2], argv[3], &hint);
}
