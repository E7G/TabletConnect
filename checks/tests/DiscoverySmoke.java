// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public final class DiscoverySmoke {
    private static void check(boolean b) { if (!b) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        DiscoveryRoundCheck.run();
        ReconnectPolicy.Discovery watch=new ReconnectPolicy.Discovery();
        String mobile="1:"+"A".repeat(64),computer="4:"+"B".repeat(64);
        var missing=java.util.List.of(mobile,computer);
        check(watch.next(missing,0,true,5)==120000 && watch.next(missing,0,false,5)==61000);
        watch.disconnected(computer,false,100);
        check(!watch.due(computer,4099)&&watch.due(mobile,100)&&watch.due(computer,4100));
        watch.disconnected(mobile,true,200);
        check(watch.next(missing,200,true,0)==850&&watch.due(mobile,1050));
        watch.connected(mobile);
        check(watch.next(missing,1100,true,0)==3000);
        watch.disconnected(computer,false,4100);
        check(!watch.due(computer,12099)&&watch.due(computer,12100));
        check(watch.due("4:"+"B".repeat(63)+"C",4100)&&!watch.due(null,4100));
        watch.retain(java.util.List.of(mobile));
        check(watch.due(computer,4100));
        for(int i=0;i<20;i++)watch.disconnected(computer,false,15000);
        check(!watch.due(computer,134999)&&watch.due(computer,135000));
        watch.reset();
        check(watch.due(computer,15001));
        System.out.println("PASS: per-binding discovery backoff, independent devices, awake watch, sleep budget, reset");
        for (String ip : new String[]{"127.0.0.1","0.0.0.0","169.254.1.2","198.18.0.1","198.19.240.1","224.0.0.251","::1","8.8.8.8"})
            check(!EndpointRules.usable(InetAddress.getByName(ip)));
        for (String ip : new String[]{"10.0.0.1","172.16.1.1","192.168.0.1"})
            check(EndpointRules.usable(InetAddress.getByName(ip)));
        for(int type:new int[]{1,2,4,14,21,50}) {
            byte[] msg = {0,0,(byte)type,1,2,3,4,10,3,1,1,2,2,3,65,10,66};
            LyraAdvertisement adv = LyraAdvertisement.fromTxt(Base64.getEncoder().encode(msg));
            check(adv.kcpPort==258 && adv.deviceId.equals("01020304"));
            check(EndpointRules.label(adv).equals("AB"));
            String expect=type==1?"手机":type==2?"平板":type==50?"其他设备":"电脑";
            check(expect.equals(EndpointRules.kind(adv.deviceType)));
            msg[1]=8;
            check(EndpointRules.label(LyraAdvertisement.parse(msg)).equals(expect+" 0304"));
            msg[13]=5;
            try { LyraAdvertisement.parse(msg); throw new AssertionError(); }
            catch (IllegalArgumentException ok) {}
        }
        System.out.println("PASS: endpoint filtering, labels, ports, malformed advertisements");
    }
}
