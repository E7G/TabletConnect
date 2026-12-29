// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.Arrays;
import static local.tabletshare.lyra.ContinuityText.*;
import static local.tabletshare.lyra.LyraProtocol.*;

final class ReminderCheck {
    private static void check(boolean b){if(!b)throw new AssertionError("file reminder");}
    static void run(){
        FileReminder a=new FileReminder(),b=new FileReminder();
        byte[] files=frame(new byte[]{0,2,0x36,44,0,1,0});
        byte[] text=encode(23,"only synthetic");
        a.observe(files,1);
        check(a.peek(2)==null);
        a.enable(true); b.enable(true);
        a.observe(files,10);b.observe(files,10);
        Item first=a.peek(20);
        check(a.remaining(first,20)==FileReminder.TTL_MS-10 && b.remaining(first,20)==0);
        check(first.sequence==22 && first.files==2 && first.text.isEmpty());
        check(b.take(first,30)==null && b.peek(30)!=null);
        a.observe(files,40); // wrapping sequence must not restore a previous grant
        check(a.remaining(first,40)==0);
        check(a.take(first,50)==null);
        Item second=a.peek(60);
        for (int type:new int[]{1,2,4,14,21}) {
            String id="AABBCCDD",full=id.repeat(8);
            PcSendRoute shown=type<=2?PcSendRoute.forHandheld(type,id,full):new PcSendRoute(type,id,full);
            PcSendRoute next=type<=2?PcSendRoute.forHandheld(type,id,full):new PcSendRoute(type,id,full);
            check(FileReminder.matchesSelection(shown,shown,a,a,null,null));
            check(FileReminder.matchesSelection(shown,shown,a,a,second,second));
            check(!FileReminder.matchesSelection(shown,shown,a,a,first,second));
            check(!FileReminder.matchesSelection(shown,shown,a,a,null,second));
            check(!FileReminder.matchesSelection(shown,shown,a,a,first,null));
            check(!FileReminder.matchesSelection(shown,next,a,a,second,second));
            check(!FileReminder.matchesSelection(shown,shown,a,b,second,second));
            check(!FileReminder.matchesSelection(shown,shown,null,null,null,null));
            shown.revoke();
            check(!FileReminder.matchesSelection(shown,shown,a,a,second,second));
        }
        System.out.println("PASS: file picker 45 route, channel, reminder replacement and revocation checks");
        check(a.take(second,70)==second && a.take(second,80)==null);
        check(a.remaining(second,71)==0);
        a.observe(files,90);
        a.observe(text,100);
        check(a.peek(101)==null);
        a.observe(files,110);
        a.enable(false); // lock, disconnect, user switch, foreground takeover
        a.enable(true);
        check(a.peek(120)==null);
        a.observe(files,1000);
        check(a.peek(90999)!=null && a.peek(91000)==null);
        a.observe(files,2000);
        check(a.peek(1999)==null);
        a.observe(files,30);
        a.observe(frame(new byte[]{0,2,0x36,46,0,(byte)236,0}),35);
        check(a.peek(40)==null);
        // No decoding of preview bytes, even malformed UTF-8.
        byte[] invalidUtf=frame(new byte[]{0,2,0x26,44,(byte)236,1,(byte)255});
        check(fileNotice(invalidUtf).sequence==-2 && decode(invalidUtf)==null);
        for(byte[] malformed:new byte[][]{
            concat(files,bytes(8,bytes(1,new byte[]{0,2,33,1,0,0}))),
            concat(files,number(1,4)),concat(files,new byte[]{(byte)255}),
            concat(files,new byte[]{18,(byte)128,(byte)255,127})}){
            check(fileNotice(malformed)==null);
        }
        for(int cut=0;cut<files.length;cut++)check(fileNotice(Arrays.copyOf(files,cut))==null);
        // File marker alone, retained even after the actual frame is wiped.
        a.observe(files,6000);
        Arrays.fill(files,(byte)0);
        check(a.peek(6001).files==2 && a.peek(6001).text.isEmpty());
        System.out.println("PASS: opt-in file markers, no text previews, expiry, replacement, lock, separate sessions and one-shot claim");
    }
}
