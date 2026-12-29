// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import static local.tabletshare.lyra.ContinuityText.*;
import static local.tabletshare.lyra.LyraProtocol.*;

public final class PcTextCheck {
    public static void main(String[] args)throws Exception{run();ReminderCheck.run();}
    private static void foreground(){
        final PcTextWindow.Foreground.Offer post=PcTextWindow.Foreground.Offer.POST;
        final PcTextWindow.Foreground.Offer skip=PcTextWindow.Foreground.Offer.SKIP;
        byte[] a=encode(125,"TC-OSS-CHECK-00000001"),b=encode(126,"TC-OSS-CHECK-00000002");
        byte[] c=encode(0,"TC-OSS-CHECK-00000003");
        byte[] other=frame(dynamic("notifi_trans",new byte[]{0},new byte[]{1}));
        byte[] file=frame(dynamic("universalClipboard",new byte[]{8,0,1},new byte[0]));
        for(boolean test:new boolean[]{false,true}){
            PcTextWindow.Foreground f=new PcTextWindow.Foreground(test);
            ok(f.offer(a,10)==post&&f.delay(10)==0&&f.take(10).sequence==125,"first immediately");
            ok(f.offer(b,11)==post&&f.delay(11)==249&&f.take(11)==null,"trailing copy scheduled");
            ok(f.offer(c,90)==skip&&f.offer(c,91)==skip,"one callback per burst");
            ok(f.offer(other,259)==skip&&f.delay(259)==1,"topic isolation");
            ok(f.delay(260)==0&&f.take(260).text.equals("TC-OSS-CHECK-00000003"),"latest wins on wrap");
            ok(f.offer(c,261)==skip&&f.take(510)==null,"no second write");
            for(byte[] invalid:new byte[][]{file,new byte[0],new byte[]{1,2,3}}){
                ok(f.offer(a,520)==post&&f.offer(invalid,521)==PcTextWindow.Foreground.Offer.INVALID,"cancel");
                ok(f.take(522)==null,"do not replay invalidated clip");
                ok(f.offer(b,523)==post,"fresh after invalidation");
                f.discard();
                ok(f.take(524)==null,"local send supersedes queued write");
            }
            ok(f.offer(a,525)==post&&f.take(2525)==null,"drop stalled panel");
            ok(f.offer(b,2526)==post,"offer before revoke");
            f.close();
            ok(f.take(2527)==null&&f.offer(c,2528)==skip,"no replay after pause");
        }
        PcTextWindow.Foreground test=new PcTextWindow.Foreground(true);
        ok(test.offer(a,1)==post&&test.offer(encode(2,"not a test marker"),2)==skip&&
           test.take(3)==null,"test marker isolation");
        PcTextWindow.Foreground burst=new PcTextWindow.Foreground(false);
        for(int i=0;i<1024;i++)ok(burst.offer(encode(i%127,"copy "+i),i)==(i==0?post:skip),"single task");
        ok(burst.take(1024).text.equals("copy 1023")&&burst.take(2000)==null,"latest only");
        System.out.println("PASS: foreground clipboard latest copy, 250ms boundary, marker, file, notification, pause, stale and burst");
    }
    private static void ok(boolean pass,String what){if(!pass)throw new AssertionError(what);}
    private static PcSendRoute pc(){return new PcSendRoute(4,"ABCD1234","ABCD1234"+"0".repeat(56));}
    private static PcTextWindow open(PcSendRoute route){
        PcTextWindow w=new PcTextWindow(route,10);
        ok(w.check(route,true,true,11)&&w.ready(11),"open");
        return w;
    }
    private static byte[] dynamic(String name,byte[] meta,byte[] body){
        byte[] tag=("topic.name:"+name).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return concat(new byte[]{0,-1,0,(byte)(3+tag.length),0,2,(byte)tag.length},tag,
            new byte[]{-2,(byte)((meta.length<<4)|3)},meta,
            body.length<127?new byte[]{(byte)body.length}:new byte[]{(byte)(128|(body.length&127)),(byte)(body.length>>>7)},body);
    }
    private static void phone()throws Exception{
        for(int type=-1;type<256;type++)
            ok(supportsPeer(type)==(type==1||type==2||type==4||type==14||type==21),"clipboard peer type");
        String full="1234ABCD"+"0".repeat(56);
        PcSendRoute route=PcSendRoute.forHandheld(1,"1234ABCD",full);
        byte[] marker="TC-OSS-CHECK-00000001".getBytes("UTF-8");
        byte[] clip=frame(dynamic("universalClipboard",new byte[]{6,(byte)236},marker));
        byte[] file=frame(dynamic("universalClipboard",new byte[]{8,0,1},new byte[0]));
        byte[] post=dynamic("notifi_trans",new byte[0],new byte[137]);
        byte[] update=frame(dynamic("notifi_trans",new byte[]{0},new byte[]{1}));
        byte[] unrelated=frame(post);
        PcTextWindow w=open(route);
        for(int reason=0;reason<4;reason++){
            PcTextWindow session=open(route);session.offer(clip,12);
            if(reason==0)session.check(route,false,true,13);
            if(reason==1)session.check(route,true,false,13);
            if(reason==2)session.close();
            if(reason==3)session.check(null,true,true,14);
            ok(!session.ready(14)&&session.take(14)==null,"revoked phone grant");
        }
        FileReminder slot=new FileReminder();
        slot.enable(true);
        w.offer(clip,20);
        slot.observe(file,20);
        Item shown=slot.peek(20);
        ok(shown!=null&&shown.files==2&&shown.text.isEmpty(),"file hint, no payload");
        for(byte[] event:new byte[][]{unrelated,update}){
            w.offer(event,24);slot.observe(event,24);
            ok(decode(event)==null&&fileNotice(event)==null,"no notice as clipboard");
        }
        Item text=w.take(25);
        ok(text!=null&&text.sequence==3&&text.text.equals("TC-OSS-CHECK-00000001"),"notification displaced pending phone text");
        // Waiting on an old file offer must never keep its authority when
        // a replacement is truncated or malformed. A standalone phone alert
        // instead leaves the exact selection intact.
        for(byte[] alert:new byte[][]{unrelated,update})
            ok(fileUpdate(alert)==null,"unrelated notification changed foreground selection");
        Item original=fileUpdate(file),replaced=fileUpdate(file);
        ok(original!=replaced&&original.files==2&&original.sequence==replaced.sequence,"new publication identity");
        ok(fileUpdate(clip).sequence==-2,"clipboard text did not invalidate files");
        for(int cut=0;cut<file.length;cut++){
            byte[] bad=java.util.Arrays.copyOf(file,cut);
            Item invalid=fileUpdate(bad);
            ok(invalid!=null&&invalid.sequence==-4&&invalid.files==0&&invalid.text.isEmpty(),"invalid picker "+cut);
            FileReminder cancel=new FileReminder();cancel.enable(true);
            cancel.observe(file,25);cancel.observe(bad,26);
            ok(cancel.peek(27)==null,"invalid background notice "+cut);
        }
        ok(fileUpdate(frame(concat(post,new byte[]{0}))).sequence==-4,"mixed malformed frame");
        System.out.println("PASS: picker and reminder agree on "+file.length+" cuts, reused sequence, text and unrelated phone alerts");
        ok(slot.peek(26)==shown&&slot.remaining(shown,26)==FileReminder.TTL_MS-6,"notification replaced or renewed file hint");
        w.offer(encode(4,"synthetic"),40);
        w.offer(update,2039);
        ok(w.take(2040)==null,"notification extended text expiry");
        slot.observe(clip,50);
        ok(slot.peek(51)==null,"real clipboard update must clear hint");
        byte[] mixed=frame(concat(post,new byte[]{2,33,4,(byte)236,1,65}));
        ok(decode(mixed).text.equals("A"),"coalesced clipboard not skipped");
        for(byte[] invalid:new byte[][]{frame(concat(post,new byte[]{0})),frame(java.util.Arrays.copyOf(post,post.length-1)),
                frame(dynamic("notifi_trans",new byte[]{8,0},marker)),new byte[0]}){
            slot.observe(file,60);slot.observe(invalid,61);ok(slot.peek(62)==null,"malformed update retained hint");
        }
        byte[] named=dynamic("universalClipboard",new byte[]{2,(byte)236},marker);
        byte[] misleading=frame(dynamic("universalClipboard-extra",new byte[]{2,(byte)236},marker));
        ok(decode(misleading)==null&&fileNotice(misleading)==null,"topic prefix confusion");
        int split=named.length-marker.length-5;
        byte[] gap=frame(concat(java.util.Arrays.copyOf(named,split),new byte[]{7,0,0},
            java.util.Arrays.copyOfRange(named,split,named.length)));
        ok(decode(gap)==null&&fileNotice(gap)==null,"stale name applied to later topic");
        w.offer(encode(6,"synthetic"),2100);
        PcSendRoute later=PcSendRoute.forHandheld(1,"1234ABCD",full);
        ok(!w.check(later,true,true,2101)&&w.take(2102)==null,"phone reconnect restored text");
        System.out.println("PASS: phone inline and dynamic clipboard, notification isolation, no TTL extension, malformed topics and reconnect");
    }
    private static void background() {
        String id="ABCD1234",full=id+"0".repeat(56),other=id+"F".repeat(56);
        for(int type:new int[]{1,2,4,14,21}){
            String pin=type+":"+full;
            ok(PcTextWindow.permits(true,id,type,full,pin,null,pin),"remember own device");
            ok(!PcTextWindow.permits(false,id,type,full,pin,null,pin),"master off");
            ok(!PcTextWindow.permits(true,id,type,full,pin,pin,pin),"peer paused");
            ok(!PcTextWindow.permits(true,id,type,full,null,null,pin),"forgotten");
            ok(!PcTextWindow.permits(true,id,type,full,pin,null,null),"no consent");
            ok(!PcTextWindow.permits(true,id,type,other,type+":"+other,null,pin),"short id collision");
            ok(!PcTextWindow.permits(true,id,type,full,pin,null,(type+1)+":"+full),"type change");
        }
        ok(!PcTextWindow.permits(true,id,8,full,"8:"+full,null,"8:"+full),"unsupported");
        PcTextWindow.Latest mux=new PcTextWindow.Latest();
        PcSendRoute pcRoute=pc(), phoneRoute=PcSendRoute.forHandheld(1,id,other);
        PcTextWindow pc=open(pcRoute),phone=open(phoneRoute);
        long t=24*60*60*1000L;
        byte[] a=encode(1,"TC-OSS-CHECK-00000001"), b=encode(1,"TC-OSS-CHECK-00000002");
        ok(mux.offer(pc,a,t)&&mux.offer(phone,b,t)&&!mux.offer(pc,a,t),"independent sequences");
        ok(mux.take(pc,t)==null&&mux.take(phone,t).text.endsWith("02"),"latest across peers");
        ok(mux.offer(pc,encode(2,"first"),t+1)&&mux.offer(phone,encode(2,"second"),t+2),"burst");
        phone.check(phoneRoute,false,true,t+3);
        ok(mux.take(phone,t+4)==null&&mux.take(pc,t+4)==null,"no fallback after lock");
        PcTextWindow fresh=new PcTextWindow(phoneRoute,t+5);
        ok(!mux.offer(fresh,a,t+6)&&fresh.check(phoneRoute,true,true,t+7),"no pre-notification");
        ok(mux.take(fresh,t+7)==null&&!mux.offer(phone,a,t+8),"old session silent");
        ok(mux.offer(fresh,b,t+9)&&mux.take(fresh,t+10).text.endsWith("02"),"new item after unlock");
        ok(mux.offer(pc,encode(3,"pending"),t+11),"queue");mux.clear();
        ok(mux.take(pc,t+12)==null,"local action wins");
        ok(mux.offer(pc,encode(4,"last"),t+13),"queue for revoked");
        pcRoute.revoke();
        ok(mux.take(pc,t+14)==null,"disconnect drops queued item");
        System.out.println("PASS: persistent clipboard consent, multi-peer ordering, unlock and reconnect");
    }
    // Pause the older callback after entry, exactly where foreground
    // notification dispatch may block one link but not its sibling.
    private static void reordered(){
        byte[] other=frame(dynamic("notifi_trans",new byte[]{0},new byte[]{1}));
        for(int i=0;i<127;i++){
            byte[] first=encode(i,"TC-OSS-CHECK-00000001");
            byte[] second=encode(i,"TC-OSS-CHECK-00000002");
            PcSendRoute phone=PcSendRoute.forHandheld(1,"1234ABCD","1234ABCD"+"0".repeat(56));
            for(int step=0;step<6;step++){
                PcTextWindow.Latest mux=new PcTextWindow.Latest();
                PcTextWindow a=open(phone),b=open(pc());
                long slow=mux.begin();
                if(step==2){
                    mux.clear();
                    ok(!mux.offer(a,first,100,slow)&&mux.take(a,101)==null,"local copy overtaken");
                    ok(mux.offer(a,second,100,mux.begin()),"new same-ms local successor");
                }else if(step==3){
                    ok(!mux.offer(b,other,101,mux.begin()),"notification treated as text");
                    ok(mux.offer(a,first,100,slow)&&mux.take(a,102)!=null,"unrelated notification won");
                }else{
                    long later=step==4?100:101;
                    ok(mux.offer(b,second,later,mux.begin()),"newer offer");
                    if(step==1)ok(mux.take(b,102).text.endsWith("02"),"immediate delivery");
                    if(step==5)b.close();
                    ok(!mux.offer(a,first,100,slow)&&mux.take(a,103)==null,"late copy");
                    if(step!=1&&step!=5)ok(mux.take(b,104).text.endsWith("02"),"newest lost");
                    else ok(mux.take(b,104)==null,"replay after close or take");
                }
            }
        }
        PcTextWindow.Latest mux=new PcTextWindow.Latest();
        PcTextWindow a=open(pc());
        long past=mux.begin();
        ok(mux.offer(a,encode(0,"new"),50,mux.begin()),"own copy");
        ok(!mux.offer(a,new byte[0],49,past)&&mux.take(a,55)!=null,"late invalid frame cleared newer copy");
        ok(!mux.offer(a,encode(1,"old"),49),"backwards arrival");
        ok(!mux.offer(a,encode(2,"unknown"),51,Long.MAX_VALUE),"unissued order");
        ok(mux.offer(a,encode(3,"newer"),55),"follow up");
        ok(mux.take(a,2055)==null,"callback extended expiry");
        System.out.println("PASS: clipboard cross-peer callback ordering, 762 interleavings, local clear, tied clocks and stale arrivals");
    }
    private static void publications(){
        String marker="TC-OSS-CHECK-00000001",other="TC-OSS-CHECK-00000002";
        int[] persisted={-1},writes={0};
        java.util.function.IntConsumer save=n->{persisted[0]=n;writes[0]++;};
        // Keep the destination alive while rebuilding the sender after each publication.
        PcTextWindow receiver=open(pc());
        for(int i=0;i<381;i++){
            ContinuityText.Publications process=new ContinuityText.Publications();
            long now=3000L+i*10L;
            int first=process.reserve(now,now,persisted[0],save);
            ok(first==i%127&&persisted[0]==first&&writes[0]==i+1,"durable sender number");
            ok(process.reserve(now,now+1,persisted[0],save)==first&&writes[0]==i+1,"one copy, two peers");
            ok(process.reserve(now-1,now+2,persisted[0],save)==-1&&writes[0]==i+1,"older event");
            byte[] wire=encode(first,marker);
            ok(receiver.offer(wire,now)&&!receiver.offer(wire,now+1),"restarted sender vs duplicate");
            ok(receiver.take(now+2).text.equals(marker)&&receiver.take(now+2)==null,"written once");
        }
        ContinuityText.Publications process=new ContinuityText.Publications();
        ok(process.reserve(0,12000,persisted[0],save)==0&&process.reserve(0,12001,persisted[0],save)==1,"manual shares");
        ok(process.reserve(40,13000,persisted[0],save)==2&&process.reserve(40,15000,persisted[0],save)==3,"no stale reuse");
        try{process.reserve(41,15001,persisted[0],n->{throw new IllegalStateException();});throw new AssertionError("write failure");}
        catch(IllegalStateException expected){}
        ok(process.reserve(41,15002,persisted[0],save)==4&&persisted[0]==4,"failed allocation not kept");
        PcTextWindow.Echo echo=new PcTextWindow.Echo();
        echo.record(marker,500);
        ok(echo.matches(marker,500)&&!echo.matches(other,501)&&echo.matches(marker,1999),"only same incoming copy");
        ok(!echo.matches(marker,2000)&&!echo.matches(marker,1999),"echo expired");
        echo.record(marker,2300);echo.record(other,2301);
        ok(echo.matches(other,2302)&&!echo.matches(marker,2302),"newest remote write");
        echo.clear();ok(!echo.matches(other,2303),"lock or stop");
        echo.record(other,2500);ok(!echo.matches(other,2499)&&!echo.matches(other,2501),"time reset");
        System.out.println("PASS: OS4 clipboard publication counter, 381 restarts, fan-out, wrap, storage failure and echo expiry");
    }
    static void run() throws Exception {
        reordered();
        publications();
        background();
        PcTextWindow.Outgoing out=new PcTextWindow.Outgoing(500);
        String marker="TC-OSS-CHECK-B82075AD";
        ok(!out.accept(500,510,marker)&&!out.accept(530,520,marker),"pre-bind and future rejected");
        ok(out.accept(521,522,marker)&&!out.accept(521,523,marker),"copy only once");
        ok(!out.accept(524,2524,marker)&&!out.accept(2525,2526,null),"stale or null");
        ok(!out.accept(2527,2527,"字".repeat(683))&&!out.accept(2528,2528,"  "),"bytes not chars");
        ok(out.accept(2529,4528,"字".repeat(682)+"A"),"exact max");
        out.close();
        ok(!out.accept(4529,4530,marker),"closed");
        System.out.println("PASS: ROM clipboard fresh outbound, age, size, lock and replay");
        foreground();
        phone();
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
        System.out.println("PASS: Xiaomi phone file service and unsupported peer rejection");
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
        ok(w.ready(10+1800000L)&&w.ready(10+604800000L),"must stay active beyond 30 minutes");
        w.close();
        ok(!w.check(route,true,true,15),"no recovery after close");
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
        System.out.println("PASS: PC receive-only persistent preference, visible notification gate, lock/route revocation, latest only, no replay, file separation");
    }
}
