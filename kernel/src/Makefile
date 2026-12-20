# SPDX-License-Identifier: GPL-2.0-only
ifneq ($(filter smem473 sm8750-smem,$(SUN_TUNER_PLATFORM)),)
obj-m := sm8750_smem473_ro.o
else ifeq ($(SUN_TUNER_PLATFORM),sm89xx)
obj-m := sm8750_stress_qos.o qcom-scmi-ro.o
CFLAGS_qcom-scmi-ro.o += -DSUNTUNER_SM89XX
else ifeq ($(SUN_TUNER_PLATFORM),sm8850)
obj-m := sm8750_stress_qos.o qcom-scmi-ro.o
CFLAGS_qcom-scmi-ro.o += -DSUNTUNER_SM8850
else
obj-m := sm8750_acd_observer.o qcom-scmi-ro.o sm8750_pvc_corr_ro.o sm8750_stress_qos.o
endif
CFLAGS_qcom-scmi-ro.o += -I$(SCMI_PROTOCOL_DIR)
