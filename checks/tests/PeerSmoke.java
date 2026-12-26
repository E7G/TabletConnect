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

