# SPDX-License-Identifier: Apache-2.0
# Include from the clover device BoardConfig.mk only, after TARGET_DEVICE is set.
ifeq ($(TARGET_DEVICE),clover)
$(call soong_config_set_bool,wpa_supplicant_8,tabletconnect_pc_ap,true)
endif
