// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.*;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.WfdCheck.*;

public final class PcDisplaySmoke implements PcProjection.Display {
    final List<byte[]> replies=new ArrayList<>();
    boolean active=true,extended;
    int plays,stops,changes,expectedHeight=1080;
    InetAddress local,peer;
    SynergyProtocol.Stream stream;
    public boolean active(){return active;}
    boolean videoOpen;
    int confirmed;
    public void releaseConfirmed(){confirmed++;}
    public boolean videoOpen(){return videoOpen;}
    public void status(String text){}
    public void observed(int type,boolean input){}
    PcProjection.Panel panel=new PcProjection.Panel(1920,1200,1.4f);
    public int width(){return panel.width;}
    public int height(){return panel.height;}
    public int dockWidth(){return panel.dock;}
    DirectUpgrade.Join join;
    public DirectUpgrade.Join direct(){if(join==null)throw new AssertionError();return join;}
    public void mode(boolean extend){extended=extend;}
    public void resize(int w,int h){ok(w==1280&&h==720);changes++;}
    String reason;
    public void stopped(String reason){stops++;active=false;this.reason=reason;}
    public void play(InetAddress a,InetAddress b,int port,int w,int h){
        ok(local.equals(a)&&peer.equals(b)&&port==7236&&w==1920&&h==expectedHeight);plays++;
    }
    PcDisplaySmoke()throws Exception{
        local=InetAddress.getByName("192.168.49.2");peer=InetAddress.getByName("192.168.49.1");
        stream=new SynergyProtocol.Stream(this,replies::add);
        stream.attachDisplay(local,peer);
    }
    static byte[] frame(int tag,byte[] body){return LyraDesktopProtocol.frame(37,bytes(tag,body));}
    // Fixed vectors, independent of our serializer and production type constants.
    static void wireTypes()throws Exception{
        PcDisplaySmoke pc=new PcDisplaySmoke();
        byte[] extend={0x25,6,0,0,0,10,4,10,2,16,1};
        pc.stream.receive(extend);
        byte[] reply={0x25,13,0,0,0,18,11,8,-128,15,16,-80,9,24,84,32,-80,9};
        ok(pc.extended&&pc.replies.size()==1&&Arrays.equals(reply,pc.replies.get(0)));
        ok(Arrays.equals(PcProjection.exit(),new byte[]{0x25,4,0,0,0,34,2,8,2}));
        PcDisplaySmoke other=new PcDisplaySmoke();
        byte[] ctrl=extend.clone();ctrl[0]=0x35;
        other.stream.receive(ctrl);
        ok(!other.extended&&other.replies.isEmpty()&&other.plays==0);
        other.stream.receive(extend);
        ok(other.extended&&other.replies.size()==1);
        System.out.println("PASS: PC display wire type 37, fixed request/reply/exit vectors; ignore Ctrl 53");
    }
    static byte[] confirm(int port){return frame(3,concat(number(1,1920),number(2,1080),number(3,port)));}
    static void reject(byte[] packet,boolean init)throws Exception{
        PcDisplaySmoke pc=new PcDisplaySmoke();
        if(init)pc.stream.receive(frame(1,bytes(1,new byte[0])));
        try{pc.stream.receive(packet);throw new AssertionError();}catch(IOException expected){ok(pc.plays==0);}
    }
    static void control(boolean extend)throws Exception{
        PcDisplaySmoke pc=new PcDisplaySmoke();
        byte[] ask=frame(1,bytes(1,extend?number(2,1):new byte[0]));
        pc.stream.receive(LyraDesktopProtocol.frame(44,bytes(1,new byte[0])));
        pc.stream.receive(LyraDesktopProtocol.frame(36,bytes(2,new byte[0])));
        ok(pc.replies.isEmpty()&&pc.plays==0);
        for(byte b:ask)pc.stream.receive(new byte[]{b});
        ok(pc.extended==extend&&pc.replies.size()==1);
        ok(Arrays.equals(pc.replies.get(0),frame(2,concat(number(1,1920),number(2,1200),number(3,84),number(4,1200)))));
        pc.stream.receive(concat(ask,confirm(7236),confirm(7236)));
        ok(pc.plays==1&&pc.replies.size()==2);
        pc.stream.receive(frame(4,concat(number(1,3),bytes(2,number(2,extend?0:1)))));
        ok(pc.extended!=extend);
        pc.stream.receive(frame(4,concat(number(1,4),number(3,1280),number(4,720))));
        ok(pc.changes==1);
        pc.stream.receive(frame(5,new byte[0]));
        ok(pc.stops==0&&pc.active&&pc.changes==1&&pc.plays==1);
        byte[] fresh=frame(3,concat(number(1,1280),number(2,720),number(3,7236)));
        pc.stream.receive(fresh);
        ok(pc.changes==1&&pc.plays==1);
        try{pc.stream.receive(confirm(7237));throw new AssertionError("retarget");}
        catch(IOException expected){ok(pc.plays==1&&pc.stops==0);}
        // Invalid control fails closed in the live transport. Exercise exit
        // separately on a clean frame boundary.
        pc.stream=new SynergyProtocol.Stream(pc,pc.replies::add);
        pc.stream.attachDisplay(pc.local,pc.peer);
        pc.stream.receive(PcProjection.exit());
        pc.stream.receive(ask);
        ok(pc.stops==1&&pc.replies.size()==2);
    }
    static void splitConfirm(boolean extend,boolean stateFirst)throws Exception{
        PcDisplaySmoke pc=new PcDisplaySmoke();
        byte[] ask=frame(1,bytes(1,extend?number(2,1):new byte[0]));
        byte[] size=frame(3,concat(number(1,1920),number(2,1080)));
        byte[] resolution=frame(4,concat(number(1,4),number(3,1920),number(4,1080)));
        byte[] port=frame(3,number(3,7236));
        pc.stream.receive(ask);
        pc.stream.receive(stateFirst?resolution:size);
        ok(pc.plays==0&&pc.changes==0);
        pc.stream.receive(port);
        ok(pc.extended==extend&&pc.plays==1&&pc.changes==0);
        pc.stream.receive(frame(5,new byte[0]));
        pc.stream.receive(frame(3,concat(number(1,1280),number(2,720))));
        ok(pc.changes==1&&pc.plays==1);
        pc.stream.receive(port);
        ok(pc.plays==1&&pc.changes==1&&pc.stops==0);
        try{pc.stream.receive(frame(3,number(3,7237)));throw new AssertionError("changed port");}
        catch(IOException expected){ok(pc.plays==1&&pc.stops==0);}
    }
    static void sourceNotices(boolean extend)throws Exception{
        for(int state:new int[]{6,7}){
            PcDisplaySmoke pc=new PcDisplaySmoke();
            byte[] notice=frame(4,number(1,state));
            byte[] request=frame(1,bytes(1,number(2,extend?1:0)));
            pc.stream.receive(concat(notice,request,notice,confirm(7236),notice));
            ok(pc.active&&pc.stops==0&&pc.extended==extend&&pc.plays==1&&pc.replies.size()==1);
            pc.stream.receive(concat(PcProjection.exit(),notice,request,confirm(7236)));
            ok(!pc.active&&pc.stops==1&&pc.plays==1&&pc.replies.size()==1);
        }
    }
    static void pauseWindow(boolean extend)throws Exception{
        for(int state:new int[]{0,2,5})for(int elapsed:new int[]{4999,5000}){
            PcDisplaySmoke pc=new PcDisplaySmoke();
            PcProjection p=new PcProjection(pc,pc.local,pc.peer,pc.replies::add);
            p.message(bytes(1,bytes(1,number(2,extend?1:0))),100);
            byte[] endpoint=bytes(3,concat(number(1,1920),number(2,1080),number(3,7236)));
            p.message(endpoint,200);
            p.message(bytes(5,new byte[0]),300);
            p.message(bytes(5,new byte[0]),4200);
            p.message(endpoint,4300);
            ok(!p.ended()&&pc.active&&pc.plays==1&&pc.changes==0&&pc.replies.size()==1);
            p.message(bytes(4,number(1,state)),4200+elapsed);
            ok(p.ended()&&!pc.active&&pc.stops==1);
            ok(pc.reason.equals(state==0?"电脑已锁屏，投屏已停止":
                state==5&&elapsed>=5000?"电脑未能建立显示连接":"电脑已结束投屏"));
            p.message(endpoint,10000);
            ok(pc.plays==1&&pc.changes==0&&pc.stops==1);
        }
    }
    public static void main(String[] args)throws Exception {
        PcProjection.ExitGuard guard=new PcProjection.ExitGuard();
        guard.ended("pc1",1000);
        ok(guard.quiet("pc1",28200)&&!guard.quiet("pc2",28200)&&!guard.quiet(null,28200));
        ok(guard.quiet("pc1",45999)&&!guard.quiet("pc1",46000));
        PcProjection.ExitGuard.Exit earlier=guard.ended("pc1",50000);
        PcProjection.ExitGuard.Exit latest=guard.ended("pc1",51000);
        guard.ended("pc2",51000);
        ok(!guard.confirmed("pc1",earlier)&&!guard.confirmed("pc2",latest)&&guard.quiet("pc1",51611));
        ok(guard.confirmed("pc1",latest)&&!guard.confirmed("pc1",latest)&&guard.quiet("pc2",51612));
        for(long t:new long[]{612,10424,16112,17534})ok(!guard.quiet("pc1",51000+t));
        System.out.println("PASS: clean display reopen at release and 3 observed retries, stale and cross-PC ACK ignored");
        for(boolean extend:new boolean[]{true,false}){
            sourceNotices(extend);
            pauseWindow(extend);
            PcDisplaySmoke once=new PcDisplaySmoke();
            once.panel=new PcProjection.Panel(extend?1200:1920,extend?1920:1200,1.75f);
            byte[] request=frame(1,bytes(1,number(2,extend?1:0)));
            once.stream.receive(concat(request,confirm(7236),confirm(7236)));
            ok(Arrays.equals(once.replies.get(0),frame(2,concat(number(1,1920),number(2,1200),number(3,105),number(4,1200)))));
            ok(once.plays==1&&once.stops==0);
            byte[] pause=frame(5,new byte[0]);
            once.stream.receive(concat(pause,pause,confirm(7236),confirm(7236)));
            ok(once.plays==1&&once.changes==0&&once.stops==0);
            once.stream.receive(concat(PcProjection.exit(),request,confirm(7236),PcProjection.exit()));
            ok(once.stops==1&&once.plays==1&&once.replies.size()==1);
        }
        System.out.println("PASS: OS4 PC states 6/7 do not end or restart the session; explicit EXIT still closes once");
        System.out.println("PASS: OS4 CastPause renews UI grace only; no decoder reset, 4999/5000 ms, terminal events still close, no restart");
        wireTypes();
        ok(Arrays.equals(PcProjection.viewport(1200,1920,1920,1200,false,false),new int[]{90,1200,1920}));
        ok(Arrays.equals(PcProjection.viewport(1920,1200,1920,1200,false,false),new int[]{0,1920,1200}));
        ok(Arrays.equals(PcProjection.viewport(1200,1920,1920,1080,false,false),new int[]{90,1080,1920}));
        ok(Arrays.equals(PcProjection.viewport(1200,1920,1920,1080,true,true),new int[]{270,1200,2133}));
        // The PC may switch to a portrait desktop without changing the
        // tablet orientation. SinkPCView.W centers it, it doesn't turn it.
        ok(Arrays.equals(PcProjection.viewport(1920,1200,1080,1920,false,false),new int[]{0,675,1200}));
        ok(Arrays.equals(PcProjection.viewport(1200,1920,1080,1920,false,true),new int[]{270,1200,675}));
        ok(Arrays.equals(PcProjection.viewport(1920,1200,1600,899,false,false),new int[]{0,1920,1078}));
        for(boolean extend:new boolean[]{false,true}){
            PcDisplaySmoke pc=new PcDisplaySmoke();
            pc.stream.receive(frame(1,bytes(1,number(2,extend?1:0))));
            pc.stream.receive(confirm(7236));
            byte[] empty=frame(4,number(1,4));
            byte[] noHeight=frame(4,concat(number(1,4),number(3,1280),number(4,0)));
            byte[] layout=frame(4,concat(number(1,4),number(3,1280),number(4,720)));
            pc.stream.receive(concat(empty,noHeight,layout,empty,layout));
            ok(pc.plays==1&&pc.changes==1&&pc.stops==0&&pc.replies.size()==1);
            pc.stream.receive(PcProjection.exit());
            ok(pc.stops==1);
        }
        System.out.println("PASS: OS4 PC layout, stable orientation, no-op zero height, duplicate geometry and exit");
        for(boolean fallback:new boolean[]{false,true}){
            ByteArrayOutputStream net=new ByteArrayOutputStream();
            WfdControl rtsp=new WfdControl("192.168.49.1",7236,4444,net,true);
            rtsp.preferTcp();
            push(rtsp,req("OPTIONS",71,""));
            answer(rtsp,1,"");
            push(rtsp,req("GET_PARAMETER",72,"wfd_client_rtp_ports\r\n"));
            push(rtsp,req("SET_PARAMETER",73,"wfd_trigger_method: SETUP\r\n"));
            ok(net.toString("US-ASCII").contains("RTP/AVP/TCP;interleaved=0-1"));
            if(fallback){
                push(rtsp,"RTSP/1.0 461 Unsupported Transport\r\nCSeq: 2\r\n\r\n".getBytes("US-ASCII"));
                ok(net.toString("US-ASCII").contains("RTP/AVP/UDP;unicast;client_port=4444-4445"));
                answer(rtsp,3,"Session: test\r\nTransport: RTP/AVP/UDP;unicast;server_port=5532-5533\r\n");
                ok(!rtsp.interleaved()&&rtsp.feedbackPort()==5533);continue;
            }
            answer(rtsp,2,"Session: test\r\nTransport: RTP/AVP/TCP;interleaved=0-1\r\n");
            answer(rtsp,3,"");
            byte[] payload=new byte[12];payload[3]=36;
            byte[] packet=concat(new byte[]{36,0,0,12},payload);
            push(rtsp,packet);
            byte[] coalesced=concat(new byte[]{36,1,0,4,0,0,0,0},req("GET_PARAMETER",74,""),packet);
            rtsp.feed(coalesced,coalesced.length);
            ok(rtsp.interleaved()&&rtsp.playing()&&Arrays.equals(payload,rtsp.takeRtp())&&
                Arrays.equals(payload,rtsp.takeRtp())&&rtsp.takeRtp()==null);
            rtsp.discard();
        }
        System.out.println("PASS: landscape fit/fill, TCP interleaving, RTCP split, 461 fallback");
        control(true);control(false);
        splitConfirm(true,false);splitConfirm(false,true);
        PcDisplaySmoke fallback=new PcDisplaySmoke();
        fallback.expectedHeight=1200;
        fallback.stream.receive(frame(1,bytes(1,number(2,1))));
        fallback.stream.receive(frame(3,number(3,7236)));
        fallback.stream.receive(frame(3,concat(number(1,0),number(2,0),number(3,7236))));
        ok(fallback.plays==1&&fallback.changes==0&&fallback.stops==0);
        fallback.stream.receive(frame(5,new byte[0]));
        fallback.stream.receive(frame(3,number(3,7236)));
        ok(fallback.plays==1&&fallback.changes==0&&fallback.stops==0);
        reject(frame(3,number(1,1920)),true);
        reject(frame(3,number(2,1080)),true);
        reject(frame(3,concat(number(1,1920),number(3,7236))),true);
        reject(frame(3,number(3,80)),true);
        reject(frame(3,number(3,7236)),false);
        PcDisplaySmoke revoked=new PcDisplaySmoke();
        revoked.stream.receive(frame(1,bytes(1,number(2,1))));
        revoked.stream.receive(frame(3,concat(number(1,1920),number(2,1080))));
        revoked.active=false;
        revoked.stream.receive(frame(3,number(3,7236)));
        ok(revoked.plays==0&&revoked.changes==0);
        System.out.println("PASS: split PC size / port, early resolution, repeated port, pinned session and revoke");
        reject(confirm(7236),false);reject(confirm(0),true);reject(confirm(65536),true);
        reject(frame(1,bytes(1,number(2,2))),false);
        reject(frame(3,concat(number(1,5000),number(2,720),number(3,7236))),true);
        PcDisplaySmoke closing=new PcDisplaySmoke();
        closing.stream.receive(frame(1,bytes(1,new byte[0])));
        closing.active=false;closing.stream.receive(confirm(7236));ok(closing.plays==0);
        ByteArrayOutputStream tx=new ByteArrayOutputStream();
        WfdControl w=new WfdControl("192.168.49.1",7236,4444,tx,true);
        WfdControl.VideoProfile profile=new WfdControl.VideoProfile(1280,800);
        String modes="wfd_video_bitrate\r\nwfd_current_video_info\r\n";
        push(w,req("GET_PARAMETER",1,modes));
        ok(!tx.toString("US-ASCII").contains("wfd_"));
        WfdControl phone=new WfdControl("192.168.49.1",7236,4444,tx);
        try{phone.offer(profile);throw new AssertionError();}catch(IllegalStateException expected){}
        WfdControl low=new WfdControl("192.168.49.1",7236,4444,tx,true);
        List<WfdControl.Stage> stages=new ArrayList<>();
        low.trace(stages::add);
        low.offer(profile);
        push(low,req("GET_PARAMETER",2,"wfd_video_bitrate\r\n"));
        ok(!tx.toString("US-ASCII").contains("wfd_current_video_info"));
        push(low,req("GET_PARAMETER",3,modes));
        String limits="wfd_video_bitrate: 3000000\r\nwfd_current_video_info: 1280 800 30 3000000\r\n";
        ok(tx.toString("US-ASCII").endsWith(limits));
        push(low,req("SET_PARAMETER",4,limits));
        ok(stages.containsAll(Arrays.asList(WfdControl.Stage.M3_RATE_OFFER,WfdControl.Stage.M3_SIZE_OFFER,
            WfdControl.Stage.M4_RATE_MATCH,WfdControl.Stage.M4_SIZE_MATCH)));
        tx.reset();
        push(w,req("GET_PARAMETER",5,"wfd_content_SP_protection\r\nwfd_video_formats\r\n"));
        ok(tx.toString("US-ASCII").contains("000000a0")&&!tx.toString("US-ASCII").contains("SP_protection"));
        try{push(w,req("SET_PARAMETER",6,"wfd_content_protection: HDCP2.1 port=7777\r\n"));throw new AssertionError();}
        catch(IOException expected){}
        byte[] unit=new byte[720];unit[3]=1;unit[4]=0x65;
        int[] frames={0};
        ProtectedAvc.Output output=new ProtectedAvc.Output(){
            public void accessUnit(byte[] b){ok(Arrays.equals(b,unit));frames[0]++;}
            public void needIdr(){throw new AssertionError();}
        };
        List<byte[]> batch=WfdFixtures.pcPackets(unit,65534);
        Collections.swap(batch,1,2);
        try(ProtectedAvc mux=ProtectedAvc.pcDirect(output)){
            for(byte[] b:batch)mux.packet(b,b.length);
        }
        ok(frames[0]==1);
        try(ProtectedAvc encrypted=new ProtectedAvc(new byte[32],output)){
            for(byte[] b:batch)encrypted.packet(b,b.length);
            throw new AssertionError();
        }catch(IOException expected){}
        try(ProtectedAvc pc=ProtectedAvc.pcDirect(output)){
            for(byte[] b:WfdFixtures.packets(unit,new byte[32],0,true))pc.packet(b,b.length);
            throw new AssertionError();
        }catch(IOException expected){}
        ok(frames[0]==1);
        // A burst can be reordered well beyond the phone's 16 datagram window.
        byte[] large=new byte[18000]; large[3]=1; large[4]=0x65;
        int[] results={0,0};
        ProtectedAvc.Output check=new ProtectedAvc.Output(){
            public void accessUnit(byte[] b){ok(Arrays.equals(large,b));results[0]++;}
            public void needIdr(){results[1]++;}
        };
        try(ProtectedAvc pc=ProtectedAvc.pcDirect(check)){
            List<byte[]> burst=WfdFixtures.pcPackets(large,65500);
            byte[] late=burst.remove(1);
            for(byte[] packet:burst)pc.packet(packet,packet.length,1L);
            pc.packet(late,late.length,2L);
            ok(results[0]==1&&results[1]==0);
            burst=WfdFixtures.pcPackets(large,65500+burst.size()+1);
            burst.remove(1);
            for(byte[] packet:burst)pc.packet(packet,packet.length,3L);
            pc.expire(3L+ProtectedAvc.HOLD_NS);
            ok(results[0]==1&&results[1]==1&&pc.takeGaps().equals("_R1_T0_N0_F0"));
        }
        System.out.println("PASS: PC reordering across wrap, missing RTP expires and never emits partial PES");
        List<byte[]> nacks=new ArrayList<>();
        try(ProtectedAvc pc=ProtectedAvc.pcDirect(check)){
            pc.feedback(123,nacks::add);
            List<byte[]> burst=WfdFixtures.pcPackets(large,65534);
            for(int j=0;j<burst.size();j++){
                if(j==1||j==2)continue;
                byte[] packet=burst.get(j);
                pc.packet(packet,packet.length,1L);
            }
            pc.expire(23000000L);
            ok(nacks.size()==2&&Arrays.equals(nacks.get(0),new byte[]{-127,-51,0,3,0,0,0,123,0,0,0,42,-1,-1,0,1}));
            for(int j:new int[]{2,1}){
                byte[] again=burst.get(j);
                pc.packet(again,again.length,34000000L);
            }
            ok(results[0]==2&&results[1]==1&&pc.takeGaps().equals("_R0_T0_N2_F1"));
        }
        System.out.println("PASS: negotiated RTCP pair, bounded NACK, repair across sequence wrap after 34ms");
        try(ProtectedAvc pc=ProtectedAvc.pcDirect(check)){
            byte[] first=WfdFixtures.pcPackets(large,65535).get(0);
            byte[] jump=WfdFixtures.pcPackets(large,199).get(0);
            ok(pc.packet(first,first.length)&&pc.packet(jump,jump.length));
            ok(!pc.packet(first,first.length)&&!pc.packet(first,1));
            first[8]^=1;
            ok(!pc.packet(first,first.length));
            ok(pc.takePacketStats().equals("_D199_G199_X1_V1_A1"));
            ok(pc.takePacketStats().equals("_D0_G0_X0_V0_A0"));
        }
        System.out.println("PASS: PC M3 size/rate negotiation, native + phone isolation and long burst loss classification");
        testLongLoss(149,true);
        testLongLoss(212,true);
        testLongLoss(149,false);
        testMpt();
        testExtendFormats();
        testRuntimeVideoMode();
        testAutomaticVideo();
        testPcTeardown();
        testEarlyExit();
        testMptRepairCredit();
        testMptReader();
        testLargePES();
        System.out.println("PASS: PC paced feedback across 149/212 missing packets and wrap; hard timeout when unanswered");
        System.out.println("PASS: PC display negotiation, mode change, pause + resume, pinned port, revocation, RTP profile separation");
    }
    private static void testLargePES()throws Exception{
        // Last bounded value, first overflow, reordering, a missing
        // fragment, no marker, other payload type and plain UDP.
        for(int mode=0;mode<8;mode++){
            byte[] avc=new byte[mode==0?65532:mode==1?65533:81920];
            new Random(15).nextBytes(avc);
            avc[0]=avc[1]=avc[2]=0;avc[3]=1;avc[4]=0x65;
            int[] count=new int[2];
            try(ProtectedAvc mux=ProtectedAvc.pcDirect(new ProtectedAvc.Output(){
                public void accessUnit(byte[] data){ok(Arrays.equals(avc,data));count[0]++;}
                public void needIdr(){count[1]++;}
            })){
                if(mode!=6)mux.mptBoundaries();
                int start=65531;
                List<byte[]> packets=WfdFixtures.pcPackets(avc,start);
                int end=packets.size()-1;
                if(mode!=4)packets.get(end)[1]=(byte)(mode==5?0xe0:0xa1);
                if(mode==2||mode==3)Collections.swap(packets,end,end-1);
                if(mode==7)packets.get(4)[1]=(byte)0xa1;
                for(int j=0;j<=end;j++){
                    if(mode==3&&j==end)break;
                    byte[] packet=packets.get(j);
                    ok(mux.packet(packet,packet.length,0L));
                    if(j<end)ok(count[0]==0);
                }
                if(mode==3){
                    mux.expire(25_000_000L);
                    ok(count[0]==0&&count[1]==1);
                }else if(mode>=4&&mode<=6){
                    ok(count[0]==0);
                    byte[] next=WfdFixtures.pcPackets(avc,start+end+1).get(0);
                    ok(mux.packet(next,next.length,0L)&&count[0]==1&&count[1]==0);
                    if(mode!=6)ok(mux.takePacketStats().endsWith("_M0_W1"));
                }else{
                    ok(count[0]==1&&count[1]==0);
                    ok(mux.takePacketStats().endsWith(mode==0?"_M0_W0":"_M1_W0"));
                }
            }
        }
        System.out.println("PASS: MPT large PES final picture, 16-bit boundary, wrap, reordering, gap and UDP isolation");
    }
    private static void testMptRepairCredit()throws Exception{
        // Synthetic gaps up to the largest distance observed on a real
        // 80-credit window. No screen data. Hold consumption until repair.
        for(int gap=79;gap>=1;gap--){
            int[] delivered={0},feedback={-1,-1,-1};
            try(MptVideo r=new MptVideo(4660,(buf,n)->{
                java.nio.ByteBuffer ack=java.nio.ByteBuffer.wrap(buf,0,n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                feedback[0]=ack.getShort(n-18)&65535;
                feedback[1]=ack.getInt(n-8);
                feedback[2]=ack.getInt(n-12);
            },(payload,n)->{
                ok(n==12&&(payload[11]&255)==delivered[0]++);
                return true;
            })){
                r.batchAcks=true;
                byte[] media={36,0,0,12,(byte)128,33,0,0,0,0,0,0,0,0,0,0};
                for(int i=1;i<=gap;i++){
                    media[15]=(byte)i;
                    byte[] packet=segment(4660,i,media);
                    r.receive(packet,packet.length);
                }
                r.flushDue(Long.MAX_VALUE);
                ok(delivered[0]==0&&feedback[1]==0);
                int before=feedback[0];
                media[15]=0;
                byte[] repair=segment(4660,0,media);
                r.receive(repair,repair.length);
                ok(delivered[0]==gap+1&&feedback[1]==gap+1&&feedback[2]==0);
                if(feedback[0]>before)throw new AssertionError("Repair ACK reopened "+feedback[0]+
                    " slots vs "+before+" while releasing "+delivered[0]+" packets");
                ok(feedback[0]>=32);
                ok(r.takeStats().contains("_V"+(gap>=2?1:0)+"_K"+(gap/2)+"_N0"));
                media[15]=(byte)(gap+1);
                byte[] next=segment(4660,gap+1,media);
                r.receive(next,next.length);
                r.flushDue(Long.MAX_VALUE);
                ok(feedback[0]==80&&feedback[1]==gap+2&&delivered[0]==gap+2);
            }
        }
        System.out.println("PASS: MPT repair ACK charges buffered prefix before publication, distances 1..79, full credit after drain");
        // Real socket, same 78-segment displacement observed during motion.
        // Honor the advertised credit once, with the consumer still stalled.
        InetAddress loop=InetAddress.getLoopbackAddress();
        try(DatagramSocket tx=new DatagramSocket(0,loop);
            DatagramSocket rx=new DatagramSocket(0,loop)){
            tx.connect(loop,rx.getLocalPort());
            tx.setSoTimeout(1000);
            rx.setSoTimeout(2);
            rx.connect(loop,tx.getLocalPort());
            try(MptVideo.Reader reader=new MptVideo.Reader(rx,4660)){
                int credit=0;
                byte[] media={36,0,0,12,(byte)128,33,0,0,0,0,0,0,0,0,0,0};
                for(int i=0;i<79;i++){
                    int sn=(i+1)%79;
                    media[15]=(byte)sn;
                    byte[] packet=segment(4660,sn,media);
                    tx.send(new DatagramPacket(packet,packet.length));
                    byte[] buf=new byte[48];
                    java.nio.ByteBuffer ack=java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    do{tx.receive(new DatagramPacket(buf,buf.length));}while(ack.getInt(12)!=sn);
                    ok(ack.getInt(16)==(sn==0?79:0));
                    credit=ack.getShort(6)&65535;
                }
                ok(credit==41);
                for(int i=79;i<79+credit;i++){
                    media[15]=(byte)i;
                    byte[] packet=segment(4660,i,media);
                    tx.send(new DatagramPacket(packet,packet.length));
                }
                for(int i=0;i<79+credit;i++){
                    byte[] data=null;
                    for(int retry=0;retry<100&&data==null;retry++)data=reader.poll(true);
                    ok(data!=null&&data.length==12&&(data[11]&255)==i);
                }
                ok(reader.poll(false)==null);
                System.out.println("PASS: MPT UDP loopback release 79, follow-on credit "+credit+", delivered "+(79+credit)+" in order");
            }
        }
    }
    private static void testMptReader()throws Exception{
        List<byte[]> acks=new ArrayList<>();
        try(MptVideo rx=new MptVideo(4660,(buf,n)->acks.add(Arrays.copyOf(buf,n)),(buf,n)->true)){
            rx.batchAcks=true;
            byte[] joined=new byte[0];
            for(int i=0;i<19;i++)joined=concat(joined,segment(4660,i,new byte[]{36,1,0,4,1,2,3,4}));
            rx.receive(joined,joined.length);
            rx.flushDue(Long.MAX_VALUE);
            ok(acks.size()==3&&acks.get(0).length==8*24&&acks.get(1).length==8*24);
            int expected=0;
            for(byte[] b:acks){
                java.nio.ByteBuffer packet=java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for(int pos=0;pos<b.length;pos+=24){
                    ok(packet.getInt(pos)==4660&&packet.get(pos+4)==82&&packet.getInt(pos+8)==123456);
                    ok(packet.getInt(pos+12)==expected&&packet.getInt(pos+16)==expected+1);
                    expected++;
                }
            }
            ok(expected==19);
        }
        System.out.println("PASS: 19 MPT acknowledgments packed into 3 datagrams with exact SN, TS and cumulative UNA");
        acks.clear();
        try(MptVideo rx=new MptVideo(4660,(buf,n)->acks.add(Arrays.copyOf(buf,n)),(buf,n)->true)){
            rx.batchAcks=true;
            byte[] data={36,1,0,4,1,2,3,4};
            byte[] first=segment(4660,1,data);
            rx.receive(first,first.length);
            ok(acks.size()==1&&acks.get(0).length==24);
            byte[] tail=new byte[0];
            for(int i=2;i<=65;i++)tail=concat(tail,segment(4660,i,data));
            rx.receive(tail,tail.length);
            ok(acks.size()==3&&acks.get(1).length==32*24&&acks.get(2).length==32*24);
            byte[] repair=segment(4660,0,data);
            rx.receive(repair,repair.length);
            ok(acks.size()==4);
            int count=0;
            for(byte[] b:acks){
                java.nio.ByteBuffer packet=java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for(int pos=0;pos<b.length;pos+=24){
                    int sn=++count%66;
                    ok(packet.getInt(pos+8)==123456&&packet.getInt(pos+12)==sn);
                    ok(packet.getInt(pos+16)==(sn==0?66:0));
                }
            }
            ok(count==66);
        }
        System.out.println("PASS: immediate MPT hole and repair ACK; 65 reordered segments use 3 datagrams, no false UNA");
        acks.clear();
        try(MptVideo rx=new MptVideo(4660,(buf,n)->acks.add(Arrays.copyOf(buf,n)),(buf,n)->true)){
            rx.batchAcks=true;
            byte[] data={36,1,0,4,1,2,3,4};
            // 40 missing, then 40 buffered. Report each advancing UNA.
            byte[] burst=new byte[0];
            for(int i=0;i<80;i++)burst=concat(burst,segment(4660,(i+40)%80,data));
            rx.receive(burst,burst.length);
            ok(acks.size()==42);
            int seen=0;
            for(byte[] b:acks){
                java.nio.ByteBuffer packet=java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for(int pos=0;pos<b.length;pos+=24){
                    int sn=(seen++ +40)%80;
                    ok(packet.getInt(pos+8)==123456&&packet.getInt(pos+12)==sn);
                    ok(packet.getInt(pos+16)==(sn>=40?0:sn==39?80:sn+1));
                }
            }
            ok(seen==80&&rx.takeStats().contains("_F42_L39_"));
        }
        System.out.println("PASS: MPT advances credit immediately during a 40-segment repair");
        acks.clear();
        try(MptVideo rx=new MptVideo(4660,(buf,n)->acks.add(Arrays.copyOf(buf,n)),(buf,n)->true)){
            rx.batchAcks=true;
            byte[] data={36,1,0,4,1,2,3,4};
            rx.idle(System.nanoTime());
            byte[] bad=segment(4661,1,data);
            rx.receive(bad,bad.length);
            rx.idle(System.nanoTime()+100_000_000L);
            ok(acks.isEmpty());
            long t=System.nanoTime();
            byte[] ahead=segment(4660,1,data);
            rx.receive(ahead,ahead.length);
            rx.idle(t+31_000_000L);
            ok(acks.size()==1);
            long reminder=System.nanoTime()+35_000_000L;
            rx.idle(reminder);
            rx.idle(reminder+500_000_000L);
            ok(acks.size()==2&&Arrays.equals(acks.get(0),acks.get(1)));
            byte[] first=segment(4660,0,data);
            rx.receive(first,first.length);
            rx.idle(reminder+600_000_000L);
            ok(acks.size()==3);
            byte[] later=segment(4660,3,data);
            rx.receive(later,later.length);
            rx.idle(reminder+50_000_000L);
            ok(acks.size()==4);
            rx.idle(reminder+101_000_000L);
            ok(acks.size()==5&&Arrays.equals(acks.get(3),acks.get(4)));
            ok(rx.takeStats().endsWith("_N2"));
        }
        System.out.println("PASS: MPT silent gap re-ACK only for buffered segments, rate limited, stopped on repair");
        MptVideo.Backlog backlog=new MptVideo.Backlog();
        backlog.add(true,0xffffffff);backlog.add(true,0);backlog.add(true,1);
        ok(backlog.take(true,0xffffffff,1));
        ok(backlog.take(true,0,24_000_000L));
        ok(!backlog.take(true,1,500_000_000L));
        backlog.add(true,2);backlog.add(false,3);
        ok(!backlog.take(true,2,250_000_000L));
        backlog.add(true,3);
        ok(!backlog.take(false,3,250_000_000L));
        backlog.reset();
        ok(!backlog.take(false,1,500_000_000L));
        System.out.println("PASS: catch-up by local queue and newer end markers, independent of RTP clock rate");
        ok(MptVideo.credit(0,0)==80&&MptVideo.credit(32,16)==56&&MptVideo.credit(0,240)==32);
        ok(MptVideo.credit(511,0)==1&&MptVideo.credit(512,0)==0);
        InetAddress loop=InetAddress.getLoopbackAddress();
        try(DatagramSocket tx=new DatagramSocket(0,loop);
            DatagramSocket rx=new DatagramSocket(0,loop)){
            tx.setSoTimeout(900);
            rx.setSoTimeout(2);
            rx.connect(loop,tx.getLocalPort());
            try(MptVideo.Reader reader=new MptVideo.Reader(rx,0x1234)){
                byte[] data={36,1,0,4,1,2,3,4};
                byte[] late=segment(0x1234,1,data);
                long start=System.nanoTime();
                tx.send(new DatagramPacket(late,late.length,loop,rx.getLocalPort()));
                byte[] ack=new byte[24],again=new byte[24];
                tx.receive(new DatagramPacket(ack,24)); // Simulate lost return path.
                tx.receive(new DatagramPacket(again,24));
                long elapsed=(System.nanoTime()-start)/1_000_000L;
                ok(elapsed>=31&&Arrays.equals(ack,again));
                byte[] first=segment(0x1234,0,data);
                tx.send(new DatagramPacket(first,first.length,loop,rx.getLocalPort()));
                tx.receive(new DatagramPacket(ack,24));
                ok(java.nio.ByteBuffer.wrap(ack).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(16)==2);
                tx.setSoTimeout(140);
                try{tx.receive(new DatagramPacket(again,24));throw new AssertionError();}
                catch(SocketTimeoutException expected){}
                System.out.println("PASS: loopback MPT dropped first gap report, repeated at "+elapsed+" ms, then silent");
            }
        }
        try(DatagramSocket tx=new DatagramSocket(0,loop);
            DatagramSocket rx=new DatagramSocket(0,loop)){
            tx.setSoTimeout(1500);
            rx.setSoTimeout(3);
            rx.connect(loop,tx.getLocalPort());
            byte[] frame=new byte[44000];frame[3]=1;frame[4]=0x65;
            List<byte[]> burst=WfdFixtures.pcPackets(frame,65200);
            try(MptVideo.Reader reader=new MptVideo.Reader(rx,0x1234)){
                // Consumer intentionally does not poll until every ACK is in.
                for(int sn=0;sn<burst.size();sn++){
                    byte[] b=segment(0x1234,sn,concat(new byte[]{36,0,0,(byte)200},burst.get(sn)));
                    tx.send(new DatagramPacket(b,b.length,loop,rx.getLocalPort()));
                    DatagramPacket packet=new DatagramPacket(new byte[48],48);
                    tx.receive(packet);
                    java.nio.ByteBuffer ack=java.nio.ByteBuffer.wrap(packet.getData()).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    ok(ack.getInt(12)==sn&&ack.getInt(16)==sn+1);
                    if(sn==0)ok(ack.getShort(6)==80);
                    if(sn>100)ok(ack.getShort(6)==32);
                }
                for(byte[] expected:burst)ok(Arrays.equals(reader.poll(true),expected));
                ok(reader.poll(false)==null);
            }
            ok(!rx.isClosed());
        }
        System.out.println("PASS: MPT ACKs continue through 240 packets while video consumer is stalled");
    }
    private static byte[] segment(int id,int sn,byte[] data){
        return java.nio.ByteBuffer.allocate(24+data.length).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(id).put((byte)81).put((byte)0).putShort((short)256)
            .putInt(123456).putInt(sn).putInt(0).putInt(data.length).put(data).array();
    }
    private static void testExtendFormats()throws Exception{
        String base="wfd_video_formats: 38 00 03 08 000000a0 00000000 00000000 ";
        String pad="wfd_video_formats: 41 00 03 08 00000020 00000100 00000000 ";
        for(int i=0;i<8;i++){
            ByteArrayOutputStream wire=new ByteArrayOutputStream();
            WfdControl w=new WfdControl("192.168.49.1",7236,4444,wire,true);
            boolean[] extend={i!=1};
            if(i!=2)w.offer(new WfdControl.VideoProfile(1280,i==3?720:800,()->extend[0]));
            if(i==4)w.preferTcp();
            List<WfdControl.Stage> log=new ArrayList<>();
            w.trace(log::add);
            String fields="wfd_video_formats\r\nwfd_client_rtp_ports\r\nwfd_current_video_info\r\n"+
                (i==5?"":i==6?"wfd_mpt_enable: 0\r\n":"wfd_mpt_enable\r\n");
            if(i==7){
                push(w,req("GET_PARAMETER",0,"wfd_mpt_enable: 1\r\nwfd_client_rtp_ports\r\n"));
                fields="wfd_video_formats\r\nwfd_current_video_info\r\n";
            }
            push(w,req("GET_PARAMETER",1,fields));
            String line=wire.toString("US-ASCII");
            boolean exact=i==0||i==7;
            ok(log.contains(WfdControl.Stage.M3_VESA_800)==exact);
            ok(line.contains(exact?pad:base)&&!line.contains(exact?base:pad));
            if(!exact)continue;
            ok(line.contains("wfd_current_video_info: 1280 800 30 3000000\r\n"));
            ok(line.contains("RTP/AVP/MPT;unicast"));
            // Native type/index and both bitmaps must agree. Rank the
            // progressive landscape choices like the PC, not by field order.
            int[][] modes={{0,5,1280,720},{0,7,1920,1080},{1,8,1280,800},{1,28,1920,1200}};
            String[] cols=line.split("wfd_video_formats: ")[1].split(" ");
            int nativeMode=Integer.parseInt(cols[0],16);
            int best=0,fallback=0;
            for(int[] m:modes){
                int mask=Integer.parseUnsignedInt(cols[4+m[0]],16);
                if((mask&(1<<m[1]))==0)continue;
                int area=m[2]*m[3];
                best=Math.max(best,area);
                if(m[0]==0)fallback=Math.max(fallback,area);
                if(area==1280*800)ok(nativeMode==(m[1]<<3|m[0]));
            }
            ok(best==1280*800&&fallback==1280*720);
            String selected=i==0?"41 00 01 08 00000000 00000100":"28 00 01 08 00000020 00000000";
            push(w,req("SET_PARAMETER",2,"wfd_video_formats: "+selected+" 00000000 00 0000 0000 00 none none\r\n"));
            ok(log.contains(i==0?WfdControl.Stage.M4_VESA_800:WfdControl.Stage.M4_CEA_720));
            push(w,req("SET_PARAMETER",3,"wfd_video_formats: none\r\n"));
            ok(log.contains(WfdControl.Stage.M4_FORMAT_OTHER));
            wire.reset();
            extend[0]=false;
            push(w,req("GET_PARAMETER",4,"wfd_video_formats\r\n"));
            ok(wire.toString("US-ASCII").contains(base));
        }
        System.out.println("PASS: extend VESA 800p30 and CEA fallback; clone, TCP, UDP, original size and other ratios unchanged");
    }
    private static void testEarlyExit()throws Exception{
        for(int mode=0;mode<6;mode++){
            ByteArrayOutputStream wire=new ByteArrayOutputStream();
            List<WfdControl.Stage> log=new ArrayList<>();
            WfdControl w=new WfdControl("192.168.49.1",7236,4444,wire,mode!=5);
            w.trace(log::add);
            push(w,req("OPTIONS",10,""));answer(w,1,"");
            push(w,req("SET_PARAMETER",11,"wfd_trigger_method: SETUP\r\n"));
            ok(!w.requestStop()); // an unconfirmed SETUP is not a local session
            byte[] trigger=req("SET_PARAMETER",22,"wfd_trigger_method: TEARDOWN\r\n");
            if(mode==4){
                push(w,trigger);
                ok(w.done()&&!log.contains(WfdControl.Stage.TEARDOWN_SENT));
                continue;
            }
            answer(w,2,"Session: early;timeout=30\r\nTransport: RTP/AVP/UDP;unicast;server_port=5532-5533\r\n");
            wire.reset();
            if(mode==5){
                ok(!w.requestStop());
                push(w,trigger);
                ok(w.done()&&!log.contains(WfdControl.Stage.TEARDOWN_SENT));
                continue;
            }
            if(mode==0)ok(w.requestStop());
            if(mode==2){
                push(w,"RTSP/1.0 455 Rejected\r\nCSeq: 3\r\n\r\n".getBytes("US-ASCII"));
                ok(log.contains(WfdControl.Stage.REJECTED)&&w.ending());
            }else if(mode==3){
                push(w,req("TEARDOWN",21,""));
                ok(w.done()&&!log.contains(WfdControl.Stage.TEARDOWN_SENT));
                continue;
            }
            if(mode==0)answer(w,3,""); // raced with local cancellation
            push(w,trigger);
            ok(w.ending()&&!w.playing());
            if(mode==1)answer(w,3,""); // raced with remote trigger
            answer(w,4,"");
            push(w,trigger);
            w.finishPc(new ByteArrayInputStream(new byte[0]),new byte[128]);
            String out=wire.toString("US-ASCII");
            ok(w.done()&&out.contains("CSeq: 4\r\nSession: early\r\n")&&!out.contains("wfd_idr_request"));
            ok(!log.contains(WfdControl.Stage.PLAY_OK)&&log.contains(WfdControl.Stage.TEARDOWN_ACK));
            ok(Collections.frequency(log,WfdControl.Stage.TEARDOWN_SENT)==1);
        }
        System.out.println("PASS: PC exits between SETUP and PLAY reply, one session teardown, no late start, phone unchanged");
    }
    private static void testPcTeardown()throws Exception{
        for(int mode=0;mode<6;mode++){
            ByteArrayOutputStream wire=new ByteArrayOutputStream();
            List<WfdControl.Stage> log=new ArrayList<>();
            WfdControl w=new WfdControl("192.168.49.1",7236,4444,wire,mode!=5);
            w.trace(log::add);
            ok(!w.requestStop());
            push(w,req("OPTIONS",10,""));answer(w,1,"");
            push(w,req("SET_PARAMETER",11,"wfd_trigger_method: SETUP\r\n"));
            answer(w,2,"Session: 789;timeout=30\r\nTransport: RTP/AVP/UDP;unicast;server_port=5532-5533\r\n");
            answer(w,3,"");answer(w,4,"");wire.reset();
            byte[] trigger=req("SET_PARAMETER",22,"wfd_trigger_method: TEARDOWN\r\n");
            if(mode==5){
                ok(!w.requestStop());
                push(w,trigger);
                ok(w.done()&&!log.contains(WfdControl.Stage.TEARDOWN_SENT));
                continue;
            }
            if(mode!=1)ok(w.requestStop());
            if(mode<=1){
                // Either socket can win the race with the PC's CAST_EXIT.
                push(w,trigger);push(w,trigger);
                ok(w.ending()&&!w.playing());
                answer(w,4,"");ok(!w.done());
                answer(w,5,"");
                ok(w.ending()&&!w.playing());
                w.finishPc(new ByteArrayInputStream(new byte[0]),new byte[128]);
                ok(w.done()&&log.contains(WfdControl.Stage.TEARDOWN_ACK));
            }else if(mode==2){
                push(w,req("TEARDOWN",23,""));
                ok(w.done()&&!log.contains(WfdControl.Stage.TEARDOWN_SENT));
                continue;
            }else{
                // Real loopback TCP, no display data. Late M8 trigger vs.
                // silent source: only the latter must hit the deadline.
                try(ServerSocket srv=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
                    Socket source=new Socket(srv.getInetAddress(),srv.getLocalPort());
                    Socket sink=srv.accept()){
                    sink.setSoTimeout(4);
                    if(mode==3){
                        source.getOutputStream().write(concat(trigger,
                            "RTSP/1.0 200 OK\r\nCSeq: 5\r\n\r\n".getBytes("US-ASCII")));
                        source.shutdownOutput();
                    }
                    long start=System.nanoTime();
                    w.finishPc(sink.getInputStream(),new byte[37]);
                    ok(w.done()&&System.nanoTime()-start<1_500_000_000L);
                    ok(log.contains(mode==3?WfdControl.Stage.TEARDOWN_ACK:WfdControl.Stage.TEARDOWN_TIMEOUT));
                }
            }
            ok(Collections.frequency(log,WfdControl.Stage.TEARDOWN_SENT)==1);
            String out=wire.toString("US-ASCII");
            ok(out.contains("TEARDOWN rtsp://192.168.49.1:7236/wfd1.0/streamid=0 RTSP/1.0\r\nCSeq: 5\r\nSession: 789\r\n\r\n"));
            if(mode!=4)ok(out.startsWith("RTSP/1.0 200 OK\r\nCSeq: 22\r\n\r\n"));
        }
        System.out.println("PASS: PC M8 request once, trigger before/after EXIT, direct teardown, split TCP ACK, silent deadline, phone unchanged");
        for(int chunk:new int[]{1,37,4096})testLateTeardown(chunk);
    }
    private static void testLateTeardown(int chunk)throws Exception{
        // A real bidirectional loopback: the PC sends its stop trigger
        // immediately after answering our TEARDOWN. It must receive 200
        // on its own CSeq, not another TEARDOWN, and see FIN, not RST.
        try(ServerSocket srv=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
            Socket source=new Socket(srv.getInetAddress(),srv.getLocalPort());
            Socket sink=srv.accept()){
            source.setSoTimeout(2500);sink.setSoTimeout(4);
            List<WfdControl.Stage> log=new ArrayList<>();
            WfdControl w=new WfdControl("192.168.49.1",7236,4444,sink.getOutputStream(),true);
            w.trace(log::add);
            push(w,req("OPTIONS",10,""));answer(w,1,"");
            push(w,req("SET_PARAMETER",11,"wfd_trigger_method: SETUP\r\n"));
            answer(w,2,"Session: 789\r\nTransport: RTP/AVP/UDP;unicast;server_port=5532-5533\r\n");
            answer(w,3,"");answer(w,4,"");ok(w.requestStop());
            java.util.concurrent.FutureTask<Void> drain=new java.util.concurrent.FutureTask<>(()->{
                w.finishPc(sink.getInputStream(),new byte[chunk]);
                sink.shutdownOutput();
                return null;
            });
            new Thread(drain).start();
            BufferedReader reader=new BufferedReader(new InputStreamReader(source.getInputStream(),"US-ASCII"));
            String line;
            do{line=reader.readLine();ok(line!=null);}while(!line.startsWith("TEARDOWN "));
            ok("CSeq: 5".equals(reader.readLine()));
            ok("Session: 789".equals(reader.readLine())&&"".equals(reader.readLine()));
            source.getOutputStream().write(concat("RTSP/1.0 200 OK\r\nCSeq: 5\r\n\r\n".getBytes("US-ASCII"),
                req("SET_PARAMETER",29,"wfd_trigger_method: TEARDOWN\r\n")));
            ok("RTSP/1.0 200 OK".equals(reader.readLine())&&"CSeq: 29".equals(reader.readLine())&&"".equals(reader.readLine()));
            source.shutdownOutput();
            drain.get(2,java.util.concurrent.TimeUnit.SECONDS);
            ok(reader.readLine()==null&&w.done()&&log.contains(WfdControl.Stage.TEARDOWN_LATE_TRIGGER)
                &&log.contains(WfdControl.Stage.TEARDOWN_EOF)&&Collections.frequency(log,WfdControl.Stage.TEARDOWN_SENT)==1);
        }
        System.out.println("PASS: PC late post-200 trigger answered, one M8, clean TCP EOF, read size "+chunk);
    }
    private static void testAutomaticVideo()throws Exception{
        for(int mode=0;mode<4;mode++){
            ByteArrayOutputStream wire=new ByteArrayOutputStream();
            WfdControl w=new WfdControl("192.168.49.1",7236,4444,wire,true);
            boolean mpt=mode<2;
            push(w,req("OPTIONS",10,""));answer(w,1,"");
            push(w,req("GET_PARAMETER",11,"wfd_video_formats\r\nwfd_client_rtp_ports\r\nwfd_video_bitrate\r\n"+
                "wfd_current_video_info\r\n"+(mpt?"wfd_mpt_enable\r\n":mode==2?"wfd_mpt_enable: 0\r\n":"")));
            String caps=wire.toString("US-ASCII");
            ok(caps.contains("RTP/AVP/"+(mpt?"MPT":"UDP")+";unicast 4444 0 mode=play"));
            ok(!caps.contains("wfd_video_bitrate:")&&!caps.contains("wfd_current_video_info:")&&!caps.contains("41 00 03 08"));
            push(w,req("SET_PARAMETER",12,"wfd_trigger_method: SETUP\r\n"));
            answer(w,2,"Session: 789;timeout=30\r\nTransport: RTP/AVP/"+(mpt?
                "MPT;unicast;client_port=4444;server_port=5532;userid=4660":"UDP;unicast;server_port=5532-5533")+"\r\n");
            answer(w,3,"");answer(w,4,"");wire.reset();
            ok(w.playing()&&w.mptSession()==(mpt?4660:0));
            w.renderedSize(1920,mode%2==0?1200:1080,1_000_000_000L);
            w.renderedSize(1920,mode%2==0?1200:1080,3_000_000_000L);
            ok(wire.size()==0);
            push(w,req("TEARDOWN",13,""));ok(w.done());
        }
        System.out.println("PASS: native PC panel, automatic MPT or UDP, no bitrate or size override, clean teardown");
    }
    private static void testRuntimeVideoMode()throws Exception{
        for(int mode=0;mode<9;mode++){
            ByteArrayOutputStream wire=new ByteArrayOutputStream();
            List<WfdControl.Stage> log=new ArrayList<>();
            WfdControl w=new WfdControl("192.168.49.1",7236,4444,wire,true);
            w.trace(log::add);
            boolean[] extend={mode!=3};
            w.offer(new WfdControl.VideoProfile(1280,800,()->extend[0]));
            push(w,req("OPTIONS",10,""));answer(w,1,"");
            push(w,req("GET_PARAMETER",11,"wfd_video_formats\r\nwfd_client_rtp_ports\r\nwfd_mpt_enable\r\nwfd_video_bitrate\r\n"+
                (mode==4?"":"wfd_current_video_info\r\n")));
            push(w,req("SET_PARAMETER",12,"wfd_video_bitrate: "+(mode==5?2000000:3000000)+"\r\nwfd_trigger_method: SETUP\r\n"));
            answer(w,2,"Session: 789;timeout=30\r\nTransport: RTP/AVP/"+(mode==6?"UDP;unicast;server_port=5532-5533":
                "MPT;unicast;client_port=4444;server_port=5532;userid=4660")+"\r\n");
            w.renderedSize(1920,1200,1);
            answer(w,3,"");answer(w,4,"");wire.reset();
            int width=mode==7?1280:1920,height=mode==7?800:mode==8?1080:1200;
            w.renderedSize(width,height,1_000_000_000L);
            w.renderedSize(0,0,1_400_000_000L);
            w.renderedSize(width,height,1_600_000_000L);
            w.renderedSize(width,height,2_099_999_999L);
            ok(wire.size()==0);
            w.renderedSize(width,height,2_100_000_000L);
            ok(Collections.frequency(log,WfdControl.Stage.INITIAL_DECODE_800)==(mode==7?1:0));
            if(mode>=3){ok(wire.size()==0);continue;}
            ok(wire.toString("US-ASCII").equals("VIDEO_RESOLUTION rtsp://localhost/wfd1.0 RTSP/1.0\r\n"+
                "CSeq: 5\r\nSession: 789\r\nContent-Type: text/parameters\r\nwidth:1280\r\nheight:800\r\n"+
                "fps:30\r\nbitrate:3000000\r\nContent-Length: 0\r\n\r\n"));
            wire.reset();
            if(mode==0)answer(w,5,"");
            if(mode==1)push(w,"RTSP/1.0 501 Unsupported\r\nCSeq: 5\r\n\r\n".getBytes("US-ASCII"));
            ok(w.playing()&&!log.contains(WfdControl.Stage.VIDEO_MODE_TARGET));
            ok(log.contains(WfdControl.Stage.VIDEO_MODE_OK)==(mode==0));
            ok(log.contains(WfdControl.Stage.VIDEO_MODE_REFUSED)==(mode==1));
            w.renderedSize(width,height,5_100_000_000L);
            ok(log.contains(WfdControl.Stage.VIDEO_MODE_UNCHANGED));
            w.renderedSize(1280,800,6_000_000_000L);
            ok(log.contains(WfdControl.Stage.VIDEO_MODE_TARGET)&&wire.size()==0);
            push(w,req("TEARDOWN",13,""));ok(w.done());
        }
        System.out.println("PASS: MPT video mode isolation, rendered-size gating, single request, 200 / 501 / silent and teardown");
    }
    private static void testMpt()throws Exception{
        for(int mode=0;mode<7;mode++){
            ByteArrayOutputStream wire=new ByteArrayOutputStream();
            WfdControl w=new WfdControl("192.168.49.1",7236,4444,wire,mode!=6);
            if(mode!=6)w.offer(new WfdControl.VideoProfile(1280,800));
            push(w,req("OPTIONS",10,""));
            answer(w,1,"");
            push(w,req("GET_PARAMETER",11,"wfd_client_rtp_ports\r\n"+
                (mode==5?"wfd_mpt_enable: 0\r\n":"wfd_mpt_enable\r\n")));
            push(w,req("SET_PARAMETER",12,"wfd_trigger_method: SETUP\r\n"));
            String text=wire.toString("US-ASCII");
            if(mode>=5){ok(!text.contains("/MPT;"));continue;}
            ok(text.contains("wfd_client_rtp_ports: RTP/AVP/MPT;unicast 4444 0 mode=play"));
            String id=text.split("client_port=4444;userid=")[1].split("\r\n")[0];
            ok(w.mptSession()==0&&id.equals("4660"));
            if(mode==4){
                push(w,"RTSP/1.0 461 Unsupported Transport\r\nCSeq: 2\r\n\r\n".getBytes("US-ASCII"));
                answer(w,3,"Session: ok\r\nTransport: RTP/AVP/UDP;unicast;server_port=5532-5533\r\n");
                ok(w.mptSession()==0&&w.feedbackPort()==5533);continue;
            }
            try{
                answer(w,2,"Session: ok\r\nTransport: RTP/AVP/MPT;unicast;client_port="+(mode==1?5555:4444)
                    +";server_port="+(mode==2?80:5532)+";userid="+(mode==3?"0":id)+"\r\n");
                ok(mode==0&&w.mptSession()==Integer.parseInt(id)&&w.sourcePort()==5532&&w.feedbackPort()==0);
                answer(w,3,"");ok(w.playing());
            }catch(IOException bad){ok(mode>=1&&mode<=3&&w.mptSession()==0);}
        }
        byte[] idr=new byte[54000];new Random(17).nextBytes(idr);
        idr[0]=idr[1]=idr[2]=0;idr[3]=1;idr[4]=0x65;
        List<byte[]> packets=WfdFixtures.pcPackets(idr,65530);
        int[] rendered={0},ackCount={0};
        try(ProtectedAvc pc=ProtectedAvc.pcDirect(new ProtectedAvc.Output(){
            public void accessUnit(byte[] data){ok(Arrays.equals(data,idr));rendered[0]++;}
            public void needIdr(){throw new AssertionError();}
        });MptVideo video=new MptVideo(4321,(b,n)->{
            java.nio.ByteBuffer buf=java.nio.ByteBuffer.wrap(b,0,n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            while(buf.remaining()>0){
                ok(buf.getInt()==4321&&buf.get()==82&&buf.get()==0&&buf.getShort()>0);
                ok(buf.getInt()==123456&&buf.getInt()>=0&&buf.getInt()>=0&&buf.getInt()==0);
                ackCount[0]++;
            }
        },pc::packet)){
            List<byte[]> stream=new ArrayList<>();
            byte[] header=new byte[]{36,0,0,(byte)200};
            stream.add(segment(4321,0,new byte[]{36,1,0,4,0,0,0,0,36,0}));
            stream.add(segment(4321,1,concat(new byte[]{0,(byte)200},packets.get(0),header,packets.get(1))));
            for(int i=2;i<packets.size();i++)stream.add(segment(4321,i,concat(header,packets.get(i))));
            byte[] wrong=segment(9876,0,header);
            byte[] trailing=concat(stream.get(0),new byte[]{0});
            ok(video.receive(wrong,wrong.length)==0&&video.receive(trailing,trailing.length)==0&&ackCount[0]==0);
            ok(video.takeStats().equals("MPT_D2_C1_X1_P0_A0_R0_B0_W0_Q0_G0_T0_F0"));
            int total=0;
            for(int i=0;i<stream.size();i++)if(i<64||i>=276)total+=video.receive(stream.get(i),stream.get(i).length);
            ok(total==64&&rendered[0]==0);
            ok(video.takeStats().contains("_Q"+(stream.size()-276)+"_G"));
            for(int i=275;i>=64;i--)total+=video.receive(stream.get(i),stream.get(i).length);
            ok(total==stream.size()&&rendered[0]==1&&ackCount[0]==stream.size());
            ok(video.receive(stream.get(0),stream.get(0).length)==0&&rendered[0]==1);
            ok(video.takeStats().contains("_B1_W0_Q0_"));
        }
        System.out.println("PASS: MPT explicit offer, pinned port + user id, UDP fallback, split header, 212-packet repair, exact AVC and duplicate suppression");
    }
    private static void testLongLoss(int missing,boolean reply)throws Exception{
        byte[] idr=new byte[54000];idr[3]=1;idr[4]=0x65;
        int start=65471; // first missing sequence is 65535
        List<byte[]> stream=WfdFixtures.pcPackets(idr,start);
        List<byte[]> reports=new ArrayList<>();
        int[] counts={0,0};
        try(ProtectedAvc mux=ProtectedAvc.pcDirect(new ProtectedAvc.Output(){
            public void accessUnit(byte[] data){ok(Arrays.equals(idr,data));counts[0]++;}
            public void needIdr(){counts[1]++;}
        })){
            mux.feedback(0xdeadbeef,reports::add);
            for(int i=0;i<stream.size();i++){
                if(i>=64&&i<64+missing)continue;
                byte[] p=stream.get(i);
                ok(mux.packet(p,p.length,0L));
            }
            ok(counts[0]==0&&counts[1]==0);
            int want=64;
            for(int i=0;want<64+missing;i++){
                long now=i*7_000_000L;
                mux.expire(now);
                ok(reports.size()==i+1);
                byte[] report=reports.get(i);
                int first=(((report[12]&255)<<8)+(report[13]&255)-start)&65535;
                int mask=((report[14]&255)<<8)+(report[15]&255);
                ok(first==want);
                int n=Math.min(17,64+missing-first);
                ok(mask==(1<<(n-1))-1);
                if(reply)for(int j=n-1;j>=0;j--){
                    byte[] p=stream.get(first+j);
                    mux.packet(p,p.length,now+1);
                }
                want+=n;
            }
            mux.expire(159_999_999L);
            ok(counts[1]==0);
            mux.expire(160_000_000L);
            ok(counts[0]==(reply?1:0)&&counts[1]==(reply?0:1));
        }
    }
}
