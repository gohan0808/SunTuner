/* Exercise the ELF adapter and the packed vplan decoder with the same fuse. */
#define main cpr_tool_main
#include "../../main/cpp/cpr_rails_tool.c"
#undef main
#include <assert.h>

static void test_fuse_decoders(void) {
    uint8_t words[] = {0x20, 0, 0, 0, 3, 0, 0, 0};
    QfpromStore store = {.regions = {{0, words, sizeof(words)}}, .count = 1};
    FuseList list = {.count = 2, .parts = {{0, 4, 0x30}, {4, 0, 3}}};
    uint8_t data[48] = {
        [0] = 0x20, [8] = 2,
        [24] = 4, [28] = 0x30,
        [32] = 4, [44] = 3,
    };
    ElfView elf = {.buf = data, .len = sizeof(data), .segs = {{0x10, sizeof(data), 0}}, .nsegs = 1};
    for (int sign = 0; sign <= 1; sign++) {
        int32_t packed, legacy;
        assert(decode_fuse_list(&store, &list, 2, sign, &packed));
        assert(decode_fuse(&elf, &store, 0x10, 2, sign, &legacy));
        assert(packed == (sign ? -6 : 22));
        assert(legacy == packed);
    }

    int32_t unused;
    data[24] = list.parts[0].shift = 32;
    assert(!decode_fuse_list(&store, &list, 1, false, &unused));
    assert(!decode_fuse(&elf, &store, 0x10, 1, false, &unused));
    data[8] = list.count = MAX_FUSE_PARTS + 1;
    assert(!decode_fuse_list(&store, &list, 1, false, &unused));
    assert(!decode_fuse(&elf, &store, 0x10, 1, false, &unused));
}

static void test_margin_precedence(void) {
    const MarginRange rows[] = {{1, 2, 1, 3}, {2, 3, 4, 5}, {2, 2, 2, 2}};
    assert(margin_index(rows, 3, 2, 4) == 1);
    assert(margin_index(rows, 3, 2, 2) == 0);
    /* Last matching revision supplies foundry 2, then first matching row wins. */
    assert(margin_index(rows, 3, 2, 0) == 0);
    assert(margin_index(rows, 3, 3, 0) == 1);
    assert(margin_index(rows, 3, 4, 2) == -1);
    assert(margin_index(rows, 0, 2, 2) == -1);
}

int main(void) {
    test_fuse_decoders();
    test_margin_precedence();
    return 0;
}
