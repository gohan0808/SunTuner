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

static char parts[CAPTURE_MAX / PART_BYTES][PART_CHARS];
static char owner[64];
static char item_size[24];

module_param_string(owner, owner, sizeof(owner), 0400);
module_param_string(item_size, item_size, sizeof(item_size), 0400);

#define SNAPSHOT_PART(n) module_param_string(part##n, parts[n], PART_CHARS, 0400)
SNAPSHOT_PART(0);
SNAPSHOT_PART(1);
SNAPSHOT_PART(2);
SNAPSHOT_PART(3);
SNAPSHOT_PART(4);
SNAPSHOT_PART(5);
SNAPSHOT_PART(6);
SNAPSHOT_PART(7);
SNAPSHOT_PART(8);
SNAPSHOT_PART(9);
SNAPSHOT_PART(10);
SNAPSHOT_PART(11);
SNAPSHOT_PART(12);
SNAPSHOT_PART(13);
SNAPSHOT_PART(14);
SNAPSHOT_PART(15);

static int __init smem473_ro_init(void)
{
	static const char hex[] = "0123456789abcdef";
	const u8 *source;
	size_t len = 0, i;

	/* Constant item ID and host. Never expose truncated records. */
	source = qcom_smem_get(QCOM_SMEM_HOST_ANY, 473, &len);
	if (IS_ERR(source))
		return PTR_ERR(source);
	if (!source || len < 6)
		return -ENODATA;
	if (len > CAPTURE_MAX)
		return -E2BIG;

	scnprintf(item_size, sizeof(item_size), "%zu", len);
	for (i = 0; i < len; i++) {
		u8 v = READ_ONCE(source[i]);
		size_t part = i / PART_BYTES;
		size_t at = (i % PART_BYTES) * 2;

		parts[part][at] = hex[v >> 4];
		parts[part][at + 1] = hex[v & 0xf];
	}
	return 0;
}

static void __exit smem473_ro_exit(void)
{
}

module_init(smem473_ro_init);
module_exit(smem473_ro_exit);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("SunTuner bounded read-only Qualcomm SMEM 473 snapshot");
