/* Read-only Qualcomm XBL CPR + QFPROM fuse voltage plan calculator.
 * Supports:
 *   - SM8750 / SM8750P (Pakala, BOOT.MXF.2.5.1, static ELF CPR root)
 *   - SM8845 / SM8850 / SM8850P (Molokai / Kaanapali, BOOT.MXF.2.5.3, static ELF CPR root)
 *   - SM8950 / SM8950P / SM8975 / SM8975P (Pebble/Maili & Art/Hawi, BOOT.XBL.3.0, "80dp" vplan_mini + vplan)
 * Computes Stock (Key 7 = 0) and Key 7 = 1 voltage tables for all CPRF rails
 * directly from on-device xbl / vplan_mini / vplan, optional xbl_config (cpr*.bin), and QFPROM nvmem.
 * Performs no writes to any block device, sysfs, or hardware register.
 */
#define _POSIX_C_SOURCE 200809L

#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define MAX_XBL_BYTES (16u * 1024u * 1024u)
#define MAX_VPLAN_BYTES (8u * 1024u * 1024u)
#define MAX_XCFG_BYTES (8u * 1024u * 1024u)
#define DEFAULT_QFPROM_BASE 0x221c8000ULL
#define MAX_QFPROM_REGION_BYTES (64u * 1024u)
#define MAX_QFPROM_REGIONS 32u
#define MAX_SEGS 64u
#define MAX_MODES 64u
#define MAX_SUBROWS 16u
#define MAX_OVERRIDES 512u
#define MAX_FUSE_PARTS 16u
#define MAX_MARGINS 32u
#define MAX_V300_RAILS 32u

typedef struct {
    uint64_t vaddr;
    uint64_t filesz;
    size_t file_off;
} ElfSeg;

typedef struct {
    const uint8_t *buf;
    size_t len;
    ElfSeg segs[MAX_SEGS];
    size_t nsegs;
} ElfView;

typedef struct {
    uint64_t base;
    uint8_t *data;
    size_t len;
} QfpromRegion;

typedef struct {
    QfpromRegion regions[MAX_QFPROM_REGIONS];
    size_t count;
} QfpromStore;

typedef struct {
    uint32_t rail_id;
    uint32_t row_1based;
    int32_t val1;
} CprOverride;

typedef struct {
    int32_t open_margin;
    int32_t closed_margin;
    int32_t aging_deduct;
    int32_t slt_margin;
    int32_t max_floor_to_ceil;
} MarginAdj;

static uint64_t monotonic_us(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (uint64_t)ts.tv_sec * 1000000ULL + (uint64_t)(ts.tv_nsec / 1000L);
}

static uint16_t rd16(const uint8_t *p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static uint32_t rd32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
           ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint32_t rd32_be(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) |
           ((uint32_t)p[2] << 8) | (uint32_t)p[3];
}

static int32_t rds32(const uint8_t *p) {
    return (int32_t)rd32(p);
}

static uint64_t rd64(const uint8_t *p) {
    return (uint64_t)rd32(p) | ((uint64_t)rd32(p + 4) << 32);
}

static uint64_t rd64_be(const uint8_t *p) {
    return ((uint64_t)rd32_be(p) << 32) | (uint64_t)rd32_be(p + 4);
}

static uint8_t *read_all_bounded(const char *path, size_t max_bytes, size_t *out_len) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return NULL;

    size_t cap = 65536u;
    if (cap > max_bytes) cap = max_bytes;
    uint8_t *buf = malloc(cap);
    if (!buf) {
        close(fd);
        return NULL;
    }

    size_t total = 0;
    while (total < max_bytes) {
        if (total == cap) {
            size_t next_cap = cap * 2u;
            if (next_cap > max_bytes) next_cap = max_bytes;
            uint8_t *grown = realloc(buf, next_cap);
            if (!grown) {
                free(buf);
                close(fd);
                return NULL;
            }
            buf = grown;
            cap = next_cap;
        }
        size_t want = cap - total;
        ssize_t n = read(fd, buf + total, want);
        if (n < 0) {
            if (errno == EINTR) continue;
            free(buf);
            close(fd);
            return NULL;
        }
        if (n == 0) break;
        total += (size_t)n;
    }
    close(fd);
    *out_len = total;
    return buf;
}

static void qfprom_free(QfpromStore *store) {
    for (size_t i = 0; i < store->count; i++) {
        free(store->regions[i].data);
        store->regions[i].data = NULL;
    }
    store->count = 0;
}

static bool parse_of_node_addr(const char *dev_dir, uint64_t *base_out) {
    char link_path[512];
    char target[512];
    int n = snprintf(link_path, sizeof(link_path), "%s/of_node", dev_dir);
    if (n > 0 && (size_t)n < sizeof(link_path)) {
        ssize_t r = readlink(link_path, target, sizeof(target) - 1u);
        if (r > 0 && (size_t)r < sizeof(target) - 1u) {
            target[r] = '\0';
            const char *at = strrchr(target, '@');
            if (at && isxdigit((unsigned char)at[1])) {
                char *end = NULL;
                errno = 0;
                unsigned long long addr = strtoull(at + 1, &end, 16);
                if (errno == 0 && end && *end == '\0' && addr != 0ULL) {
                    *base_out = (uint64_t)addr;
                    return true;
                }
            }
        }
    }

    char reg_path[512];
    n = snprintf(reg_path, sizeof(reg_path), "%s/of_node/reg", dev_dir);
    if (n > 0 && (size_t)n < sizeof(reg_path)) {
        size_t rlen = 0;
        uint8_t *reg = read_all_bounded(reg_path, 32u, &rlen);
        if (reg) {
            bool ok = false;
            if (rlen == 8u) {
                uint32_t addr = rd32_be(reg);
                if (addr != 0u) {
                    *base_out = (uint64_t)addr;
                    ok = true;
                }
            } else if (rlen == 12u || rlen == 16u) {
                uint64_t addr = rd64_be(reg);
                if (addr != 0ULL) {
                    *base_out = addr;
                    ok = true;
                }
            }
            free(reg);
            if (ok) return true;
        }
    }
    return false;
}

static bool qfprom_add_region(QfpromStore *store, uint64_t base, uint8_t *data, size_t len) {
    if (!data || len < 4u || store->count >= MAX_QFPROM_REGIONS) {
        free(data);
        return false;
    }
    store->regions[store->count].base = base;
    store->regions[store->count].data = data;
    store->regions[store->count].len = len;
    store->count++;
    return true;
}

static bool qfprom_load(const char *path, QfpromStore *store) {
    memset(store, 0, sizeof(*store));
    const char *scan_dir = NULL;
    if (strcmp(path, "auto") == 0) {
        scan_dir = "/sys/bus/nvmem/devices";
    } else {
        struct stat st;
        if (stat(path, &st) == 0 && S_ISDIR(st.st_mode)) {
            scan_dir = path;
        }
    }

    if (scan_dir) {
        DIR *dir = opendir(scan_dir);
        if (!dir) return false;
        struct dirent *ent;
        while ((ent = readdir(dir)) != NULL && store->count < MAX_QFPROM_REGIONS) {
            if (strncmp(ent->d_name, "qfprom", 6) != 0) continue;
            char dev_dir[512];
            char nvmem_path[560];
            int n1 = snprintf(dev_dir, sizeof(dev_dir), "%s/%s", scan_dir, ent->d_name);
            int n2 = snprintf(nvmem_path, sizeof(nvmem_path), "%s/%s/nvmem", scan_dir, ent->d_name);
            if (n1 <= 0 || (size_t)n1 >= sizeof(dev_dir) || n2 <= 0 || (size_t)n2 >= sizeof(nvmem_path)) {
                continue;
            }
            uint64_t base = 0;
            if (!parse_of_node_addr(dev_dir, &base)) continue;
            size_t len = 0;
            uint8_t *data = read_all_bounded(nvmem_path, MAX_QFPROM_REGION_BYTES, &len);
            if (data && len >= 4u) {
                qfprom_add_region(store, base, data, len);
            } else {
                free(data);
            }
        }
        closedir(dir);
        if (store->count > 0) return true;
        /* Fallback if of_node metadata is unavailable in sysfs: try canonical qfprom12 node. */
        char fb[560];
        int fn = snprintf(fb, sizeof(fb), "%s/qfprom12/nvmem", scan_dir);
        if (fn > 0 && (size_t)fn < sizeof(fb)) {
            size_t flen = 0;
            uint8_t *fdata = read_all_bounded(fb, MAX_QFPROM_REGION_BYTES, &flen);
            if (fdata && flen >= 4u) {
                return qfprom_add_region(store, DEFAULT_QFPROM_BASE, fdata, flen);
            }
            free(fdata);
        }
        return false;
    }

    /* Single nvmem file path: try sibling of_node/reg, else fall back to DEFAULT_QFPROM_BASE */
    uint64_t base = DEFAULT_QFPROM_BASE;
    const char *slash = strrchr(path, '/');
    if (slash && strcmp(slash + 1, "nvmem") == 0 && (size_t)(slash - path) < 500u) {
        char dev_dir[512];
        size_t dlen = (size_t)(slash - path);
        memcpy(dev_dir, path, dlen);
        dev_dir[dlen] = '\0';
        uint64_t parsed = 0;
        if (parse_of_node_addr(dev_dir, &parsed)) base = parsed;
    }

    size_t len = 0;
    uint8_t *data = read_all_bounded(path, MAX_QFPROM_REGION_BYTES, &len);
    if (!data || len < 4u) {
        free(data);
        return false;
    }
    return qfprom_add_region(store, base, data, len);
}

static bool qfprom_read32(const QfpromStore *store, uint64_t addr, uint32_t *out) {
    for (size_t i = 0; i < store->count; i++) {
        uint64_t base = store->regions[i].base;
        size_t len = store->regions[i].len;
        if (addr >= base && addr - base <= len - 4u) {
            *out = rd32(store->regions[i].data + (size_t)(addr - base));
            return true;
        }
    }
    return false;
}

static const uint8_t *elf_ptr(const ElfView *ev, uint64_t va, size_t need) {
    for (size_t i = 0; i < ev->nsegs; i++) {
        uint64_t s = ev->segs[i].vaddr;
        uint64_t sz = ev->segs[i].filesz;
        if (va >= s && va - s <= sz && need <= sz - (va - s)) {
            size_t off = ev->segs[i].file_off + (size_t)(va - s);
            if (off <= ev->len && need <= ev->len - off) {
                return ev->buf + off;
            }
        }
    }
    return NULL;
}

static bool elf_r8(const ElfView *ev, uint64_t va, uint8_t *out) {
    const uint8_t *p = elf_ptr(ev, va, 1);
    if (!p) return false;
    *out = *p;
    return true;
}

static bool elf_r16(const ElfView *ev, uint64_t va, uint16_t *out) {
    const uint8_t *p = elf_ptr(ev, va, 2);
    if (!p) return false;
    *out = rd16(p);
    return true;
}

static bool elf_r32(const ElfView *ev, uint64_t va, uint32_t *out) {
    const uint8_t *p = elf_ptr(ev, va, 4);
    if (!p) return false;
    *out = rd32(p);
    return true;
}

static bool elf_rs32(const ElfView *ev, uint64_t va, int32_t *out) {
    const uint8_t *p = elf_ptr(ev, va, 4);
    if (!p) return false;
    *out = rds32(p);
    return true;
}

static bool elf_r64(const ElfView *ev, uint64_t va, uint64_t *out) {
    const uint8_t *p = elf_ptr(ev, va, 8);
    if (!p) return false;
    *out = rd64(p);
    return true;
}

static bool elf_rstr(const ElfView *ev, uint64_t va, char *out, size_t cap) {
    if (cap == 0) return false;
    for (size_t i = 0; i < cap; i++) {
        uint8_t c = 0;
        if (!elf_r8(ev, va + i, &c)) return false;
        out[i] = (char)c;
        if (c == '\0') return true;
        if (c < 0x20 || c > 0x7e) return false;
    }
    out[cap - 1] = '\0';
    return false;
}

static bool parse_elf64_at(const uint8_t *buf, size_t len, size_t base, ElfView *ev) {
    if (base > len || len - base < 64u) return false;
    const uint8_t *hdr = buf + base;
    if (memcmp(hdr, "\x7f""ELF\x02\x01\x01", 7) != 0) return false;
    uint16_t e_machine = rd16(hdr + 18);
    if (e_machine != 183u) return false; /* EM_AARCH64 */
    uint64_t e_phoff = rd64(hdr + 32);
    uint16_t e_phentsize = rd16(hdr + 54);
    uint16_t e_phnum = rd16(hdr + 56);
    if (e_phentsize != 56u || e_phnum == 0 || e_phnum > 128u) return false;
    if (e_phoff > len - base || (uint64_t)e_phnum * 56u > (len - base) - e_phoff) return false;

    ev->buf = buf;
    ev->len = len;
    ev->nsegs = 0;
    for (uint16_t i = 0; i < e_phnum; i++) {
        const uint8_t *ph = hdr + e_phoff + (size_t)i * 56u;
        uint32_t p_type = rd32(ph);
        uint64_t p_offset = rd64(ph + 8);
        uint64_t p_vaddr = rd64(ph + 16);
        uint64_t p_filesz = rd64(ph + 32);
        if (p_type != 1u || p_filesz == 0) continue; /* PT_LOAD */
        if (p_offset > len - base || p_filesz > (len - base) - p_offset) continue;
        if (p_vaddr > UINT64_MAX - p_filesz) continue;
        if (ev->nsegs >= MAX_SEGS) break;
        ev->segs[ev->nsegs].vaddr = p_vaddr;
        ev->segs[ev->nsegs].filesz = p_filesz;
        ev->segs[ev->nsegs].file_off = base + (size_t)p_offset;
        ev->nsegs++;
    }
    return ev->nsegs > 0;
}

static bool is_hex_hash(const char *s) {
    size_t n = strlen(s);
    if (n < 16u || n > 64u) return false;
    for (size_t i = 0; i < n; i++) {
        if (!isxdigit((unsigned char)s[i])) return false;
    }
    return true;
}

static bool check_cpr_root(const ElfView *ev, uint64_t root_va, char hash_out[65]) {
    uint64_t hash_va = 0, vvp_arr = 0, rail_arr = 0, en_arr = 0;
    uint32_t counts = 0;
    if (!elf_r64(ev, root_va + 0x00, &hash_va)) return false;
    if (!elf_r32(ev, root_va + 0x08, &counts)) return false;
    if (!elf_r64(ev, root_va + 0x10, &vvp_arr)) return false;
    if (!elf_r64(ev, root_va + 0x20, &rail_arr)) return false;
    if (!elf_r64(ev, root_va + 0x28, &en_arr)) return false;

    uint8_t rail_cnt = (uint8_t)(counts & 0xffu);
    uint8_t en_cnt = (uint8_t)((counts >> 8) & 0xffu);
    uint8_t ctrl_cnt = (uint8_t)((counts >> 16) & 0xffu);
    if (rail_cnt < 8u || rail_cnt > 32u) return false;
    if (en_cnt < rail_cnt || en_cnt > 64u) return false;
    if (ctrl_cnt < 4u || ctrl_cnt > 32u) return false;

    char hash_buf[65] = {0};
    if (!elf_rstr(ev, hash_va, hash_buf, sizeof(hash_buf))) return false;
    if (!is_hex_hash(hash_buf)) return false;

    bool saw_cx = false, saw_mx = false, saw_ebi = false;
    for (uint8_t i = 0; i < rail_cnt; i++) {
        uint64_t rp = 0, name_va = 0;
        uint32_t rid = 0;
        char rname[24];
        if (!elf_r64(ev, rail_arr + (uint64_t)i * 8u, &rp)) return false;
        if (!elf_r32(ev, rp, &rid)) return false;
        if (!elf_r64(ev, rp + 8u, &name_va)) return false;
        if (!elf_rstr(ev, name_va, rname, sizeof(rname))) return false;
        if (rid == 0x101u && strcmp(rname, "CX") == 0) saw_cx = true;
        if (rid == 0x100u && strcmp(rname, "MX") == 0) saw_mx = true;
        if (rid == 0x104u && strcmp(rname, "VDDA") == 0) saw_ebi = true;
    }
    if (!saw_cx || !saw_mx || !saw_ebi) return false;

    uint64_t ep0 = 0, vp0 = 0;
    if (!elf_r64(ev, en_arr, &ep0) || !elf_r64(ev, vvp_arr, &vp0)) return false;
    uint16_t pmic_step = 0;
    if (!elf_r16(ev, ep0 + 0x20u, &pmic_step) || pmic_step == 0 || pmic_step > 50000u) return false;

    memcpy(hash_out, hash_buf, sizeof(hash_buf));
    return true;
}

static bool find_cpr_elf_and_root(const uint8_t *buf, size_t len, ElfView *ev_out, uint64_t *root_out, char hash_out[65]) {
    for (size_t off = 0; off + 64u <= len; off += 4u) {
        if (buf[off] != 0x7fu || buf[off + 1] != 'E' || buf[off + 2] != 'L' || buf[off + 3] != 'F') continue;
        ElfView ev;
        if (!parse_elf64_at(buf, len, off, &ev)) continue;
        for (size_t s = 0; s < ev.nsegs; s++) {
            uint64_t base_va = ev.segs[s].vaddr;
            uint64_t sz = ev.segs[s].filesz;
            if (sz < 0x38u || base_va > UINT64_MAX - sz || base_va > UINT64_MAX - 7u) continue;
            uint64_t start = (base_va + 7u) & ~7ULL;
            uint64_t end_va = base_va + (sz - 0x38u);
            if (start > end_va) continue;
            for (uint64_t va = start; ; va += 8u) {
                if (check_cpr_root(&ev, va, hash_out)) {
                    *ev_out = ev;
                    *root_out = va;
                    return true;
                }
                if (end_va - va < 8u) break;
            }
        }
    }
    return false;
}

static bool is_valid_rail_name(const char *s) {
    if (!s || !s[0]) return false;
    for (const char *p = s; *p; p++) {
        unsigned char c = (unsigned char)*p;
        if (c <= 0x20 || c > 0x7e || c == '=') return false;
    }
    return true;
}

static bool is_cpr_override_filename(const char *name, size_t nlen) {
    while (nlen > 0u && name[nlen - 1u] == '\0') nlen--;
    if (nlen > 0u && name[0] == '/') {
        name++;
        nlen--;
    }
    if (nlen < 7u || nlen > 48u) return false;
    if (memcmp(name, "cpr", 3) != 0) return false;
    if (memcmp(name + nlen - 4u, ".bin", 4) != 0) return false;
    return nlen == 7u || name[3] == '_';
}

static size_t trim_zero_padded_cpr_bytes(const uint8_t *data, size_t sz, size_t rec_sz) {
    if (rec_sz == 0u || sz < rec_sz) return 0u;
    size_t active = 0u;
    while (active + rec_sz <= sz) {
        bool all_zero = true;
        for (size_t j = 0u; j < rec_sz; j++) {
            if (data[active + j] != 0u) {
                all_zero = false;
                break;
            }
        }
        if (all_zero) {
            for (size_t j = active + rec_sz; j < sz; j++) {
                if (data[j] != 0u) return 0u;
            }
            return active;
        }
        active += rec_sz;
    }
    for (size_t j = active; j < sz; j++) {
        if (data[j] != 0u) return 0u;
    }
    return active;
}

static bool looks_like_cpr_records(const uint8_t *data, size_t sz, size_t rec_sz) {
    if (rec_sz == 0u || sz == 0u || (sz % rec_sz) != 0u) return false;
    size_t count = sz / rec_sz;
    if (count > MAX_OVERRIDES) count = MAX_OVERRIDES;
    for (size_t k = 0; k < count; k++) {
        const uint8_t *rec = data + k * rec_sz;
        uint32_t rid = rd32(rec);
        uint32_t row = rd32(rec + 4u);
        int32_t val = rds32(rec + 8u);
        if (rid < 0x100u || rid > 0x900u) return false;
        if (row == 0u || row > 64u) return false;
        if (val < -500 || val > 500) return false;
    }
    return true;
}

static size_t parse_cpr_bin_overrides(const uint8_t *xcfg, size_t xlen, CprOverride *out, size_t max_out) {
    if (!xcfg || xlen < 32u) return 0;
    for (size_t off = 0; off + 16u <= xlen; off += 4u) {
        if (memcmp(xcfg + off, "CFGL", 4) != 0) continue;
        uint16_t ver = rd16(xcfg + off + 4);
        uint16_t nent = rd16(xcfg + off + 6);
        if (ver != 2u || nent == 0 || nent > 256u) continue;
        size_t rel_pos = 16u;
        for (uint16_t i = 0; i < nent; i++) {
            size_t pos = off + rel_pos;
            if (pos + 28u > xlen) break;
            uint32_t rel = rd32(xcfg + pos);
            uint32_t sz = rd32(xcfg + pos + 4);
            uint32_t nlen = rd32(xcfg + pos + 24);
            if (nlen == 0 || nlen > 256u || pos + 28u + nlen > xlen) break;
            const char *name = (const char *)(xcfg + pos + 28u);
            if (is_cpr_override_filename(name, (size_t)nlen) && sz > 0u) {
                size_t data_off = off + (size_t)rel;
                if (data_off <= xlen && sz <= xlen - data_off) {
                    const uint8_t *data = xcfg + data_off;
                    const uint8_t *rec_data = data;
                    size_t rec_bytes = (size_t)sz;
                    size_t rec_sz = 0;
                    /* BOOT.XBL.3.0 prefixes slot-1 cpr.bin entries with a uint32 byte length. */
                    if (sz >= 20u) {
                        uint32_t chunk_len = rd32(data);
                        if (chunk_len >= 16u && chunk_len <= sz - 4u && (chunk_len % 16u) == 0u &&
                            looks_like_cpr_records(data + 4u, (size_t)chunk_len, 16u)) {
                            rec_data = data + 4u;
                            rec_bytes = (size_t)chunk_len;
                            rec_sz = 16u;
                        }
                    }
                    if (rec_sz == 0u) {
                        size_t trimmed16 = trim_zero_padded_cpr_bytes(data, (size_t)sz, 16u);
                        if (trimmed16 != 0u && looks_like_cpr_records(data, trimmed16, 16u)) {
                            rec_bytes = trimmed16;
                            rec_sz = 16u;
                        } else {
                            size_t trimmed12 = trim_zero_padded_cpr_bytes(data, (size_t)sz, 12u);
                            if (trimmed12 != 0u && looks_like_cpr_records(data, trimmed12, 12u)) {
                                rec_bytes = trimmed12;
                                rec_sz = 12u;
                            }
                        }
                    }
                    if (rec_sz != 0u) {
                        size_t count = rec_bytes / rec_sz;
                        if (count > max_out) count = max_out;
                        for (size_t k = 0; k < count; k++) {
                            const uint8_t *rec = rec_data + k * rec_sz;
                            out[k].rail_id = rd32(rec);
                            out[k].row_1based = rd32(rec + 4u);
                            out[k].val1 = rds32(rec + 8u);
                        }
                        return count;
                    }
                }
            }
            /* CFGL v2: name padded to 8-byte multiple, then next entry aligned to 8 bytes */
            size_t padded_name = ((size_t)nlen + 7u) & ~7u;
            rel_pos = (rel_pos + 28u + padded_name + 7u) & ~7u;
        }
    }
    return 0;
}

static bool decode_fuse(const ElfView *ev, const QfpromStore *qf, uint64_t fuse_va,
                        int32_t step_mul, bool is_signed, int32_t *out) {
    *out = 0;
    if (fuse_va == 0) return true;
    uint16_t cnt = 0;
    uint64_t arr = 0;
    if (!elf_r16(ev, fuse_va + 8u, &cnt)) return false;
    if (cnt == 0) return true;
    if (cnt > 16u || !elf_r64(ev, fuse_va, &arr)) return false;

    uint32_t val = 0;
    uint32_t total_bits = 0;
    for (uint16_t i = 0; i < cnt; i++) {
        uint64_t addr = 0;
        uint32_t shift = 0, mask = 0;
        if (!elf_r64(ev, arr + (uint64_t)i * 16u, &addr)) return false;
        if (!elf_r32(ev, arr + (uint64_t)i * 16u + 8u, &shift)) return false;
        if (!elf_r32(ev, arr + (uint64_t)i * 16u + 12u, &mask)) return false;
        if (shift >= 32u) return false;
        uint32_t word = 0;
        if (!qfprom_read32(qf, addr, &word)) return false;
        uint32_t m = mask >> shift;
        uint32_t bw = 0;
        while (m > 0u) {
            bw++;
            m >>= 1u;
        }
        if (bw == 0u || total_bits + bw > 31u) return false;
        uint32_t bits = (word & mask) >> shift;
        val = (val << bw) | bits;
        total_bits += bw;
    }

    if (is_signed && total_bits > 0u) {
        uint32_t mb = total_bits - 1u;
        uint32_t mag = val & ((1u << mb) - 1u);
        int32_t res = (int32_t)mag * step_mul;
        if ((val >> mb) & 1u) res = -res;
        *out = res;
    } else {
        uint32_t mask = (total_bits >= 32u) ? 0xffffffffu : ((1u << total_bits) - 1u);
        *out = (int32_t)(val & mask) * step_mul;
    }
    return true;
}

static bool get_margin_adj(const ElfView *ev, uint32_t cpr_rev, uint32_t foundry,
                           uint64_t margins_va, MarginAdj *out) {
    if (margins_va == 0) return false;
    uint8_t cnt = 0;
    uint64_t arr = 0;
    if (!elf_r8(ev, margins_va, &cnt) || cnt == 0 || !elf_r64(ev, margins_va + 8u, &arr)) {
        return false;
    }

    /* Match Qualcomm cpr_utils_get_margin_adj:
     * 1) Try exact (foundry, cpr_rev).
     * 2) If not found, compute fallback foundry = fmax of the last entry matching cpr_rev
     *    (required for SM8845 Molokai where all margin rows use fmin=1, fmax=1).
     */
    uint32_t target_foundry = foundry;
    bool foundry_ok = false;
    uint32_t fallback_foundry = 0u;
    bool has_rev_match = false;
    for (uint8_t i = 0; i < cnt; i++) {
        uint64_t e = arr + (uint64_t)i * 24u;
        uint8_t rmin = 0, rmax = 0, fmin = 0, fmax = 0;
        if (!elf_r8(ev, e + 0, &rmin) || !elf_r8(ev, e + 1, &rmax) ||
            !elf_r8(ev, e + 2, &fmin) || !elf_r8(ev, e + 3, &fmax)) {
            return false;
        }
        if (cpr_rev >= rmin && cpr_rev <= rmax) {
            has_rev_match = true;
            fallback_foundry = fmax;
            if (foundry >= fmin && foundry <= fmax) {
                foundry_ok = true;
            }
        }
    }
    if (!has_rev_match) return false;
    if (!foundry_ok) target_foundry = fallback_foundry;

    for (uint8_t i = 0; i < cnt; i++) {
        uint64_t e = arr + (uint64_t)i * 24u;
        uint8_t rmin = 0, rmax = 0, fmin = 0, fmax = 0;
        if (!elf_r8(ev, e + 0, &rmin) || !elf_r8(ev, e + 1, &rmax) ||
            !elf_r8(ev, e + 2, &fmin) || !elf_r8(ev, e + 3, &fmax)) {
            return false;
        }
        if (target_foundry >= fmin && target_foundry <= fmax && cpr_rev >= rmin && cpr_rev <= rmax) {
            if (!elf_rs32(ev, e + 4, &out->open_margin) ||
                !elf_rs32(ev, e + 8, &out->closed_margin) ||
                !elf_rs32(ev, e + 12, &out->aging_deduct) ||
                !elf_rs32(ev, e + 16, &out->slt_margin) ||
                !elf_rs32(ev, e + 20, &out->max_floor_to_ceil)) {
                return false;
            }
            return true;
        }
    }
    return false;
}

static bool version_matches(const ElfView *ev, uint64_t ver_va, uint32_t chip_ver) {
    uint32_t min_v = 0, max_v = 0;
    if (!elf_r32(ev, ver_va + 4u, &min_v) || !elf_r32(ev, ver_va + 8u, &max_v)) return false;
    return chip_ver >= min_v && chip_ver <= max_v;
}

static int32_t lookup_override(const CprOverride *ovs, size_t novs, uint32_t rid, uint32_t row_1based) {
    for (size_t i = 0; i < novs; i++) {
        if (ovs[i].rail_id == rid && ovs[i].row_1based == row_1based) {
            return ovs[i].val1;
        }
    }
    return 0;
}

static uint32_t round_up_step(uint32_t val, uint32_t step) {
    if (step == 0u) return val;
    uint64_t rem = (uint64_t)val % (uint64_t)step;
    uint64_t rounded = rem ? ((uint64_t)val + ((uint64_t)step - rem)) : (uint64_t)val;
    return rounded > UINT32_MAX ? UINT32_MAX : (uint32_t)rounded;
}

static uint32_t read_sysfs_foundry_id(void) {
    FILE *f = fopen("/sys/devices/soc0/foundry_id", "r");
    if (!f) return 0u;
    unsigned long val = 0;
    int ok = fscanf(f, "%lu", &val) == 1;
    fclose(f);
    return (ok && val <= 0xffffu) ? (uint32_t)val : 0u;
}

/* Standard Qualcomm VLVM level mapping extracted from Pakala (SM8750/SM8750P),
 * Kaanapali/Molokai (SM8850/SM8845) CPRDxe tables, and Hawi/Maili (SM8975/SM8950)
 * BOOT.XBL.3.0 + AOP ARC tables. Synthetic intermediate codes 51, 54, 76 distinguish
 * sub-corners inserted in BOOT.MXF.2.5.3; v300 maps all 49 mode indices (0..48).
 */
static uint32_t corner_to_vlvl(uint32_t corner, int engine_ver) {
    static const uint16_t pakala_map[] = {
        0, 16, 48, 50, 52, 56, 60, 64, 72, 80, 96, 128, 144, 192, 224,
        256, 288, 320, 336, 384, 400, 416, 432, 448, 452, 456, 464, 480
    };
    static const uint16_t kaanapali_map[] = {
        0, 16, 48, 50, 51, 52, 54, 56, 60, 64, 72, 76, 80, 96, 128, 144,
        192, 224, 256, 288, 320, 336, 384, 400, 416, 432, 448, 452, 456, 464, 480
    };
    static const uint16_t hawi_map[] = {
        0,   16,  48,  49,  50,  51,  52,  53,  54,  55,
        56,  58,  59,  60,  64,  72,  76,  80,  96,  128,
        144, 145, 146, 192, 224, 225, 256, 288, 289, 320,
        336, 352, 384, 400, 416, 417, 418, 419, 432, 448,
        449, 450, 451, 452, 456, 457, 458, 464, 480
    };
    if (engine_ver >= 300) {
        if (corner < sizeof(hawi_map) / sizeof(hawi_map[0])) {
            return hawi_map[corner];
        }
        return 0u;
    }
    if (engine_ver >= 253) {
        if (corner < sizeof(kaanapali_map) / sizeof(kaanapali_map[0])) {
            return kaanapali_map[corner];
        }
        return 0u;
    }
    if (corner < sizeof(pakala_map) / sizeof(pakala_map[0])) {
        return pakala_map[corner];
    }
    return 0u;
}

static bool detect_v253_engine(const ElfView *ev, uint64_t vvp_arr, uint8_t rail_cnt, uint32_t chip_ver) {
    for (uint8_t i = 0; i < rail_cnt; i++) {
        uint64_t p = 0, vlst = 0;
        uint32_t rid = 0, vcnt = 0;
        if (!elf_r64(ev, vvp_arr + (uint64_t)i * 8u, &p) || !elf_r32(ev, p, &rid) ||
            !elf_r32(ev, p + 4u, &vcnt) || vcnt == 0u || vcnt > 8u || !elf_r64(ev, p + 8u, &vlst)) {
            continue;
        }
        uint64_t vp = 0;
        for (uint32_t j = 0; j < vcnt; j++) {
            uint64_t ver_va = 0, cand_vp = 0;
            if (elf_r64(ev, vlst + (uint64_t)j * 16u, &ver_va) &&
                elf_r64(ev, vlst + (uint64_t)j * 16u + 8u, &cand_vp)) {
                vp = cand_vp;
                if (version_matches(ev, ver_va, chip_ver)) break;
            }
        }
        if (!vp) continue;
        uint8_t nmodes = 0;
        uint64_t modes_id_arr = 0, modes_data = 0;
        if (!elf_r8(ev, vp, &nmodes) || nmodes == 0u || nmodes > MAX_MODES ||
            !elf_r64(ev, vp + 0x08u, &modes_id_arr) || !elf_r64(ev, vp + 0x20u, &modes_data)) {
            continue;
        }
        if (rid == 0x104u && nmodes >= 2u) {
            uint32_t c1 = 0;
            if (elf_r32(ev, modes_id_arr + 4u, &c1) && c1 == 9u) {
                return true;
            }
        }
        for (uint8_t m = 0; m < nmodes; m++) {
            uint64_t fv = 0, vptr = 0, qptr = 0;
            if (elf_r64(ev, modes_data + (uint64_t)m * 0x38u + 0x10u, &fv) && fv != 0u &&
                elf_r64(ev, fv, &vptr) && vptr != 0u &&
                elf_r64(ev, fv + 8u, &qptr) && qptr != 0u) {
                return true;
            }
        }
    }
    return false;
}

static bool compute_rail_table(const ElfView *ev, const QfpromStore *qf,
                               const CprOverride *ovs, size_t novs,
                               bool is_v253, uint32_t foundry_id,
                               uint32_t rid, uint64_t ep, uint64_t vp, uint64_t aging_ptr,
                               bool key7, uint32_t *out_hi, uint32_t *out_lo,
                               int32_t *out_slt, uint32_t *out_corners, uint8_t *out_nmodes,
                               uint32_t *out_rev) {
    uint32_t func_id = 0, fuse_step = 0;
    uint16_t pmic_step = 0;
    uint8_t nmodes = 0;
    uint64_t modes_id_arr = 0, modes_data = 0;
    if (!elf_r32(ev, ep + 4u, &func_id) ||
        !elf_r16(ev, ep + 0x20u, &pmic_step) ||
        !elf_r32(ev, ep + 0x24u, &fuse_step) ||
        !elf_r8(ev, vp, &nmodes) ||
        !elf_r64(ev, vp + 0x08u, &modes_id_arr) ||
        !elf_r64(ev, vp + 0x20u, &modes_data)) {
        return false;
    }
    if (nmodes == 0u || nmodes > MAX_MODES || pmic_step == 0u) return false;

    int32_t rev_i = 0;
    if (!decode_fuse(ev, qf, ep + 0x10u, 1, false, &rev_i)) return false;
    uint32_t rev = (uint32_t)rev_i;
    *out_rev = rev;

    bool apply_aging_deduct = false;
    if (is_v253) {
        /* BOOT.MXF.2.5.3 folds aging_deduct into open_margin unconditionally during cpr_rail_init */
        apply_aging_deduct = true;
    } else if (aging_ptr != 0u) {
        uint8_t ag_rev = 0;
        if (elf_r8(ev, aging_ptr, &ag_rev) && rev >= ag_rev) {
            apply_aging_deduct = true;
        }
    }

    int64_t st_hi[MAX_MODES][MAX_SUBROWS];
    int64_t st_lo[MAX_MODES][MAX_SUBROWS];
    uint32_t sub_freq[MAX_MODES][MAX_SUBROWS];
    uint8_t nsubs[MAX_MODES];
    bool has_volt_fuse[MAX_MODES];
    bool has_off_fuse[MAX_MODES];
    bool has_adj_mode[MAX_MODES];
    bool margin_baked[MAX_MODES];
    MarginAdj mode_adj[MAX_MODES];
    int64_t eff_open_margin[MAX_MODES];
    bool has_quot_fuses = false;

    memset(st_hi, 0, sizeof(st_hi));
    memset(st_lo, 0, sizeof(st_lo));
    memset(sub_freq, 0, sizeof(sub_freq));
    memset(has_off_fuse, 0, sizeof(has_off_fuse));
    memset(has_adj_mode, 0, sizeof(has_adj_mode));
    memset(margin_baked, 0, sizeof(margin_baked));
    memset(mode_adj, 0, sizeof(mode_adj));
    memset(eff_open_margin, 0, sizeof(eff_open_margin));

    for (uint8_t m = 0; m < nmodes; m++) {
        uint64_t md = modes_data + (uint64_t)m * 0x38u;
        uint64_t margins_va = 0, fv = 0, sub_arr = 0;
        uint64_t vptr = 0, qptr = 0, optr = 0;
        if (!elf_r32(ev, modes_id_arr + (uint64_t)m * 4u, &out_corners[m]) ||
            !elf_r64(ev, md + 8u, &margins_va) ||
            !elf_r64(ev, md + 0x10u, &fv) ||
            !elf_r8(ev, md + 0x28u, &nsubs[m]) ||
            !elf_r64(ev, md + 0x30u, &sub_arr)) {
            return false;
        }
        if (nsubs[m] == 0u || nsubs[m] > MAX_SUBROWS) return false;
        for (uint8_t s = 0; s < nsubs[m]; s++) {
            if (!elf_r32(ev, sub_arr + (uint64_t)s * 16u + 4u, &sub_freq[m][s])) {
                return false;
            }
        }
        if (fv != 0u && elf_r64(ev, fv, &vptr) && vptr != 0u) {
            has_volt_fuse[m] = true;
            if (elf_r64(ev, fv + 8u, &qptr) && qptr != 0u) {
                has_quot_fuses = true;
            }
        } else {
            has_volt_fuse[m] = false;
        }
        if (fv != 0u && elf_r64(ev, fv + 0x20u, &optr) && optr != 0u) {
            has_off_fuse[m] = true;
        }
        has_adj_mode[m] = get_margin_adj(ev, rev, foundry_id, margins_va, &mode_adj[m]);
        if (has_adj_mode[m]) {
            eff_open_margin[m] = (int64_t)mode_adj[m].open_margin
                + (apply_aging_deduct ? (int64_t)mode_adj[m].aging_deduct : 0LL)
                + (key7 ? (int64_t)mode_adj[m].slt_margin : 0LL);
            out_slt[m] = mode_adj[m].slt_margin;
        } else {
            eff_open_margin[m] = 0;
            out_slt[m] = 0;
        }
    }

    /* Pass 1: descending open-loop/floor from fused modes */
    int64_t cur_hi = 0, cur_lo = 0;
    bool have_cur = false;
    for (int m = (int)nmodes - 1; m >= 0; m--) {
        uint64_t md = modes_data + (uint64_t)m * 0x38u;
        uint32_t vref = 0;
        uint64_t fv = 0, sub_arr = 0;
        if (!elf_r32(ev, md, &vref) ||
            !elf_r64(ev, md + 0x10u, &fv) || !elf_r64(ev, md + 0x30u, &sub_arr)) {
            return false;
        }
        if (!have_cur) {
            uint64_t last_sub = sub_arr + (uint64_t)(nsubs[m] - 1u) * 16u;
            uint32_t cl = 0, fl = 0;
            if (!elf_r32(ev, last_sub + 8u, &cl) || !elf_r32(ev, last_sub + 12u, &fl)) return false;
            cur_hi = (int64_t)cl;
            cur_lo = (int64_t)fl;
            have_cur = true;
        }
        if (has_volt_fuse[m]) {
            uint64_t volt_fuse_va = 0;
            int32_t steps = 0;
            if (!elf_r64(ev, fv, &volt_fuse_va) ||
                !decode_fuse(ev, qf, volt_fuse_va, 1, true, &steps)) {
                return false;
            }
            cur_hi = (int64_t)vref + (int64_t)fuse_step * (int64_t)steps;
            if (has_adj_mode[m]) {
                cur_lo = cur_hi - (int64_t)mode_adj[m].max_floor_to_ceil;
            } else {
                cur_lo = cur_hi;
            }
        } else if (is_v253 && has_off_fuse[m]) {
            /* BOOT.MXF.2.5.3: unfused mode with secondary offset fuse resets open-loop base to vref */
            cur_hi = (int64_t)vref;
            cur_lo = has_adj_mode[m] ? (cur_hi - (int64_t)mode_adj[m].max_floor_to_ceil) : cur_hi;
        }
        for (uint8_t s = 0; s < nsubs[m]; s++) {
            st_hi[m][s] = cur_hi;
            st_lo[m][s] = cur_lo;
        }
    }

    /* Pass 2: linear interpolation (percentage or frequency-based when quot fuses are present) */
    for (uint8_t m = 0; m < nmodes; m++) {
        uint64_t md = modes_data + (uint64_t)m * 0x38u;
        uint64_t sub_arr = 0;
        if (!elf_r64(ev, md + 0x30u, &sub_arr)) return false;
        if (is_v253 && has_volt_fuse[m]) continue;

        int hi = (int)m + 1;
        while (hi < (int)nmodes && !has_volt_fuse[hi]) hi++;
        int lo = (int)m - 1;
        while (lo >= 0 && !has_volt_fuse[lo]) lo--;
        if (hi >= (int)nmodes || lo < 0) continue;

        for (uint8_t s = 0; s < nsubs[m]; s++) {
            uint32_t interp = 0;
            if (!elf_r32(ev, sub_arr + (uint64_t)s * 16u, &interp)) return false;
            uint8_t sh = (s < nsubs[hi]) ? s : (uint8_t)(nsubs[hi] - 1u);
            uint8_t sl = (s < nsubs[lo]) ? s : (uint8_t)(nsubs[lo] - 1u);

            if (has_quot_fuses) {
                /* BOOT.MXF.2.5.3 CX/GFX path: pre-add anchor open_margin (incl. aging + Key 7 SLT) */
                int64_t hi_v = st_hi[hi][sh];
                int64_t hi_lo_v = st_lo[hi][sh];
                int64_t lo_v = st_hi[lo][sl];
                int64_t lo_lo_v = st_lo[lo][sl];
                bool baked = false;
                if (has_adj_mode[hi] || has_adj_mode[lo]) {
                    if (has_adj_mode[hi]) {
                        hi_v += eff_open_margin[hi];
                        hi_lo_v += eff_open_margin[hi];
                    }
                    if (has_adj_mode[lo]) {
                        lo_v += eff_open_margin[lo];
                        lo_lo_v += eff_open_margin[lo];
                    }
                    baked = true;
                    if (!has_adj_mode[m] && (mode_adj[hi].slt_margin != 0 || mode_adj[lo].slt_margin != 0)) {
                        int32_t slt_hi = mode_adj[hi].slt_margin;
                        int32_t slt_lo = mode_adj[lo].slt_margin;
                        out_slt[m] = (slt_hi < slt_lo) ? slt_hi : slt_lo;
                    }
                }
                if (interp != 0u) {
                    int64_t dh = (hi_v - lo_v) * (int64_t)interp;
                    int64_t dl = (hi_lo_v - lo_lo_v) * (int64_t)interp;
                    st_hi[m][s] = lo_v + (dh / 100LL);
                    st_lo[m][s] = lo_lo_v + (dl / 100LL);
                    if (baked && s == nsubs[m] - 1u) margin_baked[m] = true;
                } else {
                    /* Frequency-based interpolation (SM8845/SM8850 GFX) */
                    uint32_t f_hi = sub_freq[hi][sh];
                    uint32_t f_lo = sub_freq[lo][sl];
                    uint32_t f_cur = sub_freq[m][s];
                    if (f_hi > f_lo) {
                        int64_t slope_x100 = ((hi_v - lo_v) * 100LL) / (int64_t)(f_hi - f_lo);
                        int64_t df = (f_hi >= f_cur) ? (int64_t)(f_hi - f_cur) : 0LL;
                        int64_t drop = (df * slope_x100) / 100LL;
                        st_hi[m][s] = hi_v - drop;
                        st_lo[m][s] = hi_lo_v - drop;
                        if (baked && s == nsubs[m] - 1u) margin_baked[m] = true;
                    }
                }
            } else if (is_v253 || interp != 0u) {
                int64_t dh = (st_hi[hi][sh] - st_hi[lo][sl]) * (int64_t)interp;
                int64_t dl = (st_lo[hi][sh] - st_lo[lo][sl]) * (int64_t)interp;
                st_hi[m][s] = st_hi[lo][sl] + (dh / 100LL);
                st_lo[m][s] = st_lo[lo][sl] + (dl / 100LL);
            }
        }
    }

    /* Pass 3: secondary offset fuse (+0x20) */
    for (int m = (int)nmodes - 1; m >= 0; m--) {
        uint64_t md = modes_data + (uint64_t)m * 0x38u;
        uint64_t fv = 0, off_fuse_va = 0;
        if (!elf_r64(ev, md + 0x10u, &fv)) return false;
        if (fv != 0u && elf_r64(ev, fv + 0x20u, &off_fuse_va) && off_fuse_va != 0u) {
            int32_t off_steps = 0;
            if (!decode_fuse(ev, qf, off_fuse_va, 1, true, &off_steps)) return false;
            if (off_steps != 0) {
                for (uint8_t s = 0; s < nsubs[m]; s++) {
                    st_hi[m][s] += (int64_t)fuse_step * (int64_t)off_steps;
                    if (has_adj_mode[m] && mode_adj[m].max_floor_to_ceil != 0) {
                        st_lo[m][s] = st_hi[m][s] - (int64_t)mode_adj[m].max_floor_to_ceil;
                    } else if (is_v253) {
                        st_lo[m][s] = st_hi[m][s];
                    }
                }
            }
        }
    }

    /* Pass 4: margins + /cpr*.bin + clamp + PMIC step ceiling round */
    for (uint8_t m = 0; m < nmodes; m++) {
        uint64_t md = modes_data + (uint64_t)m * 0x38u;
        uint64_t sub_arr = 0;
        if (!elf_r64(ev, md + 0x30u, &sub_arr)) return false;
        int64_t om = margin_baked[m] ? 0LL : eff_open_margin[m];
        int64_t ov_uv = (int64_t)lookup_override(ovs, novs, rid, (uint32_t)m + 1u) * 1000LL;
        uint8_t last_s = nsubs[m] - 1u;
        uint32_t cl = 0, fl = 0;
        if (!elf_r32(ev, sub_arr + (uint64_t)last_s * 16u + 8u, &cl) ||
            !elf_r32(ev, sub_arr + (uint64_t)last_s * 16u + 12u, &fl)) {
            return false;
        }
        int64_t v0 = st_hi[m][last_s] + om + ov_uv;
        int64_t v1 = st_lo[m][last_s] + om + ov_uv;
        if (v0 < (int64_t)fl) v0 = fl;
        if (v0 > (int64_t)cl) v0 = cl;
        if (v1 < (int64_t)fl) v1 = fl;
        if (v1 > (int64_t)cl) v1 = cl;
        if (v1 > v0) v1 = v0;
        uint32_t u0 = round_up_step((uint32_t)v0, pmic_step);
        uint32_t u1 = round_up_step((uint32_t)v1, pmic_step);
        if (func_id != 2u && func_id != 4u) u1 = u0;
        out_hi[m] = u0 / 1000u;
        out_lo[m] = u1 / 1000u;
    }

    *out_nmodes = nmodes;
    return true;
}

/* Preferred display order: EBI first (highest impact), then GPU, SoC bus/mem, media/AI, modem/LPI */
static const uint32_t RAIL_DISPLAY_ORDER[] = {
    0x104u, 0x103u, 0x10au, 0x112u, 0x101u, 0x100u, 0x107u,
    0x106u, 0x10bu, 0x108u, 0x109u, 0x102u, 0x401u, 0x400u
};

/* ---------- BOOT.XBL.3.0 ("80dp" serialized vplan_mini + vplan) engine ---------- */

typedef struct {
    const uint8_t *p;
    size_t len;
    size_t pos;
} BufReader;

static bool br_need(const BufReader *r, size_t n) {
    return r->pos <= r->len && n <= r->len - r->pos;
}

static bool br_u8(BufReader *r, uint8_t *out) {
    if (!br_need(r, 1u)) return false;
    *out = r->p[r->pos++];
    return true;
}

static bool br_u16(BufReader *r, uint16_t *out) {
    if (!br_need(r, 2u)) return false;
    *out = rd16(r->p + r->pos);
    r->pos += 2u;
    return true;
}

static bool br_u32(BufReader *r, uint32_t *out) {
    if (!br_need(r, 4u)) return false;
    *out = rd32(r->p + r->pos);
    r->pos += 4u;
    return true;
}

static bool br_s32(BufReader *r, int32_t *out) {
    if (!br_need(r, 4u)) return false;
    *out = rds32(r->p + r->pos);
    r->pos += 4u;
    return true;
}

static bool br_skip(BufReader *r, size_t n) {
    if (!br_need(r, n)) return false;
    r->pos += n;
    return true;
}

typedef struct {
    uint64_t addr;
    uint32_t shift;
    uint32_t mask;
} FusePart;

typedef struct {
    uint16_t count;
    FusePart parts[MAX_FUSE_PARTS];
} FuseList;

typedef struct {
    uint8_t rmin;
    uint8_t rmax;
    uint8_t fmin;
    uint8_t fmax;
    MarginAdj adj;
} MarginRow;

typedef struct {
    uint32_t interp;
    uint32_t freq;
    uint32_t ceil_uv;
    uint32_t floor_uv;
} SubMode;

typedef struct {
    uint32_t corner;
    uint32_t fref;
    uint8_t nmargins;
    MarginRow margins[MAX_MARGINS];
    bool has_fuse[5];
    FuseList fuses[5];
    uint8_t nsubs;
    SubMode subs[MAX_SUBROWS];
} V300Mode;

typedef struct {
    uint32_t rail_id;
    char name[52];
    bool has_vp;
    bool has_en;
    bool has_aging;
    uint32_t func_id;
    uint16_t pmic_step;
    uint32_t fuse_step;
    FuseList rev_fuses;
    uint8_t nmodes;
    V300Mode modes[MAX_MODES];
} V300Rail;

typedef struct {
    V300Rail *rails;
    size_t count;
    uint32_t crc_mini;
    uint32_t crc_full;
} V300RailSet;

static bool decode_fuse_list(const QfpromStore *qf, const FuseList *fl,
                             int32_t step_mul, bool is_signed, int32_t *out) {
    *out = 0;
    if (!fl || fl->count == 0u) return true;
    uint32_t val = 0;
    uint32_t total_bits = 0;
    for (uint16_t i = 0; i < fl->count; i++) {
        uint64_t addr = fl->parts[i].addr;
        uint32_t shift = fl->parts[i].shift;
        uint32_t mask = fl->parts[i].mask;
        if (shift >= 32u) return false;
        uint32_t word = 0;
        if (!qfprom_read32(qf, addr, &word)) return false;
        uint32_t m = mask >> shift;
        uint32_t bw = 0;
        while (m > 0u) {
            bw++;
            m >>= 1u;
        }
        if (bw == 0u || total_bits + bw > 31u) return false;
        uint32_t bits = (word & mask) >> shift;
        val = (val << bw) | bits;
        total_bits += bw;
    }
    if (is_signed && total_bits > 0u) {
        uint32_t mb = total_bits - 1u;
        uint32_t mag = val & ((1u << mb) - 1u);
        int32_t res = (int32_t)mag * step_mul;
        if ((val >> mb) & 1u) res = -res;
        *out = res;
    } else {
        uint32_t mask = (total_bits >= 32u) ? 0xffffffffu : ((1u << total_bits) - 1u);
        *out = (int32_t)(val & mask) * step_mul;
    }
    return true;
}

static bool select_margin_row(const MarginRow *rows, uint8_t cnt,
                              uint32_t cpr_rev, uint32_t foundry, MarginAdj *out) {
    if (!rows || cnt == 0u) return false;
    uint32_t target_foundry = foundry;
    bool foundry_ok = false;
    uint32_t fallback_foundry = 0u;
    bool has_rev_match = false;
    for (uint8_t i = 0; i < cnt; i++) {
        if (cpr_rev >= rows[i].rmin && cpr_rev <= rows[i].rmax) {
            has_rev_match = true;
            fallback_foundry = rows[i].fmax;
            if (foundry >= rows[i].fmin && foundry <= rows[i].fmax) {
                foundry_ok = true;
            }
        }
    }
    if (!has_rev_match) return false;
    if (!foundry_ok) target_foundry = fallback_foundry;

    for (uint8_t i = 0; i < cnt; i++) {
        if (target_foundry >= rows[i].fmin && target_foundry <= rows[i].fmax &&
            cpr_rev >= rows[i].rmin && cpr_rev <= rows[i].rmax) {
            *out = rows[i].adj;
            return true;
        }
    }
    return false;
}

static bool br_read_fuse_parts(BufReader *r, uint16_t cnt, FuseList *out) {
    if (out) out->count = 0;
    if (cnt > MAX_FUSE_PARTS) return false;
    for (uint16_t i = 0; i < cnt; i++) {
        uint32_t addr = 0, shift = 0, mask = 0;
        if (!br_u32(r, &addr) || !br_u32(r, &shift) || !br_u32(r, &mask)) return false;
        if (out) {
            out->parts[i].addr = (uint64_t)addr;
            out->parts[i].shift = shift;
            out->parts[i].mask = mask;
        }
    }
    if (out) out->count = cnt;
    return true;
}

static bool parse_v300_vp_variant(const uint8_t *buf, size_t len, V300Rail *rail) {
    BufReader r = {buf, len, 0};
    /* Header: u16 sz + u16 pad + 12-byte version (foundry, min_rev, max_rev) */
    if (!br_skip(&r, 16u)) return false;
    uint8_t vp_hdr[5];
    for (int i = 0; i < 5; i++) {
        if (!br_u8(&r, &vp_hdr[i])) return false;
    }
    uint8_t nmodes = vp_hdr[0];
    if (nmodes == 0u || nmodes > MAX_MODES) return false;
    uint8_t corners[MAX_MODES];
    for (uint8_t m = 0; m < nmodes; m++) {
        if (!br_u8(&r, &corners[m])) return false;
    }
    if (vp_hdr[2] == 1u && !br_skip(&r, 5u)) return false;
    if (vp_hdr[3] == 1u) {
        uint8_t pad = 0, kvcnt = 0;
        if (!br_u8(&r, &pad) || !br_u8(&r, &kvcnt)) return false;
        if (!br_skip(&r, (size_t)kvcnt * 3u)) return false;
    }
    if (vp_hdr[4] != 1u) return false;

    memset(rail->modes, 0, sizeof(rail->modes));
    rail->nmodes = nmodes;
    for (uint8_t m = 0; m < nmodes; m++) {
        V300Mode *md = &rail->modes[m];
        md->corner = corners[m];
        uint8_t mhdr[17];
        for (int i = 0; i < 17; i++) {
            if (!br_u8(&r, &mhdr[i])) return false;
        }
        md->fref = rd32(mhdr);
        uint8_t has_margins = mhdr[4];
        uint8_t has_fuses = mhdr[5];
        uint8_t has_quot = mhdr[14];
        uint8_t nsubs = mhdr[15];
        uint8_t has_submodes = mhdr[16];

        if (has_margins == 1u) {
            uint8_t mcnt = 0, pad = 0;
            if (!br_u8(&r, &mcnt) || !br_u8(&r, &pad)) return false;
            for (uint8_t k = 0; k < mcnt; k++) {
                uint8_t rmin = 0, rmax = 0, fnd = 0;
                int32_t om = 0, cm = 0, ftc = 0, age = 0, slt = 0;
                if (!br_u8(&r, &rmin) || !br_u8(&r, &rmax) || !br_u8(&r, &fnd) ||
                    !br_s32(&r, &om) || !br_s32(&r, &cm) || !br_s32(&r, &ftc) ||
                    !br_s32(&r, &age) || !br_s32(&r, &slt)) {
                    return false;
                }
                if (md->nmargins < MAX_MARGINS) {
                    MarginRow *row = &md->margins[md->nmargins++];
                    row->rmin = rmin;
                    row->rmax = rmax;
                    row->fmin = fnd;
                    row->fmax = fnd;
                    row->adj.open_margin = om;
                    row->adj.closed_margin = cm;
                    row->adj.max_floor_to_ceil = ftc;
                    row->adj.aging_deduct = age;
                    row->adj.slt_margin = slt;
                }
            }
        }
        if (has_fuses == 1u) {
            uint8_t ff[5];
            for (int fi = 0; fi < 5; fi++) {
                if (!br_u8(&r, &ff[fi])) return false;
            }
            for (int fi = 0; fi < 5; fi++) {
                if (ff[fi] == 1u) {
                    uint16_t fcnt = 0;
                    uint8_t fpad = 0;
                    if (!br_u16(&r, &fcnt) || !br_u8(&r, &fpad)) return false;
                    if (!br_read_fuse_parts(&r, fcnt, &md->fuses[fi])) return false;
                    md->has_fuse[fi] = (fcnt > 0u);
                }
            }
        }
        if (has_quot == 1u) {
            uint8_t pad = 0, qcnt = 0;
            if (!br_u8(&r, &pad) || !br_u8(&r, &qcnt)) return false;
            for (uint8_t q = 0; q < qcnt; q++) {
                uint8_t qsub = 0;
                if (!br_u8(&r, &qsub)) return false;
                if (!br_skip(&r, 3u + (size_t)qsub * 3u)) return false;
            }
        }
        if (has_submodes == 1u) {
            if (nsubs == 0u || nsubs > MAX_SUBROWS) return false;
            md->nsubs = nsubs;
            for (uint8_t s = 0; s < nsubs; s++) {
                if (!br_u32(&r, &md->subs[s].interp) ||
                    !br_u32(&r, &md->subs[s].freq) ||
                    !br_u32(&r, &md->subs[s].ceil_uv) ||
                    !br_u32(&r, &md->subs[s].floor_uv)) {
                    return false;
                }
            }
        } else {
            return false;
        }
    }
    return r.pos == r.len;
}

static bool parse_v300_rail_entry(const uint8_t *buf, size_t len, uint32_t chip_ver, V300Rail *rail) {
    memset(rail, 0, sizeof(*rail));
    BufReader r = {buf, len, 0};
    if (!br_skip(&r, 0x1eu)) return false;
    uint8_t flags[8];
    for (int i = 0; i < 8; i++) {
        if (!br_u8(&r, &flags[i])) return false;
    }

    if (flags[3] == 1u) {
        uint32_t rid = 0;
        uint8_t num_vp = 0, vp_en = 0, num_aging = 0, aging_en = 0;
        if (!br_u32(&r, &rid) || !br_u8(&r, &num_vp) || !br_u8(&r, &vp_en) ||
            !br_u8(&r, &num_aging) || !br_u8(&r, &aging_en)) {
            return false;
        }
        rail->rail_id = rid;
        const uint8_t *chosen_vp = NULL;
        size_t chosen_vp_len = 0;
        for (uint8_t vi = 0; vi < num_vp; vi++) {
            if (!br_need(&r, 16u)) return false;
            uint16_t sz = rd16(r.p + r.pos);
            if (sz < 16u || !br_need(&r, (size_t)sz)) return false;
            const uint8_t *vp_ptr = r.p + r.pos;
            uint32_t min_rev = rd32(vp_ptr + 8u);
            uint32_t max_rev = rd32(vp_ptr + 12u);
            if (!chosen_vp && chip_ver >= min_rev && chip_ver <= max_rev) {
                chosen_vp = vp_ptr;
                chosen_vp_len = (size_t)sz;
            }
            r.pos += (size_t)sz;
        }
        if (vp_en == 1u && chosen_vp != NULL) {
            if (!parse_v300_vp_variant(chosen_vp, chosen_vp_len, rail)) return false;
            rail->has_vp = true;
        }
        if (aging_en == 1u) {
            rail->has_aging = (num_aging > 0u);
            for (uint8_t ai = 0; ai < num_aging; ai++) {
                if (!br_need(&r, 2u)) return false;
                uint16_t sz_a = rd16(r.p + r.pos);
                if (sz_a < 2u || !br_skip(&r, (size_t)sz_a)) return false;
            }
        }
    }

    if (flags[4] == 1u) {
        for (uint8_t hi = 0; hi < flags[2]; hi++) {
            if (!br_need(&r, 2u)) return false;
            uint16_t sz_h = rd16(r.p + r.pos);
            if (sz_h < 2u || !br_skip(&r, (size_t)sz_h)) return false;
        }
    }

    if (flags[5] == 1u) {
        uint8_t rhdr[12];
        for (int i = 0; i < 12; i++) {
            if (!br_u8(&r, &rhdr[i])) return false;
        }
        if (rhdr[6] == 1u) {
            if (!br_need(&r, 50u)) return false;
            memcpy(rail->name, r.p + r.pos, 50u);
            rail->name[50] = '\0';
            r.pos += 50u;
        }
        if (rhdr[11] == 1u) {
            if (!br_skip(&r, (size_t)rhdr[5])) return false;
        }
    }

    if (flags[6] == 1u) {
        for (uint8_t ei = 0; ei < flags[1]; ei++) {
            if (!br_need(&r, 2u)) return false;
            uint16_t sz_e = rd16(r.p + r.pos);
            if (sz_e < 0x33u || !br_need(&r, (size_t)sz_e)) return false;
            const uint8_t *ep = r.p + r.pos;
            uint32_t func_id = rd32(ep + 8u);
            uint16_t fuse_cnt = rd16(ep + 13u);
            uint16_t step_size = rd16(ep + 16u);
            uint32_t fuse_step = rd32(ep + 18u);
            uint32_t min_rev = rd32(ep + 0x27u + 4u);
            uint32_t max_rev = rd32(ep + 0x27u + 8u);
            if (!rail->has_en && chip_ver >= min_rev && chip_ver <= max_rev &&
                (size_t)0x33u + (size_t)fuse_cnt * 12u <= (size_t)sz_e) {
                BufReader fr = {ep + 0x33u, (size_t)sz_e - 0x33u, 0};
                FuseList fl;
                if (br_read_fuse_parts(&fr, fuse_cnt, &fl)) {
                    rail->func_id = func_id;
                    rail->pmic_step = step_size;
                    rail->fuse_step = fuse_step;
                    rail->rev_fuses = fl;
                    rail->has_en = true;
                }
            }
            r.pos += (size_t)sz_e;
        }
    }

    return rail->has_vp && rail->has_en && rail->pmic_step > 0u && is_valid_rail_name(rail->name);
}

static bool find_80dp_block(const uint8_t *buf, size_t len, const uint8_t **out_ptr, size_t *out_len) {
    if (!buf || len < 24u) return false;
    for (size_t off = 0; off + 24u <= len; off += 4u) {
        if (memcmp(buf + off, "80dp", 4) != 0) continue;
        uint32_t total_sz = rd32(buf + off + 4u);
        uint8_t ver = buf[off + 8u];
        uint8_t nchips = buf[off + 9u];
        if (ver != 1u || nchips == 0u || nchips > 16u) continue;
        if (total_sz < 12u + (uint32_t)nchips * 12u || (size_t)total_sz > len - off) continue;
        *out_ptr = buf + off;
        *out_len = (size_t)total_sz;
        return true;
    }
    return false;
}

static uint32_t resolve_v300_chip_family(const char *soc_arg, const uint8_t *dp_buf, size_t dp_len) {
#ifdef __ANDROID__
    char soc_buf[96] = {0};
#endif
    const char *soc = soc_arg;
    if ((!soc || !soc[0]) && dp_buf && dp_len >= 24u && dp_buf[9] == 1u) {
        return rd32(dp_buf + 12u);
    }
    if (!soc || !soc[0]) {
#ifdef __ANDROID__
        if (__system_property_get("ro.soc.model", soc_buf) > 0) {
            soc = soc_buf;
        }
#endif
    }
    if (soc && soc[0]) {
        if (strncasecmp(soc, "SM8975", 6) == 0 || strcasecmp(soc, "HAWI") == 0 || strcasecmp(soc, "ART") == 0) {
            return 0xaau;
        }
        if (strncasecmp(soc, "SM8950", 6) == 0 || strcasecmp(soc, "MAILI") == 0 || strcasecmp(soc, "PEBBLE") == 0) {
            return 0xadu;
        }
        char *end = NULL;
        errno = 0;
        unsigned long parsed = strtoul(soc, &end, 0);
        if (errno == 0 && end && *end == '\0' && parsed > 0UL && parsed <= 0xffffUL) {
            return (uint32_t)parsed;
        }
    }
    FILE *f = fopen("/sys/devices/soc0/soc_id", "r");
    if (f) {
        unsigned long sid = 0;
        int ok = fscanf(f, "%lu", &sid) == 1;
        fclose(f);
        if (ok) {
            if (sid == 707UL || sid == 708UL) return 0xaau; /* Art / ArtP (SM8975/P) */
            if (sid == 735UL || sid == 736UL) return 0xadu; /* Pebble / PebbleP (SM8950/P) */
        }
    }
    return 0u;
}

static bool load_v300_partition(const char *path, uint32_t *chip_family_io, uint32_t chip_ver,
                                V300RailSet *set, uint32_t *crc_out) {
    if (!path || !path[0] || strcmp(path, "-") == 0) return false;
    size_t len = 0;
    uint8_t *buf = read_all_bounded(path, MAX_VPLAN_BYTES, &len);
    if (!buf) return false;

    const uint8_t *dp = NULL;
    size_t dp_len = 0;
    if (!find_80dp_block(buf, len, &dp, &dp_len)) {
        free(buf);
        return false;
    }

    if (*chip_family_io == 0u) {
        *chip_family_io = resolve_v300_chip_family(NULL, dp, dp_len);
    }
    uint32_t fam = *chip_family_io;
    if (fam == 0u) {
        free(buf);
        return false;
    }

    uint8_t nchips = dp[9];
    uint32_t chip_off = 0, chip_sz = 0;
    bool found_chip = false;
    for (uint8_t i = 0; i < nchips; i++) {
        size_t off = 12u + (size_t)i * 12u;
        if (off + 12u > dp_len) break;
        uint32_t cid = rd32(dp + off);
        uint32_t coff = rd32(dp + off + 4u);
        uint32_t csz = rd32(dp + off + 8u);
        if (cid == fam) {
            if ((size_t)coff < dp_len && csz >= 10u && (size_t)csz <= dp_len - (size_t)coff) {
                chip_off = coff;
                chip_sz = csz;
                found_chip = true;
            }
            break;
        }
    }
    if (!found_chip) {
        free(buf);
        return false;
    }

    const uint8_t *cb = dp + chip_off;
    uint8_t ndir = cb[1];
    if (crc_out) *crc_out = rd32(cb + 6u);
    if (10u + (size_t)ndir * 17u > (size_t)chip_sz) {
        free(buf);
        return false;
    }

    bool added_any = false;
    for (uint8_t i = 0; i < ndir; i++) {
        size_t eoff = 10u + (size_t)i * 17u;
        uint32_t etype = rd32(cb + eoff);
        uint32_t rel_off = rd32(cb + eoff + 8u);
        uint8_t enabled = cb[eoff + 16u];
        if (enabled != 1u || etype != 1u) continue;
        if (rel_off >= chip_sz) continue;

        V300Rail *tmp = calloc(1, sizeof(*tmp));
        if (!tmp) break;
        if (parse_v300_rail_entry(cb + rel_off, (size_t)chip_sz - (size_t)rel_off, chip_ver, tmp)) {
            bool dup = false;
            for (size_t k = 0; k < set->count; k++) {
                if (set->rails[k].rail_id == tmp->rail_id) {
                    dup = true;
                    break;
                }
            }
            if (!dup && set->count < MAX_V300_RAILS) {
                set->rails[set->count++] = *tmp;
                added_any = true;
            }
        }
        free(tmp);
    }

    free(buf);
    return added_any;
}

static bool compute_v300_rail_uv(const V300Rail *rail, const QfpromStore *qf,
                                 const CprOverride *ovs, size_t novs,
                                 uint32_t foundry_id, bool key7,
                                 uint32_t *out_hi_uv, uint32_t *out_lo_uv,
                                 int32_t *out_slt, uint32_t *out_rev) {
    uint8_t nmodes = rail->nmodes;
    if (nmodes == 0u || nmodes > MAX_MODES || rail->pmic_step == 0u) return false;

    int32_t rev_i = 0;
    if (!decode_fuse_list(qf, &rail->rev_fuses, 1, false, &rev_i)) return false;
    uint32_t rev = (uint32_t)rev_i;
    *out_rev = rev;

    int64_t st_hi[MAX_MODES][MAX_SUBROWS];
    int64_t st_lo[MAX_MODES][MAX_SUBROWS];
    bool has_volt_fuse[MAX_MODES];
    bool has_off_fuse[MAX_MODES];
    bool has_adj_mode[MAX_MODES];
    bool margin_baked[MAX_MODES];
    MarginAdj mode_adj[MAX_MODES];
    int64_t eff_open_margin[MAX_MODES];
    bool has_quot_fuses = false;

    memset(st_hi, 0, sizeof(st_hi));
    memset(st_lo, 0, sizeof(st_lo));
    memset(has_volt_fuse, 0, sizeof(has_volt_fuse));
    memset(has_off_fuse, 0, sizeof(has_off_fuse));
    memset(has_adj_mode, 0, sizeof(has_adj_mode));
    memset(margin_baked, 0, sizeof(margin_baked));
    memset(mode_adj, 0, sizeof(mode_adj));
    memset(eff_open_margin, 0, sizeof(eff_open_margin));

    for (uint8_t m = 0; m < nmodes; m++) {
        const V300Mode *md = &rail->modes[m];
        has_volt_fuse[m] = md->has_fuse[0];
        if (md->has_fuse[0] && md->has_fuse[1]) {
            has_quot_fuses = true;
        }
        has_off_fuse[m] = md->has_fuse[4];
        has_adj_mode[m] = select_margin_row(md->margins, md->nmargins, rev, foundry_id, &mode_adj[m]);
        if (has_adj_mode[m]) {
            /* BOOT.XBL.3.0 unconditionally folds aging_deduct into open_margin during init,
             * and additionally folds slt_margin when CDT Platform Key 7 != 0. */
            eff_open_margin[m] = (int64_t)mode_adj[m].open_margin
                + (int64_t)mode_adj[m].aging_deduct
                + (key7 ? (int64_t)mode_adj[m].slt_margin : 0LL);
            out_slt[m] = mode_adj[m].slt_margin;
        } else {
            eff_open_margin[m] = 0;
            out_slt[m] = 0;
        }
    }

    /* Pass 1: descending open-loop/floor from fused modes */
    int64_t cur_hi = 0, cur_lo = 0;
    bool have_cur = false;
    for (int m = (int)nmodes - 1; m >= 0; m--) {
        const V300Mode *md = &rail->modes[m];
        if (!have_cur) {
            const SubMode *last_sub = &md->subs[md->nsubs - 1u];
            cur_hi = (int64_t)last_sub->ceil_uv;
            cur_lo = (int64_t)last_sub->floor_uv;
            have_cur = true;
        }
        if (has_volt_fuse[m]) {
            int32_t steps = 0;
            if (!decode_fuse_list(qf, &md->fuses[0], 1, true, &steps)) return false;
            cur_hi = (int64_t)md->fref + (int64_t)rail->fuse_step * (int64_t)steps;
            cur_lo = has_adj_mode[m] ? (cur_hi - (int64_t)mode_adj[m].max_floor_to_ceil) : cur_hi;
        } else if (has_off_fuse[m]) {
            cur_hi = (int64_t)md->fref;
            cur_lo = has_adj_mode[m] ? (cur_hi - (int64_t)mode_adj[m].max_floor_to_ceil) : cur_hi;
        }
        for (uint8_t s = 0; s < md->nsubs; s++) {
            st_hi[m][s] = cur_hi;
            st_lo[m][s] = cur_lo;
        }
    }

    /* Pass 2: linear interpolation (percentage or frequency-based for quot-fused rails) */
    for (uint8_t m = 0; m < nmodes; m++) {
        const V300Mode *md = &rail->modes[m];
        if (has_volt_fuse[m]) continue;

        int hi = (int)m + 1;
        while (hi < (int)nmodes && !has_volt_fuse[hi]) hi++;
        int lo = (int)m - 1;
        while (lo >= 0 && !has_volt_fuse[lo]) lo--;
        if (hi >= (int)nmodes || lo < 0) continue;

        for (uint8_t s = 0; s < md->nsubs; s++) {
            uint32_t interp = md->subs[s].interp;
            uint8_t sh = (s < rail->modes[hi].nsubs) ? s : (uint8_t)(rail->modes[hi].nsubs - 1u);
            uint8_t sl = (s < rail->modes[lo].nsubs) ? s : (uint8_t)(rail->modes[lo].nsubs - 1u);

            if (has_quot_fuses) {
                int64_t hi_v = st_hi[hi][sh];
                int64_t hi_lo_v = st_lo[hi][sh];
                int64_t lo_v = st_hi[lo][sl];
                int64_t lo_lo_v = st_lo[lo][sl];
                bool baked = false;
                if (has_adj_mode[hi] || has_adj_mode[lo]) {
                    if (has_adj_mode[hi]) {
                        hi_v += eff_open_margin[hi];
                        hi_lo_v += eff_open_margin[hi];
                    }
                    if (has_adj_mode[lo]) {
                        lo_v += eff_open_margin[lo];
                        lo_lo_v += eff_open_margin[lo];
                    }
                    baked = true;
                    if ((!has_adj_mode[m] || mode_adj[m].slt_margin == 0) &&
                        (mode_adj[hi].slt_margin != 0 || mode_adj[lo].slt_margin != 0)) {
                        int32_t slt_hi = mode_adj[hi].slt_margin;
                        int32_t slt_lo = mode_adj[lo].slt_margin;
                        out_slt[m] = (slt_hi < slt_lo) ? slt_hi : slt_lo;
                    }
                }
                if (interp != 0u) {
                    int64_t dh = (hi_v - lo_v) * (int64_t)interp;
                    int64_t dl = (hi_lo_v - lo_lo_v) * (int64_t)interp;
                    st_hi[m][s] = lo_v + (dh / 100LL);
                    st_lo[m][s] = lo_lo_v + (dl / 100LL);
                    if (baked && s == md->nsubs - 1u) margin_baked[m] = true;
                } else {
                    uint32_t f_hi = rail->modes[hi].subs[sh].freq;
                    uint32_t f_lo = rail->modes[lo].subs[sl].freq;
                    uint32_t f_cur = md->subs[s].freq;
                    if (f_hi > f_lo) {
                        int64_t slope_x100 = ((hi_v - lo_v) * 100LL) / (int64_t)(f_hi - f_lo);
                        int64_t df = (f_hi >= f_cur) ? (int64_t)(f_hi - f_cur) : 0LL;
                        int64_t drop = (df * slope_x100) / 100LL;
                        st_hi[m][s] = hi_v - drop;
                        st_lo[m][s] = hi_lo_v - drop;
                        if (baked && s == md->nsubs - 1u) margin_baked[m] = true;
                    }
                }
            } else if (interp != 0u) {
                int64_t dh = (st_hi[hi][sh] - st_hi[lo][sl]) * (int64_t)interp;
                int64_t dl = (st_lo[hi][sh] - st_lo[lo][sl]) * (int64_t)interp;
                st_hi[m][s] = st_hi[lo][sl] + (dh / 100LL);
                st_lo[m][s] = st_lo[lo][sl] + (dl / 100LL);
            }
        }
    }

    /* Pass 3: secondary offset fuses (fuses[4] signed + fuses[2] unsigned) */
    for (int m = (int)nmodes - 1; m >= 0; m--) {
        const V300Mode *md = &rail->modes[m];
        int32_t s_steps = 0, u_steps = 0;
        if (md->has_fuse[4] && !decode_fuse_list(qf, &md->fuses[4], 1, true, &s_steps)) return false;
        if (md->has_fuse[2] && !decode_fuse_list(qf, &md->fuses[2], 1, false, &u_steps)) return false;
        int32_t total_steps = s_steps + u_steps;
        if (total_steps != 0) {
            for (uint8_t s = 0; s < md->nsubs; s++) {
                st_hi[m][s] += (int64_t)rail->fuse_step * (int64_t)total_steps;
                if (has_adj_mode[m] && mode_adj[m].max_floor_to_ceil != 0) {
                    st_lo[m][s] = st_hi[m][s] - (int64_t)mode_adj[m].max_floor_to_ceil;
                } else {
                    st_lo[m][s] = st_hi[m][s];
                }
            }
        }
    }

    /* Pass 4: margins + cpr.bin + clamp + PMIC step ceiling round + monotonic clamp */
    uint32_t prev_hi = 0u, prev_lo = 0u;
    for (uint8_t m = 0; m < nmodes; m++) {
        const V300Mode *md = &rail->modes[m];
        int64_t om = margin_baked[m] ? 0LL : eff_open_margin[m];
        int64_t ov_uv = (int64_t)lookup_override(ovs, novs, rail->rail_id, (uint32_t)m + 1u) * 1000LL;
        uint8_t last_s = md->nsubs - 1u;
        uint32_t cl = md->subs[last_s].ceil_uv;
        uint32_t fl = md->subs[last_s].floor_uv;
        int64_t v0 = st_hi[m][last_s] + om + ov_uv;
        int64_t v1 = st_lo[m][last_s] + om + ov_uv;
        if (v0 < (int64_t)fl) v0 = fl;
        if (v0 > (int64_t)cl) v0 = cl;
        if (v1 < (int64_t)fl) v1 = fl;
        if (v1 > (int64_t)cl) v1 = cl;
        if (v1 > v0) v1 = v0;
        uint32_t u0 = round_up_step((uint32_t)v0, rail->pmic_step);
        uint32_t u1 = round_up_step((uint32_t)v1, rail->pmic_step);
        if (u0 < prev_hi) {
            u0 = prev_hi;
            u1 = prev_lo;
        } else {
            prev_hi = u0;
            prev_lo = u1;
        }
        if (rail->func_id != 2u && rail->func_id != 4u) u1 = u0;
        out_hi_uv[m] = u0;
        out_lo_uv[m] = u1;
    }
    return true;
}

static bool matching_v300_corners(const V300Rail *bx, const V300Rail *mxg) {
    if (bx->nmodes != mxg->nmodes) return false;
    for (uint8_t m = 0; m < bx->nmodes; m++) {
        if (bx->modes[m].corner != mxg->modes[m].corner) return false;
    }
    return true;
}

static bool valid_coupled_range(const V300Rail *rail, int m, uint32_t hi, uint32_t lo) {
    const V300Mode *mode = &rail->modes[m];
    const SubMode *limits = &mode->subs[mode->nsubs - 1u];
    return limits->floor_uv <= lo && lo <= hi && hi <= limits->ceil_uv &&
           lo % rail->pmic_step == 0u && hi % rail->pmic_step == 0u;
}

/* BX depends on the final MXG voltage at this corner and the next one.
 * Work downwards so that raising MXG never invalidates a previously computed BX. */
static bool couple_v300_rails(const V300Rail *bx, uint32_t *bx_hi, uint32_t *bx_lo,
                              const V300Rail *mxg, uint32_t *mxg_hi, uint32_t *mxg_lo) {
    const uint32_t max_diff_uv = 230000u;
    for (int m = bx->nmodes - 1; m >= 0; --m) {
        if (bx->modes[m].corner == 1u) continue;
        uint32_t next_hi = m + 1 < mxg->nmodes ? mxg_hi[m + 1] : 0u;
        uint32_t required = next_hi > mxg_hi[m] ? next_hi : mxg_hi[m];
        uint32_t min_lo = required > max_diff_uv ? required - max_diff_uv : 0u;
        if (bx_lo[m] < min_lo) bx_lo[m] = round_up_step(min_lo, bx->pmic_step);
        if (bx_hi[m] < bx_lo[m]) bx_hi[m] = bx_lo[m];
        if (mxg_hi[m] < bx_hi[m]) {
            mxg_hi[m] = round_up_step(bx_hi[m], mxg->pmic_step);
            mxg_lo[m] = mxg_hi[m];
        }

        /* Clamping either rail down to its ceiling could undo the coupling. */
        uint64_t max_mxg = (uint64_t)bx_lo[m] + max_diff_uv;
        if (!valid_coupled_range(bx, m, bx_hi[m], bx_lo[m]) ||
            !valid_coupled_range(mxg, m, mxg_hi[m], mxg_lo[m]) ||
            mxg_hi[m] < bx_hi[m] || mxg_hi[m] > max_mxg || next_hi > max_mxg) {
            return false;
        }
    }
    return true;
}

static int run_v300_mode(uint64_t t0, const char *vplan_mini_path, const char *vplan_path,
                         uint32_t chip_family, const QfpromStore *qf,
                         const CprOverride *ovs, size_t novs, uint32_t chip_ver) {
    V300RailSet set;
    memset(&set, 0, sizeof(set));
    set.rails = calloc(MAX_V300_RAILS, sizeof(*set.rails));
    if (!set.rails) {
        fprintf(stderr, "ERROR 内存不足\n");
        return 1;
    }

    load_v300_partition(vplan_mini_path, &chip_family, chip_ver, &set, &set.crc_mini);
    load_v300_partition(vplan_path, &chip_family, chip_ver, &set, &set.crc_full);

    if (set.count == 0u) {
        free(set.rails);
        return -1; /* Caller may fall back to legacy ELF XBL scan */
    }

    uint32_t foundry_id = read_sysfs_foundry_id();
    typedef struct {
        const V300Rail *rail;
        bool valid;
        uint32_t rev;
        uint32_t s_hi[MAX_MODES];
        uint32_t s_lo[MAX_MODES];
        uint32_t k_hi[MAX_MODES];
        uint32_t k_lo[MAX_MODES];
        int32_t slt[MAX_MODES];
    } ComputedV300;

    ComputedV300 *computed = calloc(set.count, sizeof(*computed));
    if (!computed) {
        free(set.rails);
        fprintf(stderr, "ERROR 内存不足\n");
        return 1;
    }

    ssize_t idx_bx = -1, idx_mxg = -1;
    for (size_t i = 0; i < set.count; i++) {
        computed[i].rail = &set.rails[i];
        uint32_t rev_s = 0, rev_k = 0;
        if (compute_v300_rail_uv(&set.rails[i], qf, ovs, novs, foundry_id, false,
                                 computed[i].s_hi, computed[i].s_lo, computed[i].slt, &rev_s) &&
            compute_v300_rail_uv(&set.rails[i], qf, ovs, novs, foundry_id, true,
                                 computed[i].k_hi, computed[i].k_lo, computed[i].slt, &rev_k)) {
            computed[i].valid = true;
            computed[i].rev = rev_s;
            if (set.rails[i].rail_id == 0x112u) idx_bx = (ssize_t)i;
            if (set.rails[i].rail_id == 0x10au) idx_mxg = (ssize_t)i;
        }
    }

    ComputedV300 *bx = idx_bx >= 0 ? &computed[idx_bx] : NULL;
    ComputedV300 *mxg = idx_mxg >= 0 ? &computed[idx_mxg] : NULL;
    if (!bx || !mxg || !matching_v300_corners(bx->rail, mxg->rail) ||
        !couple_v300_rails(bx->rail, bx->s_hi, bx->s_lo, mxg->rail, mxg->s_hi, mxg->s_lo) ||
        !couple_v300_rails(bx->rail, bx->k_hi, bx->k_lo, mxg->rail, mxg->k_hi, mxg->k_lo)) {
        /* Never publish an uncoupled BX or MXG as a final voltage plan. */
        if (bx) bx->valid = false;
        if (mxg) mxg->valid = false;
    }

    char cpr_hash[32];
    snprintf(cpr_hash, sizeof(cpr_hash), "%08x%08x", set.crc_mini, set.crc_full);

    bool printed_header = false;
    for (size_t oi = 0; oi < sizeof(RAIL_DISPLAY_ORDER) / sizeof(RAIL_DISPLAY_ORDER[0]); oi++) {
        uint32_t target_rid = RAIL_DISPLAY_ORDER[oi];
        const ComputedV300 *found = NULL;
        for (size_t i = 0; i < set.count; i++) {
            if (computed[i].valid && computed[i].rail->rail_id == target_rid) {
                found = &computed[i];
                break;
            }
        }
        if (!found) continue;

        if (!printed_header) {
            uint64_t elapsed = monotonic_us() - t0;
            printf("CPR_OK version=2 engine=v300 chip_ver=0x%x cpr_rev=%u hash=%s cpr_bin_entries=%zu qfprom_regions=%zu elapsed_us=%" PRIu64 "\n",
                   chip_ver, found->rev, cpr_hash, novs, qf->count, elapsed);
            printed_header = true;
        }

        const V300Rail *r = found->rail;
        printf("RAIL id=0x%x name=%s func=%u aging=%u step_uv=%u modes=%u\n",
               r->rail_id, r->name, r->func_id, r->has_aging ? 1u : 0u,
               (unsigned)r->pmic_step, (unsigned)r->nmodes);
        for (uint8_t m = 0; m < r->nmodes; m++) {
            uint32_t corner = r->modes[m].corner;
            uint32_t vlvl = corner_to_vlvl(corner, 300);
            printf("MODE id=0x%x idx=%u corner=%u vlvl=%u stock_hi=%u stock_lo=%u key7_hi=%u key7_lo=%u slt_uv=%d\n",
                   r->rail_id, (unsigned)m, corner, vlvl,
                   found->s_hi[m] / 1000u, found->s_lo[m] / 1000u,
                   found->k_hi[m] / 1000u, found->k_lo[m] / 1000u,
                   found->slt[m]);
        }
    }

    free(computed);
    free(set.rails);
    if (!printed_header) {
        fprintf(stderr, "ERROR 未计算出任何有效电源轨电压表\n");
        return 1;
    }
    printf("CPR_END elapsed_us=%" PRIu64 "\n", monotonic_us() - t0);
    return 0;
}

static bool parse_chip_ver(const char *s, uint32_t *version) {
    if (!s || !isdigit((unsigned char)*s)) return false;
    char *end;
    unsigned long major = strtoul(s, &end, 10);
    if (major > 15u || *end != '.' || !isdigit((unsigned char)end[1])) return false;
    unsigned long minor = strtoul(end + 1, &end, 10);
    if (minor > 255u || *end != '\0') return false;
    *version = (uint32_t)((major << 16) | minor);
    return true;
}

int main(int argc, char **argv) {
    uint64_t t0 = monotonic_us();
    const char *pos[4] = {NULL, NULL, NULL, NULL};
    int npos = 0;
    const char *vplan_mini_path = NULL;
    const char *vplan_path = NULL;
    const char *soc_arg = NULL;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--vplan-mini") == 0 && i + 1 < argc) {
            vplan_mini_path = argv[++i];
        } else if (strcmp(argv[i], "--vplan") == 0 && i + 1 < argc) {
            vplan_path = argv[++i];
        } else if (strcmp(argv[i], "--soc") == 0 && i + 1 < argc) {
            soc_arg = argv[++i];
        } else if (argv[i][0] == '-' && argv[i][1] != '\0') {
            fprintf(stderr, "ERROR usage: cpr_rails_tool <xbl|-> <qfprom_file_or_dir|auto> [xbl_config] [soc_rev] [--vplan-mini <path>] [--vplan <path>] [--soc <model>]\n");
            return 2;
        } else if (npos < 4) {
            pos[npos++] = argv[i];
        } else {
            fprintf(stderr, "ERROR usage: cpr_rails_tool <xbl|-> <qfprom_file_or_dir|auto> [xbl_config] [soc_rev] [--vplan-mini <path>] [--vplan <path>] [--soc <model>]\n");
            return 2;
        }
    }

    if (npos < 2) {
        fprintf(stderr, "ERROR usage: cpr_rails_tool <xbl|-> <qfprom_file_or_dir|auto> [xbl_config] [soc_rev] [--vplan-mini <path>] [--vplan <path>] [--soc <model>]\n");
        return 2;
    }

    const char *xbl_path = pos[0];
    const char *qf_path = pos[1];
    const char *xcfg_path = (npos >= 3 && pos[2][0] && strcmp(pos[2], "-") != 0) ? pos[2] : NULL;
    uint32_t chip_ver = 0x20000u; /* Legacy XBL default only. */
    bool have_revision = npos >= 4 && parse_chip_ver(pos[3], &chip_ver);

    QfpromStore qf;
    if (!qfprom_load(qf_path, &qf)) {
        fprintf(stderr, "ERROR 无法读取 QFPROM 熔丝 (%s)\n", qf_path);
        return 1;
    }

    CprOverride overrides[MAX_OVERRIDES];
    size_t novs = 0;
    if (xcfg_path) {
        size_t xlen = 0;
        uint8_t *xcfg = read_all_bounded(xcfg_path, MAX_XCFG_BYTES, &xlen);
        if (xcfg) {
            novs = parse_cpr_bin_overrides(xcfg, xlen, overrides, MAX_OVERRIDES);
            free(xcfg);
        }
    }

    /* Try BOOT.XBL.3.0 ("80dp" vplan_mini + vplan) first when partition paths are provided */
    if ((vplan_mini_path && vplan_mini_path[0] && strcmp(vplan_mini_path, "-") != 0) ||
        (vplan_path && vplan_path[0] && strcmp(vplan_path, "-") != 0)) {
        uint32_t family = resolve_v300_chip_family(soc_arg, NULL, 0);
        if (have_revision) {
            int rc300 = run_v300_mode(t0, vplan_mini_path, vplan_path, family,
                                      &qf, overrides, novs, chip_ver);
            if (rc300 >= 0) {
                qfprom_free(&qf);
                return rc300;
            }
        }
        /* SM89xx uses vplan. Legacy ELF tables cannot substitute for a missing match. */
        if (family == 0xadu || family == 0xaau || strcmp(xbl_path, "-") == 0) {
            fprintf(stderr, "ERROR 当前 vplan 分区未找到匹配的 CPR 电压表结构\n");
            qfprom_free(&qf);
            return 1;
        }
    }

    size_t xbl_len = 0;
    uint8_t *xbl = read_all_bounded(xbl_path, MAX_XBL_BYTES, &xbl_len);
    if (!xbl || xbl_len < 4096u) {
        fprintf(stderr, "ERROR 无法读取 XBL 分区 (%s)\n", xbl_path);
        qfprom_free(&qf);
        free(xbl);
        return 1;
    }

    ElfView ev;
    uint64_t root_va = 0;
    char cpr_hash[65] = {0};
    if (!find_cpr_elf_and_root(xbl, xbl_len, &ev, &root_va, cpr_hash)) {
        fprintf(stderr, "ERROR 当前 XBL 分区未找到匹配的 CPR 电压表结构\n");
        qfprom_free(&qf);
        free(xbl);
        return 1;
    }

    uint32_t counts = 0;
    uint64_t vvp_arr = 0, rail_arr = 0, en_arr = 0;
    elf_r32(&ev, root_va + 0x08u, &counts);
    elf_r64(&ev, root_va + 0x10u, &vvp_arr);
    elf_r64(&ev, root_va + 0x20u, &rail_arr);
    elf_r64(&ev, root_va + 0x28u, &en_arr);
    uint8_t rail_cnt = (uint8_t)(counts & 0xffu);
    uint8_t en_cnt = (uint8_t)((counts >> 8) & 0xffu);

    bool is_v253 = detect_v253_engine(&ev, vvp_arr, rail_cnt, chip_ver);

    uint32_t foundry_id = read_sysfs_foundry_id();
    uint32_t global_rev = 0;
    bool printed_header = false;

    for (size_t oi = 0; oi < sizeof(RAIL_DISPLAY_ORDER) / sizeof(RAIL_DISPLAY_ORDER[0]); oi++) {
        uint32_t target_rid = RAIL_DISPLAY_ORDER[oi];
        char rname[24] = {0};
        uint64_t found_vvp = 0, found_en = 0;

        for (uint8_t i = 0; i < rail_cnt; i++) {
            uint64_t rp = 0, name_va = 0;
            uint32_t rid = 0;
            if (elf_r64(&ev, rail_arr + (uint64_t)i * 8u, &rp) &&
                elf_r32(&ev, rp, &rid) && rid == target_rid &&
                elf_r64(&ev, rp + 8u, &name_va)) {
                if (!elf_rstr(&ev, name_va, rname, sizeof(rname)) || !is_valid_rail_name(rname)) {
                    rname[0] = '\0';
                }
                break;
            }
        }
        if (!rname[0]) continue;

        for (uint8_t i = 0; i < rail_cnt; i++) {
            uint64_t p = 0;
            uint32_t rid = 0;
            if (elf_r64(&ev, vvp_arr + (uint64_t)i * 8u, &p) &&
                elf_r32(&ev, p, &rid) && rid == target_rid) {
                found_vvp = p;
                break;
            }
        }
        if (!found_vvp) continue;

        uint32_t vcnt = 0;
        uint64_t vlst = 0, aging_ptr = 0;
        if (!elf_r32(&ev, found_vvp + 4u, &vcnt) || vcnt == 0u || vcnt > 8u ||
            !elf_r64(&ev, found_vvp + 8u, &vlst) ||
            !elf_r64(&ev, found_vvp + 0x10u, &aging_ptr)) {
            continue;
        }
        uint64_t vp = 0;
        for (uint32_t j = 0; j < vcnt; j++) {
            uint64_t ver_va = 0, cand_vp = 0;
            if (elf_r64(&ev, vlst + (uint64_t)j * 16u, &ver_va) &&
                elf_r64(&ev, vlst + (uint64_t)j * 16u + 8u, &cand_vp)) {
                vp = cand_vp;
                if (version_matches(&ev, ver_va, chip_ver)) break;
            }
        }
        if (!vp) continue;

        for (uint8_t i = 0; i < en_cnt; i++) {
            uint64_t ep = 0, ver_va = 0;
            uint32_t rid = 0;
            if (elf_r64(&ev, en_arr + (uint64_t)i * 8u, &ep) &&
                elf_r32(&ev, ep, &rid) && rid == target_rid &&
                elf_r64(&ev, ep + 8u, &ver_va)) {
                found_en = ep;
                if (version_matches(&ev, ver_va, chip_ver)) break;
            }
        }
        if (!found_en) continue;

        uint32_t s_hi[MAX_MODES], s_lo[MAX_MODES], k_hi[MAX_MODES], k_lo[MAX_MODES], corners[MAX_MODES];
        int32_t slt[MAX_MODES];
        uint8_t nmodes = 0, nmodes_k = 0;
        uint32_t rev = 0, rev_k = 0;
        if (!compute_rail_table(&ev, &qf, overrides, novs, is_v253, foundry_id, target_rid, found_en, vp, aging_ptr,
                                false, s_hi, s_lo, slt, corners, &nmodes, &rev)) {
            continue;
        }
        if (!compute_rail_table(&ev, &qf, overrides, novs, is_v253, foundry_id, target_rid, found_en, vp, aging_ptr,
                                true, k_hi, k_lo, slt, corners, &nmodes_k, &rev_k) || nmodes_k != nmodes) {
            continue;
        }

        if (!printed_header) {
            global_rev = rev;
            uint64_t elapsed = monotonic_us() - t0;
            printf("CPR_OK version=2 engine=%s chip_ver=0x%x cpr_rev=%u hash=%s cpr_bin_entries=%zu qfprom_regions=%zu elapsed_us=%" PRIu64 "\n",
                   is_v253 ? "v253" : "v251", chip_ver, global_rev, cpr_hash, novs, qf.count, elapsed);
            printed_header = true;
        }

        uint32_t func_id = 0;
        uint16_t step_uv = 0;
        elf_r32(&ev, found_en + 4u, &func_id);
        elf_r16(&ev, found_en + 0x20u, &step_uv);

        printf("RAIL id=0x%x name=%s func=%u aging=%u step_uv=%u modes=%u\n",
               target_rid, rname, func_id, aging_ptr ? 1u : 0u, (unsigned)step_uv, (unsigned)nmodes);
        for (uint8_t m = 0; m < nmodes; m++) {
            uint32_t vlvl = corner_to_vlvl(corners[m], is_v253 ? 253 : 251);
            printf("MODE id=0x%x idx=%u corner=%u vlvl=%u stock_hi=%u stock_lo=%u key7_hi=%u key7_lo=%u slt_uv=%d\n",
                   target_rid, (unsigned)m, corners[m], vlvl,
                   s_hi[m], s_lo[m], k_hi[m], k_lo[m], slt[m]);
        }
    }

    qfprom_free(&qf);
    free(xbl);
    if (!printed_header) {
        fprintf(stderr, "ERROR 未计算出任何有效电源轨电压表\n");
        return 1;
    }
    printf("CPR_END elapsed_us=%" PRIu64 "\n", monotonic_us() - t0);
    return 0;
}
