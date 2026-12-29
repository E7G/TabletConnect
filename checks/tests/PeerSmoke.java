// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.security.GeneralSecurityException;
import local.tabletshare.account.DeviceCsr;
import local.tabletshare.account.PeerBinding;
import static local.tabletshare.lyra.LyraProtocol.*;

public final class PeerSmoke {
    private interface Case { void run() throws Exception; }
    static void reject(Case test) throws Exception {
        try { test.run(); throw new AssertionError("invalid peer accepted"); }
        catch (GeneralSecurityException | IllegalArgumentException expected) {}
    }
    static byte[] reply(int type,String full,String account,int error) {
        byte[] device=concat(number(2,type),text(3,full),account==null?new byte[0]:text(4,account));
        return concat(new byte[]{0},number(1,2),bytes(6,concat(number(1,error),bytes(3,device))));
    }
    private static byte[] service(String pkg,String name,byte... data){
        return bytes(14,concat(text(1,name),text(2,pkg),bytes(3,data),number(4,1)));
    }
    private static byte[] packet(String full,int type,boolean ack,byte[]...rows){
        byte[] dev=concat(number(2,type),text(3,full),concat(rows));
        return concat(new byte[]{0},number(1,ack?2:1),bytes(ack?6:5,bytes(ack?3:2,dev)));
    }
    public static void main(String[] args) throws Exception {
        DirectSmoke.run();
        String uid="101010", local="DemoNode77", shortId=DeviceCsr.discoveryDeviceId(local);
        String certDid=DeviceCsr.certificateDeviceId(local);
        if(!ReconnectPolicy.fileDirectKey(1,shortId).equals("phone_direct_"+shortId) ||
           !ReconnectPolicy.fileDirectKey(2,shortId).equals("tablet_direct_"+shortId))
           throw new AssertionError("grant key compatibility");
        reject(()->ReconnectPolicy.fileDirectKey(4,shortId));
        reject(()->ReconnectPolicy.fileDirectKey(14,shortId));
        for (int type:new int[]{1,2,4,14,21}) {
            String subject="CN="+DeviceCsr.commonName(uid,certDid,type);
            String full=PeerBinding.verify(subject,uid,type,shortId);
            String pin=type+":"+full;
            if(!ReconnectPolicy.eligible(true,shortId,pin,null)||
               ReconnectPolicy.eligible(false,shortId,pin,null)||
               ReconnectPolicy.eligible(true,shortId,pin,pin)||
               !ReconnectPolicy.paused(shortId,pin,pin)||
               ReconnectPolicy.paused(shortId,pin,"99:"+full)||
               ReconnectPolicy.eligible(true,shortId,"99:"+full,null)||
               ReconnectPolicy.eligible(true,shortId,type+":"+shortId,null)||
               ReconnectPolicy.eligible(true,"",pin,null)||
               ReconnectPolicy.eligible(true,"00000000",pin,null)||
               ReconnectPolicy.eligible(true,null,null,null)) throw new AssertionError("reconnect binding");
            boolean mobile=type==1||type==2;
            String alt=shortId+"F".repeat(56), otherType=(type==1?2:1)+":"+full;
            boolean freshPc=ReconnectPolicy.computerRadio(true,shortId,type,null,full,true,true,pin,null,false);
            if (freshPc==mobile ||
                ReconnectPolicy.computerRadio(true,shortId,type,full,null,false,false,pin,null,false)==mobile ||
                ReconnectPolicy.computerRadio(true,shortId,type,full,full,true,true,pin,null,false)==mobile ||
                ReconnectPolicy.computerRadio(true,shortId,type,null,null,false,false,pin,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,null,full,false,true,pin,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,null,full,true,false,pin,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,full,null,true,true,pin,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,full,alt,true,true,pin,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,alt,full,true,true,pin,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,null,alt,true,true,pin,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,null,full,true,true,null,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,null,full,true,true,otherType,null,false) ||
                ReconnectPolicy.computerRadio(true,shortId,type,null,full,true,true,pin,pin,false) ||
                ReconnectPolicy.computerRadio(false,shortId,type,null,full,true,true,pin,null,false))
                throw new AssertionError("PC capability escaped activation, pin, type, pause or session");
            if(!mobile){
                try {
                    request("fixture","tablet",2,true,0,true);
                    throw new AssertionError("direct hello without capability");
                } catch (IllegalArgumentException expected) {}
                byte[] hello=request("fixture","tablet",2,true,freshPc?DirectUpgrade.clientCapabilities(true):0,true);
                java.util.Map<Integer,Object> packet=fields(java.util.Arrays.copyOfRange(hello,4,hello.length));
                java.util.Map<Integer,Object> sync=DirectSmoke.sub(DirectSmoke.sub(DirectSmoke.sub(packet,2),2),3);
                if(!Long.valueOf(32).equals(sync.get(3))||!Long.valueOf(416).equals(DirectSmoke.sub(sync,2).get(9)))
                    throw new AssertionError("fresh verified PC did not receive a direct hello");
                System.out.println("PASS: first certified PC session direct hello, reconnect, same-prefix mismatch and revocation");
            }
            if(ReconnectPolicy.fileDirect(true,shortId,type,full,pin,null,pin)!=mobile ||
               ReconnectPolicy.fileDirect(true,shortId,type,full,pin,null,null) ||
               ReconnectPolicy.fileDirect(true,shortId,type,full,pin,null,otherType) ||
               ReconnectPolicy.fileDirect(true,shortId,type,full,otherType,null,pin) ||
               ReconnectPolicy.fileDirect(true,shortId,type,alt,pin,null,pin) ||
               ReconnectPolicy.fileDirect(true,shortId,type,full,null,null,pin) ||
               ReconnectPolicy.fileDirect(true,shortId,type,full,pin,pin,pin) ||
               ReconnectPolicy.fileDirect(false,shortId,type,full,pin,null,pin))
                throw new AssertionError("file grant escaped type, pin or pause");
            if(type==1||type==2){
                byte[] cards=LyraNetworking.tabletShare(true,0x2356);
                if(cards.length==0||LyraNetworking.tabletShare(false,0x2356).length>0)throw new AssertionError();
                byte[] raw=concat(number(2,type),text(3,full),cards);
                byte[] sync=concat(new byte[]{0},number(1,2),bytes(6,concat(number(1,0),bytes(3,raw))));
                LyraNetworking.SharePresence presence=new LyraNetworking.SharePresence();
                byte[] service=concat(new byte[]{0},number(1,1),bytes(5,bytes(2,
                    concat(number(2,type),text(3,full),LyraNetworking.centerService(true)))));
                reject(()->LyraNetworking.shareCapabilities(service,type,"E".repeat(64),uid,presence,0));
                if(presence.centerAvailable())throw new AssertionError("unverified status");
                LyraNetworking.shareCapabilities(service,type,full,uid,presence,0);
                if(!presence.centerAvailable())throw new AssertionError("missing status service");
                reject(()->LyraNetworking.shareCapabilities(sync,type==1?2:1,full,uid,presence,0));
                if(presence.refresh(5000,true))throw new AssertionError("cross-type refresh");
                byte[] update=concat(new byte[]{0},number(1,1),bytes(5,bytes(2,raw)));
                byte[] gone=concat(new byte[]{0},number(1,1),bytes(5,bytes(2,concat(number(2,type),text(3,full)))));
                reject(()->LyraNetworking.shareCapabilities(update,type,"E".repeat(64),uid,presence,0));
                if(presence.refresh(5000,true))throw new AssertionError("unverified refresh");
                LyraNetworking.shareCapabilities(gone,type,full,uid,presence,5000);
                if(presence.centerAvailable())throw new AssertionError("stale status service");
                LyraNetworking.SharePresence fresh=new LyraNetworking.SharePresence();
                byte[] delayed=concat(new byte[]{0},number(1,2),bytes(6,bytes(3,
                    concat(number(2,type),text(3,full),LyraNetworking.centerService(true)))));
                LyraNetworking.shareCapabilities(delayed,type,full,uid,fresh,1);
                LyraNetworking.shareCapabilities(gone,type,full,uid,fresh,1000);
                LyraNetworking.shareCapabilities(delayed,type,full,uid,fresh,9000);
                if(fresh.centerAvailable())throw new AssertionError("late ACK revived withdrawn profile");
                LyraNetworking.shareCapabilities(service,type,full,uid,fresh,999);
                if(fresh.centerAvailable())throw new AssertionError("old snapshot revived withdrawn profile");
                reject(()->LyraNetworking.shareCapabilities(service,type,"E".repeat(64),uid,fresh,9500));
                if(fresh.centerRestartedAfter()!=-1)throw new AssertionError("reply or wrong peer restarted service");
                LyraNetworking.shareCapabilities(service,type,full,uid,fresh,10000);
                LyraNetworking.shareCapabilities(service,type,full,uid,fresh,11000);
                if(fresh.centerRestartedAfter()!=1000)throw new AssertionError("missing verified service restart");
                byte[] partial=concat(new byte[]{0},number(1,1),bytes(5,bytes(2,
                    concat(number(2,type),text(3,full),bytes(14,text(1,"shared_channel"))))));
                LyraNetworking.shareCapabilities(partial,type,full,uid,fresh,11500);
                if(!fresh.centerAvailable())throw new AssertionError("incomplete list withdrew profile");
                LyraNetworking.shareCapabilities(gone,type,full,uid,fresh,10999);
                if(!fresh.centerAvailable())throw new AssertionError("old snapshot withdrew profile");
                LyraNetworking.shareCapabilities(gone,type,full,uid,fresh,12000);
                LyraNetworking.shareCapabilities(service,type,full,uid,fresh,16999);
                if(fresh.centerRestartedAfter()!=-1)throw new AssertionError("short service flap");
                System.out.println("PASS: authenticated phone service withdrawal and return, no replay on delayed replies");
                LyraNetworking.shareCapabilities(update,type,full,uid,presence,5100);
                LyraNetworking.shareCapabilities(sync,type,full,uid,presence,6000);
                if(presence.refresh(6299,true)||!presence.refresh(6300,true)||presence.refresh(6400,true))
                    throw new AssertionError("single refresh on service appearance");
                LyraNetworking.shareCapabilities(gone,type,full,uid,presence,6500);
                LyraNetworking.shareCapabilities(update,type,full,uid,presence,6600);
                if(presence.refresh(8000,true))throw new AssertionError("peer churn");
                LyraNetworking.shareCapabilities(gone,type,full,uid,presence,11500);
                LyraNetworking.shareCapabilities(update,type,full,uid,presence,11600);
                if(presence.refresh(11700,false)||presence.refresh(13000,true))throw new AssertionError("locked refresh");
                LyraNetworking.shareCapabilities(gone,type,full,uid,presence,13200);
                LyraNetworking.shareCapabilities(update,type,full,uid,presence,13300);
                LyraNetworking.shareCapabilities(gone,type,full,uid,presence,13400);
                if(presence.refresh(16000,true))throw new AssertionError("withdrawn refresh");
                LyraNetworking.SharePresence late=new LyraNetworking.SharePresence();
                LyraNetworking.shareCapabilities(sync,type,full,uid,late,100);
                if(late.refresh(110,false)||late.refresh(1500,false)||late.refresh(1510,true)||
                   !late.refresh(2710,true)||late.refresh(99000,true))throw new AssertionError("late route or periodic refresh");
                if(!LyraNetworking.shareCapabilities(sync,type,full,uid).contains("文件通道"))throw new AssertionError();
                reject(()->LyraNetworking.shareCapabilities(sync,type,"F".repeat(64),uid));
                for(int flag=0;flag<2;flag++){
                    byte[] entry=bytes(14,concat(text(1,"universalClipboard"),text(2,"com.milink.service"),bytes(3,new byte[]{(byte)flag})));
                    byte[] offer=concat(new byte[]{0},number(1,1),bytes(5,bytes(2,concat(raw,entry))));
                    if(LyraNetworking.shareCapabilities(offer,type,full,uid).contains("剪贴板")!=(flag==1))throw new AssertionError();
                }
            }
            if(!full.startsWith(shortId)||full.length()!=64)throw new AssertionError();
            reject(()->PeerBinding.verify(subject,"101011",type,shortId));
            reject(()->PeerBinding.verify(subject,uid,type,"00000000"));
            reject(()->PeerBinding.verify(subject,uid,type==4?21:4,shortId));
            reject(()->PeerBinding.verify(subject+",O=Other",uid,type,shortId));
            if(!LyraNetworking.peerAccepted(reply(type,full,null,0),type,full,uid))throw new AssertionError();
            reject(()->LyraNetworking.peerAccepted(reply(type,full,null,1),type,full,uid));
            reject(()->LyraNetworking.peerAccepted(reply(type,full,"invalid",0),type,full,uid));
            reject(()->LyraNetworking.peerAccepted(reply(type,shortId,null,0),type,full,uid));
            reject(()->LyraNetworking.peerAccepted(reply(type==2?1:2,full,null,0),type,full,uid));
            if(LyraNetworking.peerAccepted(new byte[]{1,8,2},type,full,uid))throw new AssertionError();
        }
        System.out.println("PASS: tablet and phone file grants isolated by type, pin, pause, revocation and legacy key");
        System.out.println("PASS: phone and tablet MiShare presence, validated type, certificate and service refresh");
        byte[] end = closeFrame(90001L);
        if(closeReply(end)==null || closeReply(closeReply(end))!=null || heartbeatResponse(end)!=null)
            throw new AssertionError("close / ACK mismatch");
        reject(()->DeviceCsr.create(uid,certDid,4,null,null));
        reject(()->DeviceCsr.create(uid,certDid,14,null,null));
        System.out.println("PASS: phone, tablet, PC, OTHER_PC bindings; wrong type/account/device/reply refused; no PC CSR");
    }
}
