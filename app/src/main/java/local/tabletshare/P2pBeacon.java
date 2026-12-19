// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import java.util.Locale;

/** Extract the P2P device identity, never the transmitter/BSSID. */
final class P2pBeacon {
    private P2pBeacon() {}

    static String owner(byte[] data) {
        if (data == null || data.length < 4 || data[0] != 0x50 || data[1] != 0x6f
                || (data[2] & 255) != 0x9a || data[3] != 9) return null;
        String found = null;
        for (int i = 4; i < data.length;) {
            if (data.length - i < 3) return null;
            int type = data[i++] & 255;
            int size = (data[i++] & 255) | ((data[i++] & 255) << 8);
            if (size > data.length - i) return null;
            if (type == 3 || type == 13) {
                if (type == 3 ? size != 6 : size < 17) return null;
                if ((data[i] & 1) != 0) return null;
                StringBuilder text = new StringBuilder(17);
                for (int j = 0; j < 6; j++) {
                    if (j != 0) text.append(':');
                    text.append(String.format(Locale.ROOT, "%02x", data[i + j] & 255));
                }
                String addr = text.toString();
                if (addr.equals("00:00:00:00:00:00") || addr.equals("02:00:00:00:00:00")
                        || (found != null && !found.equals(addr))) return null;
                found = addr;
            }
            i += size;
        }
        return found;
    }
}
