// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import static local.tabletshare.lyra.ContinuityText.*;
import static local.tabletshare.lyra.LyraProtocol.*;

final class PcTextCheck {
    private static void ok(boolean pass,String what){if(!pass)throw new AssertionError(what);}
    private static PcSendRoute pc(){return new PcSendRoute(4,"ABCD1234","ABCD1234"+"0".repeat(56));}
    private static PcTextWindow open(PcSendRoute route){
        PcTextWindow w=new PcTextWindow(route,10);
        ok(w.check(route,true,true,11)&&w.ready(11),"open");
        return w;
    }
    static void run() throws Exception {
        byte[] a=encode(1,"TC-OSS-CHECK-00000001");
        byte[] b=encode(2,"TC-OSS-CHECK-00000002");
        byte[] files=frame(new byte[]{0,2,0x36,44,0,1,0});
        PcSendRoute tab=PcSendRoute.forHandheld(2,"ABCD1234","ABCD1234"+"A".repeat(56));
        PcTextWindow tablet=open(tab);
        tablet.offer(a,12);
        ok(tablet.take(13).text.equals("TC-OSS-CHECK-00000001"),"tablet text");
        tablet.offer(files,14);
        ok(tablet.take(15)==null,"no files on text lane");
        tablet.offer(b,16);
        ok(!tablet.check(pc(),true,true,17)&&tablet.take(18)==null,"different route");
        ok(ClipboardFile.serviceFor(2).equals("com.milink.service:universalClipboard"),"tablet service");
        ok(ClipboardFile.serviceFor(21).equals("pcmanager:universalClipboard"),"computer service");
        ok(!ClipboardFile.supported("unknown:universalClipboard"),"unknown clipboard owner");
        ok(ClipboardFile.serviceFor(1).equals("com.milink.service:universalClipboard"),"phone service");
        try { ClipboardFile.serviceFor(3); throw new AssertionError(); } catch(IllegalArgumentException expected) {}
        System.out.println("PASS: phone file-only service and unsupported peer rejection");
        PcSendRoute route=pc();
        PcTextWindow w=new PcTextWindow(route,10);
        w.offer(a,11);
        ok(w.check(route,true,false,12)&&!w.ready(12),"notification not visible");
        ok(w.check(route,true,true,14)&&w.take(14)==null,"must not replay before permission");
        w.offer(a,15);
        ok("TC-OSS-CHECK-00000001".equals(w.take(16).text)&&w.take(16)==null,"once");
        w.offer(a,17);ok(w.take(17)==null,"duplicate");
        w.offer(b,18);w.offer(encode(126,"fixture"),19);w.offer(encode(0,"合成文本 🌐"),20);
        ok("合成文本 🌐".equals(w.take(21).text)&&w.take(22)==null,"burst and wrap");
        w.offer(b,23);w.offer(files,24);ok(w.take(25)==null,"new file cancels old text");
        w.offer(encode(3,"fixture"),26);
        ok(w.take(2026)==null,"stale queued clip");
        byte[] dual=frame(new byte[]{0,2,33,2,(byte)236,1,65,2,34,4,(byte)236,1,66});
        for(byte[] bad:new byte[][]{dual,files,new byte[0],frame(new byte[]{0,2,33,3,(byte)236,1,65})}){
            w.offer(bad,2100);ok(w.take(2100)==null,"ambiguous, malformed or preview");
        }
        ok(w.ready(9+PcTextWindow.DURATION_MS)&&!w.ready(10+PcTextWindow.DURATION_MS),"30 minute boundary");
        ok(!w.check(route,true,true,15),"no recovery after expiry");
        PcTextWindow invisible=new PcTextWindow(route,10);
        ok(!invisible.check(route,true,false,3010),"blocked notification");
        for(int mode=0;mode<7;mode++){
            PcSendRoute current=pc();
            PcTextWindow g=open(current);
            Thread worker=new Thread(()->g.offer(a,15));worker.start();worker.join();
            switch(mode){
             case 0:g.close();break;
             case 1:g.check(current,false,true,20);break;
             case 2:g.check(current,true,false,20);break;
             case 3:g.check(pc(),true,true,20);break;
             case 4:current.revoke();break;
             case 5:g.check(null,true,true,20);break;
             case 6:g.check(current,true,true,8);break;
            }
            g.offer(b,21);
            ok(!g.check(current,true,true,22)&&g.take(23)==null,"revoke "+mode);
        }
        PcTextWindow old=open(route),fresh=open(route);
        old.offer(a,15);old.close();
        ok(fresh.take(16)==null,"no delivery to replacement");
        fresh.offer(b,17);ok(fresh.take(18).sequence==2,"subsequent explicit grant");
        System.out.println("PASS: PC receive-only 30min grant, visible notification gate, lock/route revocation, latest only, no replay, file separation");
    }
}
