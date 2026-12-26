// SPDX-License-Identifier: BSD-3-Clause
/* Local decision tests only. No sockets, Wi-Fi calls, keys or Android IPC. */
#include "utils/includes.h"
#include "utils/common.h"
#include "common/ieee802_11_defs.h"
#include "common/wpa_common.h"
#include "config.h"
#include "wpa_supplicant_i.h"
#include "bss.h"
#include "p2p_supplicant.h"

static unsigned int checks;
#define CHECK(expr) do { checks++; if (!(expr)) { \
	printf("FAIL at %d: %s\n", __LINE__, #expr); return 1; } } while (0)

int main(void)
{
	static const u8 rsn[] = {
		48, 20, 1, 0, 0, 15, 172, 4, 1, 0, 0, 15, 172, 4,
		1, 0, 0, 15, 172, 2, 0, 0
	};
	static const u8 pc[] = { 221, 9, 0x80, 0xad, 0x16, 1, 1, 0, 0, 0, 0x30 };
	u8 ssid_name[] = "DIRECT-xyFixture";
	struct wpa_ssid net = { 0 };
	struct wpa_bss *b = calloc(1, sizeof(*b) + sizeof(rsn) + sizeof(pc));
	size_t i;
	CHECK(b != NULL);
	net.provisioned_pc_client = true;
	net.temporary = net.p2p_group = net.psk_set = 1;
	net.mode = WPAS_MODE_INFRA;
	net.proto = WPA_PROTO_RSN;
	net.key_mgmt = WPA_KEY_MGMT_PSK;
	net.pairwise_cipher = net.group_cipher = WPA_CIPHER_CCMP;
	net.ssid = ssid_name;
	net.ssid_len = b->ssid_len = sizeof(ssid_name) - 1;
	memcpy(b->ssid, net.ssid, net.ssid_len);
	b->freq = 5745;
	b->caps = WLAN_CAPABILITY_ESS | WLAN_CAPABILITY_PRIVACY;
	CHECK(os_get_reltime(&b->last_update) == 0);
	b->ie_len = sizeof(rsn) + sizeof(pc);
	memcpy(b->ies, rsn, sizeof(rsn));
	memcpy(b->ies + sizeof(rsn), pc, sizeof(pc));
#define PC() wpas_pc_ap_client(&net, b)
#if defined(CONFIG_XIAOMI_PC_WFD) && defined(CONFIG_CTRL_IFACE_AIDL)
	CHECK(PC());
	b->ie_len = sizeof(rsn); b->beacon_ie_len = sizeof(pc);
	CHECK(PC());
	b->beacon_ie_len = 0;
	for (i = 0; i < sizeof(rsn) + sizeof(pc); i++) {
		b->ie_len = i;
		CHECK(!PC());
	}
	b->ie_len = sizeof(rsn) + sizeof(pc);
	for (i = 0; i < 6; i++) {
		b->ies[sizeof(rsn) + i] ^= 0x80;
		CHECK(!PC());
		b->ies[sizeof(rsn) + i] ^= 0x80;
	}
	CHECK(!wpas_pc_ap_client(NULL, b));
	CHECK(!wpas_pc_ap_client(&net, NULL));
	b->ies[19] = 8; CHECK(!PC()); b->ies[19] = 2;
	b->ies[13] = 2; CHECK(!PC()); b->ies[13] = 4;
	b->ies[7] = 2; CHECK(!PC()); b->ies[7] = 4;
	b->freq = 5975; CHECK(!PC()); b->freq = 2412; CHECK(PC());
	b->last_update.sec -= 10; CHECK(!PC()); b->last_update.sec += 10;
	b->caps &= ~WLAN_CAPABILITY_PRIVACY; CHECK(!PC());
	b->caps |= WLAN_CAPABILITY_PRIVACY;
	b->ssid[8] ^= 1; CHECK(!PC()); b->ssid[8] ^= 1;
	net.bssid_set = 1; net.bssid[5] = 1; CHECK(!PC()); net.bssid_set = 0;
	net.key_mgmt = WPA_KEY_MGMT_WPS; CHECK(!PC());
	net.key_mgmt = WPA_KEY_MGMT_SAE; CHECK(!PC());
	net.key_mgmt = WPA_KEY_MGMT_PSK;
	net.psk_set = 0; CHECK(!PC()); net.psk_set = 1;
	net.p2p_group = 0; CHECK(!PC()); net.p2p_group = 1;
	net.p2p_persistent_group = 1; CHECK(!PC()); net.p2p_persistent_group = 0;
	net.temporary = 0; CHECK(!PC()); net.temporary = 1;
	net.mode = WPAS_MODE_P2P_GO; CHECK(!PC()); net.mode = WPAS_MODE_INFRA;
	CHECK(PC());
	net.provisioned_pc_client = false; CHECK(!PC());
#else
	CHECK(!PC());
#endif
	free(b);
	printf("PASS: %u offline PC-AP checks\n", checks);
	return 0;
}
