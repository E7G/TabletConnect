// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.net.Inet4Address;
import java.net.InetAddress;

final class EndpointRules {
    private EndpointRules() {}

    static boolean usable(InetAddress ip) {
        if (!(ip instanceof Inet4Address) || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                || ip.isMulticastAddress() || ip.isAnyLocalAddress()) return false;
        byte[] bytes = ip.getAddress();
        int a = bytes[0] & 255, b = bytes[1] & 255;
        if (a == 198 && (b == 18 || b == 19)) return false;
        // Only local LAN destinations. Discovery metadata isn't authentication.
        return ip.isSiteLocalAddress();
    }

    static String kind(int type) {
        switch (type) {
            case 1: return "手机";
            case 2: return "平板";
            case 4: case 14: case 21: return "电脑";
            default: return "其他设备";
        }
    }

    static String label(LyraAdvertisement adv) {
        String plain = adv.deviceName.replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        if (plain.isEmpty() || plain.equals("[encoded device name]") || plain.indexOf('\ufffd') >= 0)
            return kind(adv.deviceType) + " " + adv.deviceId.substring(4);
        return plain;
    }
}
