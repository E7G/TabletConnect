#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Linux host test. Work on a clean git archive, never edit the caller's ROM.
set -eu
here=$(CDPATH='' cd "$(dirname "$0")" && pwd)
tree=$1
rev=4d70ee052a9f65038a24ec7ea2f2bb3f92b17277
test "$(git -C "$tree" rev-parse HEAD)" = "$rev" || {
    echo "Expected LineageOS wpa_supplicant_8 at $rev" >&2
    exit 1
}
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
git -C "$tree" archive --output="$tmp/base.tar" "$rev" src wpa_supplicant
cd "$tmp"
tar xf base.tar
git apply --check "$here/pc-ap.patch"
git apply "$here/pc-ap.patch"

# Android uses netinet/in6.h, glibc defines the same types in netinet/in.h.
mkdir netinet
printf '#include <netinet/in.h>\n' > netinet/in6.h
for profile in default clover no-aidl; do
    case "$profile" in
        default) set -- -DCONFIG_CTRL_IFACE_AIDL ;;
        clover) set -- -DCONFIG_CTRL_IFACE_AIDL -DCONFIG_XIAOMI_PC_WFD ;;
        no-aidl) set -- -DCONFIG_XIAOMI_PC_WFD ;;
    esac
    set -- "$@" -std=gnu17 -O1 -ffunction-sections -fdata-sections \
        -DIEEE8021X_EAPOL -DEAP_WSC -DCONFIG_AP -DCONFIG_WPS -DCONFIG_WPS2 -DCONFIG_P2P \
        -I. -Iwpa_supplicant -Isrc -Isrc/utils -Isrc/common
    echo "Testing $profile"
    cc "$@" -fsyntax-only wpa_supplicant/events.c wpa_supplicant/wpa_supplicant.c
    cc "$@" -E wpa_supplicant/wpa_supplicant.c > caller.i
    if grep -Fq 'P2P: provisioned PC AP mode' caller.i; then
        test "$profile" = clover
    else
        test "$profile" != clover
    fi
    echo "PASS: association branch marker ($profile)"
    cc "$@" -Wl,--gc-sections "$here/decision.c" \
        wpa_supplicant/p2p_supplicant.c wpa_supplicant/bss.c \
        src/common/ieee802_11_common.c src/common/wpa_common.c \
        src/utils/common.c src/utils/os_unix.c src/utils/wpa_debug.c src/utils/wpabuf.c \
        -o check
    ./check
done
git apply --reverse --check "$here/pc-ap.patch"
git apply --reverse "$here/pc-ap.patch"
mkdir original
tar xf base.tar -C original
diff -qr original/wpa_supplicant wpa_supplicant
echo 'PASS: patch reversal'
for device in clover other; do
    result=$(make --no-print-directory -sf - TARGET_DEVICE="$device" include_file="$here/clover.mk" <<'EOF'
soong_config_set_bool = $(eval SELECTED := $(1)/$(2)/$(3))
include $(include_file)
all:
	@echo "$(SELECTED)"
EOF
    )
    case "$device" in
        clover) test "$result" = wpa_supplicant_8/tabletconnect_pc_ap/true ;;
        other) test -z "$result" ;;
    esac
done
echo 'PASS: BoardConfig opt-in for clover only'
