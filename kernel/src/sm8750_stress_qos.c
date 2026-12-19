// SPDX-License-Identifier: GPL-2.0-only
/* Temporary CPU frequency bounds for each cpufreq policy during a benchmark. */
#include <linux/cpufreq.h>
#include <linux/cpumask.h>
#include <linux/module.h>
#include <linux/pm_qos.h>

#define MAX_QOS_LOCKS 8U

static unsigned int pdp0_khz;
static unsigned int pdp1_khz;
static char *targets;
module_param(pdp0_khz, uint, 0400);
module_param(pdp1_khz, uint, 0400);
module_param(targets, charp, 0400);

static struct {
	struct cpufreq_policy *policy;
	struct freq_qos_request ceiling;
	struct freq_qos_request floor;
} locks[MAX_QOS_LOCKS];

static void clear_locks(void)
{
	unsigned int i;

	for (i = 0; i < ARRAY_SIZE(locks); i++) {
		if (!locks[i].policy)
			continue;
		if (freq_qos_request_active(&locks[i].floor))
			freq_qos_remove_request(&locks[i].floor);
		if (freq_qos_request_active(&locks[i].ceiling))
			freq_qos_remove_request(&locks[i].ceiling);
		cpufreq_cpu_put(locks[i].policy);
		locks[i].policy = NULL;
	}
}

static int add_lock_range(unsigned int index, unsigned int first,
			  unsigned int last, unsigned int khz)
{
	unsigned int core;
	struct cpufreq_policy *policy = NULL;
	int rc;

	if (!khz)
		return 0;
	if (index >= ARRAY_SIZE(locks) || first > last || last >= nr_cpu_ids)
		return -EINVAL;

	for (core = first; core <= last && !policy; core++)
		policy = cpufreq_cpu_get(core);
	if (!policy)
		return -ENODEV;

	/* Other clients still participate in the policy constraints. */
	if (khz < policy->cpuinfo.min_freq || khz > policy->cpuinfo.max_freq) {
		rc = -EINVAL;
		goto put;
	}
	rc = freq_qos_add_request(&policy->constraints, &locks[index].ceiling,
				  FREQ_QOS_MAX, khz);
	if (rc < 0)
		goto put;

	locks[index].policy = policy;
	rc = freq_qos_add_request(&policy->constraints, &locks[index].floor,
				  FREQ_QOS_MIN, khz);
	return rc < 0 ? rc : 0;
put:
	cpufreq_cpu_put(policy);
	return rc;
}

static const char *parse_uint(const char *p, unsigned int *out)
{
	unsigned int val = 0;
	bool any = false;

	while (*p >= '0' && *p <= '9') {
		unsigned int d = (unsigned int)(*p - '0');

		if (val > (UINT_MAX - d) / 10U)
			return NULL;
		val = val * 10U + d;
		any = true;
		p++;
	}
	if (!any)
		return NULL;
	*out = val;
	return p;
}

/* Parse comma-separated "<first>-<last>:<khz>" or "<cpu>:<khz>" targets. */
static int apply_targets(const char *spec)
{
	const char *p = spec;
	unsigned int slot = 0;
	int rc;

	while (*p) {
		unsigned int first = 0, last = 0, khz = 0;

		if (*p == ',') {
			p++;
			continue;
		}
		p = parse_uint(p, &first);
		if (!p)
			return -EINVAL;
		if (*p == '-') {
			p = parse_uint(p + 1, &last);
			if (!p)
				return -EINVAL;
		} else {
			last = first;
		}
		if (*p != ':')
			return -EINVAL;
		p = parse_uint(p + 1, &khz);
		if (!p || (*p != ',' && *p != '\0'))
			return -EINVAL;
		if (khz) {
			if (slot >= ARRAY_SIZE(locks))
				return -EINVAL;
			rc = add_lock_range(slot++, first, last, khz);
			if (rc)
				return rc;
		}
		if (*p == ',')
			p++;
	}
	return slot ? 0 : -EINVAL;
}

static int __init sm8750_stress_qos_init(void)
{
	int rc;

	if (targets && targets[0]) {
		rc = apply_targets(targets);
	} else {
		if (!pdp0_khz && !pdp1_khz)
			return -EINVAL;
		rc = add_lock_range(0, 0, 5, pdp0_khz);
		if (!rc)
			rc = add_lock_range(1, 6, 7, pdp1_khz);
	}
	if (rc)
		clear_locks();
	return rc;
}

module_init(sm8750_stress_qos_init);
module_exit(clear_locks);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("Temporary CPU frequency floor and ceiling for SunTuner benchmark");
