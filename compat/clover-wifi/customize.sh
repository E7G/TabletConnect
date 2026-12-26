#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Private builds: pack.py substitutes the three pins below.
[ "$KSU" = true ] || abort "KernelSU required for the overlay variant"
[ "$(getprop ro.product.device)" = clover ] || abort "Wrong device"
[ "$(getprop ro.lineage.version)" = '@ROM@' ] || abort "Wrong ROM"
[ "$(getprop ro.build.version.sdk)" = 37 ] || abort "Wrong API"
[ "$(getprop ro.product.cpu.abi)" = arm64-v8a ] || abort "Wrong ABI"
[ "$(getenforce)" = Enforcing ] || abort "Expected enforcing"
[ "$(readlink -f /data/adb/metamodule)" = /data/adb/modules/hybrid_mount ] || abort "Missing Hybrid Mount"
[ ! -e /data/adb/metamodule/disable ] && [ ! -e /data/adb/metamodule/remove ] || abort "Inactive Hybrid Mount"
sha256sum /vendor/bin/hw/wpa_supplicant | grep -q '^@STOCK@ ' || abort "Unexpected stock build or active overlay"
[ -n "$MODPATH" ] || abort "Missing module directory"
dst="$MODPATH/system/vendor/bin/hw/wpa_supplicant"
[ -f "$dst" ] && [ ! -L "$dst" ] || abort "Missing file"
sha256sum "$dst" | grep -q '^@BUILT@ ' || abort "Unexpected replacement"
set_perm "$dst" 0 2000 0755 u:object_r:hal_wifi_supplicant_default_exec:s0
ls -Z "$dst" | grep -q 'u:object_r:hal_wifi_supplicant_default_exec:s0' || abort "Wrong label"
ui_print "Clover verified. Disable and reboot before a ROM update."
