// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.account;

import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Locale;

/** Verify the type AND the exact selected device, after the X.509 issuer and validity checks. */
public final class PeerBinding {
    private PeerBinding() {}
    public static String verify(String subject, String uid, int type, String selected)
            throws GeneralSecurityException {
        if (type != 1 && type != 2 && type != 4 && type != 14 && type != 21) throw new GeneralSecurityException("不支持的对端类型");
        String[] fields = subject.split("\\.", -1);
        if (fields.length != 4 || !"CN=lyra".equals(fields[0]) ||
                !Integer.toString(type).equals(fields[3]) || !fields[2].matches("[a-zA-Z0-9_-]{43}"))
            throw new GeneralSecurityException("对端证书类型或格式不符");
        if (!subject.equals("CN=" + DeviceCsr.commonName(uid, fields[2], type)))
            throw new GeneralSecurityException("对端与平板的小米账号不一致");
        byte[] hash = Base64.getUrlDecoder().decode(fields[2]);
        if (hash.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(hash).equals(fields[2]))
            throw new GeneralSecurityException("证书设备标识无效");
        StringBuilder hex = new StringBuilder(64);
        for (byte b : hash) hex.append(String.format(Locale.ROOT, "%02X", b & 255));
        if (!hex.substring(0, 8).equalsIgnoreCase(selected))
            throw new GeneralSecurityException("证书与所选设备不一致");
        return hex.toString();
    }
}
