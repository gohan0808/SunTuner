// SPDX-License-Identifier: GPL-2.0-only
/* Read-only, bounded snapshot of Qualcomm SMEM item 473, no writer. */
#include <linux/err.h>
#include <linux/init.h>
#include <linux/kernel.h>
#include <linux/module.h>
#include <linux/soc/qcom/smem.h>

#define CAPTURE_MAX 16384
#define PART_BYTES 1024
#define PART_CHARS (PART_BYTES * 2 + 1)

static char part0[PART_CHARS], part1[PART_CHARS], part2[PART_CHARS], part3[PART_CHARS], part4[PART_CHARS], part5[PART_CHARS], part6[PART_CHARS], part7[PART_CHARS], part8[PART_CHARS], part9[PART_CHARS], part10[PART_CHARS], part11[PART_CHARS], part12[PART_CHARS], part13[PART_CHARS], part14[PART_CHARS], part15[PART_CHARS];
static char *parts[] = {part0, part1, part2, part3, part4, part5, part6, part7, part8, part9, part10, part11, part12, part13, part14, part15};
static char owner[64];
static char item_size[24], captured_size[24], truncated[2] = "0";

module_param_string(owner, owner, sizeof(owner), 0400);
module_param_string(item_size, item_size, sizeof(item_size), 0400);
module_param_string(captured_size, captured_size, sizeof(captured_size), 0400);
module_param_string(truncated, truncated, sizeof(truncated), 0400);
module_param_string(part0, part0, sizeof(part0), 0400);
module_param_string(part1, part1, sizeof(part1), 0400);
module_param_string(part2, part2, sizeof(part2), 0400);
module_param_string(part3, part3, sizeof(part3), 0400);
module_param_string(part4, part4, sizeof(part4), 0400);
module_param_string(part5, part5, sizeof(part5), 0400);
module_param_string(part6, part6, sizeof(part6), 0400);
module_param_string(part7, part7, sizeof(part7), 0400);
module_param_string(part8, part8, sizeof(part8), 0400);
module_param_string(part9, part9, sizeof(part9), 0400);
module_param_string(part10, part10, sizeof(part10), 0400);
module_param_string(part11, part11, sizeof(part11), 0400);
module_param_string(part12, part12, sizeof(part12), 0400);
module_param_string(part13, part13, sizeof(part13), 0400);
module_param_string(part14, part14, sizeof(part14), 0400);
module_param_string(part15, part15, sizeof(part15), 0400);

static int __init smem473_ro_init(void)
{
 static const char hex[] = "0123456789abcdef";
 const u8 *source;
 size_t len = 0, i, take;

 /* Constant item ID and host; no user-controlled address or write. */
 source = qcom_smem_get(QCOM_SMEM_HOST_ANY, 473, &len);
 if (IS_ERR(source)) return PTR_ERR(source);
 if (!source) return -ENODATA;
 take = min_t(size_t, len, CAPTURE_MAX);
 scnprintf(item_size, sizeof(item_size), "%zu", len);
 scnprintf(captured_size, sizeof(captured_size), "%zu", take);
 truncated[0] = len > take ? '1' : '0';
 for (i = 0; i < take; i++) {
  u8 v = READ_ONCE(source[i]);
  size_t part = i / PART_BYTES, at = (i % PART_BYTES) * 2;
  parts[part][at] = hex[v >> 4];
  parts[part][at + 1] = hex[v & 0xf];
 }
 return 0;
}

static void __exit smem473_ro_exit(void) { }
module_init(smem473_ro_init);
module_exit(smem473_ro_exit);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("PJZ110 bounded read-only SMEM 473 snapshot");
