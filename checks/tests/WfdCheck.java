// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

final class WfdCheck {
    static void ok(boolean b){if(!b)throw new AssertionError();}
    static byte[] req(String method,int seq,String body){
        return (method+" * RTSP/1.0\r\nCSeq: "+seq+"\r\nContent-Length: "+body.length()+
            "\r\n\r\n"+body).getBytes(StandardCharsets.US_ASCII);
    }
    static void push(WfdControl rtsp,byte[] b)throws Exception{
        for(byte v:b)rtsp.feed(new byte[]{v},1);
    }
    static void answer(WfdControl rtsp,int seq,String extra)throws Exception{
        push(rtsp,("RTSP/1.0 200 OK\r\nCSeq: "+seq+"\r\n"+extra+"\r\n").getBytes(StandardCharsets.US_ASCII));
    }
    static void padQuery()throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        WfdControl sink=new WfdControl("192.168.1.3",7236,4444,out);
        String query=String.join("\r\n","wfd_content_SP_protection","wfd_video_formats",
            "wfd_video_enctype","wfd_video_gamuttype","wfd_video_bitrate","wfd_dynamic_video_enable",
            "wfd_current_video_info","wfd_audio_codecs_v2","wfd_client_rtp_ports","wfd_tcp_enable",
            "wfd_tcp_multi_session_enable","wfd_support_secure_win","wfd_standby_resume_capability","");
        push(sink,req("GET_PARAMETER",11,query));
        String[] parts=out.toString("US-ASCII").split("\r\n\r\n",2);
        ok(parts.length==2&&parts[0].contains("Content-Length: "+parts[1].length()));
        Set<String> fields=new HashSet<>(Arrays.asList(parts[1].split("\r\n")));
        if(!fields.contains("wfd_audio_codecs_v2: 0 2 0"))throw new AssertionError("M3 missing audio v2");
        ok(fields.contains("wfd_video_enctype: 0")&&fields.contains("wfd_video_gamuttype: 0"));
        ok(!parts[1].contains("wfd_audio_codecs:")&&!parts[1].contains("wfd_support_secure_win: 1"));
        out.reset();
        push(sink,req("GET_PARAMETER",12,"wfd_audio_codecs\r\n"));
        ok(out.toString("US-ASCII").endsWith("\r\n\r\nwfd_audio_codecs: none\r\n"));
        System.out.println("PASS: Tablet WFD M3 v2-only query, legacy isolation and fragmented reads");
    }
    static void exchange()throws Exception{
        ByteArrayOutputStream tx=new ByteArrayOutputStream();
        WfdControl s=new WfdControl("192.168.1.3",7236,4444,tx);
        push(s,req("OPTIONS",10,""));
        answer(s,1,"");
        push(s,req("GET_PARAMETER",11,"wfd_client_rtp_ports\r\nwfd_video_formats\r\nwfd_content_SP_protection\r\n"));
        String url="rtsp://192.168.1.3:7236/wfd1.0/streamid=0";
        push(s,req("SET_PARAMETER",12,"wfd_presentation_URL: "+url+" none\r\n"));
        push(s,req("SET_PARAMETER",13,"wfd_trigger_method: SETUP\r\n"));
        answer(s,2,"Session: session123;timeout=60\r\nTransport: RTP/AVP/UDP;unicast;server_port=8300-8301\r\n");
        ok(!s.playing() && s.sourcePort()==8300);
        answer(s,3,"");
        ok(s.playing()&&!s.done());
        String out=tx.toString("US-ASCII");
        for(String expected:new String[]{"Require: org.wfa.wfd1.0","wfd_content_SP_protection: 4 1 0 1 1 1 0 0",
                "SETUP "+url,"client_port=4444-4445","PLAY "+url,"Session: session123\r\n","wfd_idr_request"})
            ok(out.contains(expected));
        push(s,req("TEARDOWN",14,""));
        ok(!s.playing() && s.done());
        for(byte[] bad:new byte[][]{
                req("SET_PARAMETER",1,"wfd_presentation_URL: rtsp://127.0.0.1/stuff\r\n"),
                req("SET_PARAMETER",1,"wfd_presentation_URL: rtsp://a.example:7236/p\r\n"),
                req("SET_PARAMETER",1,"wfd_content_SP_protection: none\r\n"),
                req("SET_PARAMETER",1,"wfd_trigger_method: SETUP\r\n"),
                new byte[9000],
                "OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nCSeq: 2\r\n\r\n".getBytes(),
                "OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 9999999\r\n\r\n".getBytes()}){
            WfdControl x=new WfdControl("192.168.1.3",7236,4444,tx);
            try{x.feed(bad,bad.length);throw new AssertionError("accepted invalid RTSP");}
            catch(IOException expected){}
        }
    }
    static void idrResponses()throws Exception{
        for(int status:new int[]{405,451,501,551,401,403,454,302,500}){
            for(int seq:new int[]{1,2,3,4,5}){
                ByteArrayOutputStream tx=new ByteArrayOutputStream();
                WfdControl s=new WfdControl("192.168.1.3",7236,4444,tx);
                push(s,req("OPTIONS",10,""));
                answer(s,1,"");
                push(s,req("SET_PARAMETER",11,"wfd_trigger_method: SETUP\r\n"));
                if(seq>2)answer(s,2,"Session: test\r\n");
                if(seq>3)answer(s,3,"");
                boolean optional=seq==4&&(status==405||status==451||status==501||status==551);
                byte[] reply=("RTSP/1.0 "+status+" Response\r\nCSeq: "+seq+"\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII);
                try{
                    push(s,reply);
                    ok(optional&&s.playing());
                }catch(IOException rejected){ok(!optional);continue;}
                push(s,req("GET_PARAMETER",12,""));
                ok(tx.toString("US-ASCII").contains("200 OK\r\nCSeq: 12\r\n"));
                try{push(s,reply);throw new AssertionError("reused IDR CSeq");}
                catch(IOException expected){}
            }
        }
        System.out.println("PASS: only matching optional IDR unsupported responses preserve PLAY, not auth, stale or SETUP failures");
    }
    static void reorder()throws Exception{
        byte[] key=new byte[32],unit=new byte[850];
        unit[3]=1;unit[4]=0x65;
        AtomicInteger frames=new AtomicInteger(),gaps=new AtomicInteger();
        try(ProtectedAvc sink=new ProtectedAvc(key,new ProtectedAvc.Output(){
            public void accessUnit(byte[] plain){ok(Arrays.equals(plain,unit));frames.incrementAndGet();}
            public void needIdr(){gaps.incrementAndGet();}
        })){
            int seq=65533;
            List<byte[]> burst=WfdFixtures.packets(unit,key,seq,true);
            ok(burst.size()==5);
            for(int i:new int[]{0,4,3,2,1}){
                byte[] b=burst.get(i);
                ok(sink.packet(b,b.length,100L));
                ok(!sink.packet(b,b.length,101L));
                Arrays.fill(b,(byte)0); // caller reuses the UDP receive buffer
            }
            ok(frames.get()==1&&gaps.get()==0);
            seq+=5;
            burst=WfdFixtures.packets(unit,key,seq,true);
            for(int i:new int[]{0,2,4,3}){
                byte[] b=burst.get(i);
                ok(sink.packet(b,b.length,1000L));
            }
            sink.expire(999L+ProtectedAvc.HOLD_NS);ok(gaps.get()==0);
            sink.expire(1000L+ProtectedAvc.HOLD_NS);ok(gaps.get()==1&&frames.get()==1);
            ok(!sink.packet(burst.get(1),200,30000000L));
            seq+=5;
            for(byte[] b:WfdFixtures.packets(unit,key,seq,true))ok(sink.packet(b,b.length,40000000L));
            ok(frames.get()==2&&gaps.get()==1);
            // Jump out of the reorder window with a queued packet. No
            // unbounded allocation, no joining bytes from the damaged PES.
            seq+=5;
            byte[] stale=WfdFixtures.packets(unit,key,seq,true).get(1);
            ok(sink.packet(stale,stale.length,50000000L));
            for(byte[] b:WfdFixtures.packets(unit,key,seq+36,true))ok(sink.packet(b,b.length,50000000L));
            ok(frames.get()==3&&gaps.get()==3);
        }
        System.out.println("PASS: WFD reorder wrap, duplicate suppression, 20ms gap expiry, bounded jump, intact recovery");
    }
    static void run()throws Exception{
        padQuery();
        exchange();
        idrResponses();
        reorder();
        AtomicInteger frames=new AtomicInteger(),gaps=new AtomicInteger();
        byte[] key=new byte[32],unit=new byte[701];
        new Random(17).nextBytes(key);
        new Random(33).nextBytes(unit);
        unit[0]=unit[1]=unit[2]=0;unit[3]=1;unit[4]=0x65;
        try(ProtectedAvc sink=new ProtectedAvc(key,new ProtectedAvc.Output(){
            public void accessUnit(byte[] plain){ok(Arrays.equals(unit,plain));frames.incrementAndGet();}
            public void needIdr(){gaps.incrementAndGet();}
        })){
            int seq=65534;
            for(byte[] packet:WfdFixtures.packets(unit,key,seq,true)){
                sink.packet(packet,packet.length);
                sink.packet(packet,packet.length);
                seq++;
            }
            ok(frames.get()==1&&gaps.get()==0);
            List<byte[]> cut=WfdFixtures.packets(unit,key,seq,false);
            for(int i=0;i<cut.size();i++){
                if(i!=1)sink.packet(cut.get(i),cut.get(i).length);
                seq++;
            }
            sink.expire(System.nanoTime()+ProtectedAvc.HOLD_NS);
            ok(frames.get()==1 && gaps.get()==1);
            for(byte[] packet:WfdFixtures.packets(unit,key,seq,true)){
                byte[] ext=new byte[packet.length+12];
                System.arraycopy(packet,0,ext,0,12);ext[0]=(byte)0xb0;ext[15]=1;
                System.arraycopy(packet,12,ext,20,188);ext[ext.length-1]=4;
                sink.packet(ext,ext.length);
                seq++;
            }
            ok(frames.get()==2);
            List<byte[]> unprotected=WfdFixtures.packets(unit,key,seq,true);
            unprotected.get(0)[16+7]=0;
            try{
                for(byte[] packet:unprotected)sink.packet(packet,packet.length);
                throw new AssertionError("unprotected PES");
            }catch(IOException expected){}
            ok(frames.get()==2);
        }
        System.out.println("PASS: WFD RTSP byte splits, SETUP/PLAY/IDR/teardown, redirect rejection, private-IV AVC PES, RTP wrap/extension/loss/recovery and clear rejection");
    }
}
