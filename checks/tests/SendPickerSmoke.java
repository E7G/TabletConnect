// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import local.tabletshare.lyra.PcSendRoute;

public final class SendPickerSmoke {
    private static int count;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("send selection: " + count);
        count++;
    }
    private static PcSendRoute route(int type) {
        String id = "1234ABCD", full = id + "0".repeat(56);
        return type < 3 ? PcSendRoute.forHandheld(type,id,full) : new PcSendRoute(type,id,full);
    }
    public static void main(String[] args) {
        check(!SendPicker.discover(true,true,false,true));
        check(!SendPicker.discover(false,false,false,true));
        check(!SendPicker.discover(false,true,true,false));
        check(SendPicker.discover(false,true,true,true));
        check(SendPicker.discover(false,true,false,false));
        check(SendPicker.nearby(1,false,false,false));
        check(!SendPicker.nearby(1,false,true,false));
        check(!SendPicker.nearby(1,false,false,true));
        check(!SendPicker.nearby(1,true,false,false));
        check(SendPicker.valid(null,null,false,false,true));
        check(!SendPicker.valid(null,null,true,true,true));
        check(!SendPicker.valid(null,null,false,false,false));
        for (int type : new int[]{1,2,4,14,21}) {
            PcSendRoute a=route(type), b=route(type);
            check(SendPicker.nearby(type,false,false,false)==(type==1));
            check(SendPicker.valid(a,a,false,false,false));
            check(SendPicker.valid(a,a,true,true,false));
            check(!SendPicker.valid(a,a,true,false,false));
            check(!SendPicker.valid(a,b,false,false,true));
            check(!SendPicker.valid(a,null,false,false,true));
            check(!SendPicker.valid(null,b,false,false,true));
            a.revoke();
            check(!SendPicker.valid(a,a,true,true,false));
            check(!SendPicker.valid(a,a,false,false,true));
        }
        System.out.println("PASS: send picker (" + count + " checks)");
    }
}
