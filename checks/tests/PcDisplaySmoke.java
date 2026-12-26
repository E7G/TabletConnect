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
    public void status(String text){}
    public void observed(int type,boolean input){}
    public int width(){return 1920;}
    public int height(){return 1200;}
    public int dockWidth(){return 84;}
    DirectUpgrade.Join join;
    public DirectUpgrade.Join direct(){if(join==null)throw new AssertionError();return join;}
    public void mode(boolean extend){extended=extend;}
    public void resize(int w,int h){ok(w==1280&&h==720);changes++;}
    int pauses,resumes;
    public void pause(){pauses++;}
    public void resumeDisplay(){resumes++;}
    public void stopped(String reason){stops++;active=false;}
    public void play(InetAddress a,InetAddress b,int port,int w,int h){
        ok(local.equals(a)&&peer.equals(b)&&port==7236&&w==1920&&h==expectedHeight);plays++;
    }
    PcDisplaySmoke()throws Exception{
        local=InetAddress.getByName("192.168.49.2");peer=InetAddress.getByName("192.168.49.1");
        stream=new SynergyProtocol.Stream(this,replies::add);
        stream.attachDisplay(local,peer);
    }
    static byte[] frame(int tag,byte[] body){return LyraDesktopProtocol.frame(53,bytes(tag,body));}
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
        ok(pc.stops==0&&pc.active&&pc.pauses==1);
        int before=pc.resumes;
        byte[] fresh=frame(3,concat(number(1,1280),number(2,720),number(3,7236)));
        pc.stream.receive(fresh);
        ok(pc.resumes==before+1&&pc.changes==1&&pc.plays==1);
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
        ok(pc.plays==0&&pc.changes==0&&pc.resumes==0);
        pc.stream.receive(port);
        ok(pc.extended==extend&&pc.plays==1&&pc.changes==0);
        pc.stream.receive(frame(5,new byte[0]));
        pc.stream.receive(frame(3,concat(number(1,1280),number(2,720))));
        ok(pc.changes==1&&pc.resumes==0);
        pc.stream.receive(port);
        ok(pc.plays==1&&pc.resumes==1&&pc.changes==1&&pc.stops==0);
        try{pc.stream.receive(frame(3,number(3,7237)));throw new AssertionError("changed port");}
        catch(IOException expected){ok(pc.plays==1&&pc.resumes==1);}
    }
    public static void main(String[] args)throws Exception {
        control(true);control(false);
        splitConfirm(true,false);splitConfirm(false,true);
        PcDisplaySmoke fallback=new PcDisplaySmoke();
        fallback.expectedHeight=1200;
        fallback.stream.receive(frame(1,bytes(1,number(2,1))));
        fallback.stream.receive(frame(3,number(3,7236)));
        fallback.stream.receive(frame(3,concat(number(1,0),number(2,0),number(3,7236))));
        ok(fallback.plays==1&&fallback.changes==0&&fallback.resumes==1);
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
        System.out.println("PASS: split PC size / port, early resolution, repeated port, pinned resume and revoke");
        reject(confirm(7236),false);reject(confirm(0),true);reject(confirm(65536),true);
        reject(frame(1,bytes(1,number(2,2))),false);
        reject(frame(3,concat(number(1,5000),number(2,720),number(3,7236))),true);
        PcDisplaySmoke closing=new PcDisplaySmoke();
        closing.stream.receive(frame(1,bytes(1,new byte[0])));
        closing.active=false;closing.stream.receive(confirm(7236));ok(closing.plays==0);
        ByteArrayOutputStream tx=new ByteArrayOutputStream();
        WfdControl w=new WfdControl("192.168.49.1",7236,4444,tx,true);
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
        System.out.println("PASS: PC display negotiation, mode change, pause + resume, pinned port, revocation, RTP profile separation");
    }
}
