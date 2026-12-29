// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.LyraExpressSmoke.*;
import static local.tabletshare.lyra.LyraDesktopProtocol.frame;

public final class GlobalHidSmoke {
    static byte[] report(int... data){
        byte[] raw=new byte[data.length];
        for(int j=0;j<data.length;j++)raw[j]=(byte)data[j];
        return frame(36,bytes(6,concat(number(1,1),bytes(2,raw))));
    }
    static class Pad implements SynergyProtocol.SystemPad {
        boolean live=true,returnRequested,prepared=true;
        int requested;
        public boolean prepareInput(){requested++;return prepared;}
        public boolean takeBackRequest(){boolean b=returnRequested;returnRequested=false;return b;}
        int entries,moved,clicks,wheel,releases,keys,mods,first;
        public boolean active(){return live;}
        public void observed(int t,boolean valid){}
        public void status(String s){}
        public void ended(){live=false;}
        public void entered(float x,float y){entries++;}
        public void released(){releases++;}
        public void pointer(float dx,float dy,boolean click){throw new AssertionError();}
        public void key(int x,int y,boolean click){throw new AssertionError();}
        public int screenWidth(){return 1200;}
        public int screenHeight(){return 1920;}
        public void keyboard(int mask,int[] usages){mods=mask;first=usages[0];keys++;}
        public void mouse(int x,int y,int buttons,int value){moved+=x;clicks=buttons;wheel=value;}
    }
    public static void main(String[] args)throws Exception{
        byte[] desc=unhex("05010902a10185010901a1000509190129037501950381027505950181010501093009310938750895038106c0c0"+
            "05010906a1018502050719e029e775019508810275089501810319002965750895068100c0");
        Pad pad=new Pad();
        List<byte[]> replies=new ArrayList<>();
        SynergyProtocol.Stream s=new SynergyProtocol.Stream(pad,replies::add);
        byte[] registration=frame(44,bytes(6,concat(number(1,1),bytes(6,desc))));
        byte[] offer=frame(44,bytes(1,new byte[0]));
        byte[] enter=frame(44,bytes(3,concat(number(1,2),new byte[]{21,0,0,0,63})));
        byte[] drag=report(1,1,10,0,-1,0,0,0,0),key=report(2,2,0,4,0,0,0,0,0);
        Pad screen=new Pad();
        SynergyProtocol.Stream projection=new SynergyProtocol.Stream(screen,f->{throw new AssertionError("mixed mode reply");});
        projection.receive(concat(frame(37,bytes(1,bytes(1,new byte[0]))),registration,offer,enter,drag));
        require(!screen.live&&screen.requested==0&&screen.entries==0,"display cannot open input");
        PcDisplaySmoke video=new PcDisplaySmoke();
        Pad either=new Pad();
        List<byte[]> autoReplies=new ArrayList<>();
        SynergyProtocol.Stream auto=new SynergyProtocol.Stream(either,autoReplies::add);
        auto.offerDisplay(video,video.local,video.peer);
        auto.receive(concat(PcDisplaySmoke.frame(1,bytes(1,number(2,1))),registration,offer,enter,drag,key));
        auto.pollReturn();
        require(auto.selectedDisplay()==video&&video.extended&&autoReplies.size()==1&&either.requested==0&&
            either.keys==0&&either.entries==0,"projection locks input out");
        Pad onlyKeys=new Pad();
        SynergyProtocol.Stream input=new SynergyProtocol.Stream(onlyKeys,f->{});
        input.offerDisplay(video,video.local,video.peer);
        input.receive(concat(registration,offer,enter,drag,key));
        require(onlyKeys.requested==1&&onlyKeys.entries==1&&onlyKeys.keys==1&&input.selectedDisplay()==null,"background keys");
        input.receive(PcDisplaySmoke.frame(1,bytes(1,number(2,1))));
        require(!onlyKeys.live&&input.selectedDisplay()==null,"no escalation to screen");
        Pad deny=new Pad(){public boolean inputAllowed(){return false;}};
        SynergyProtocol.Stream noKeys=new SynergyProtocol.Stream(deny,f->{throw new AssertionError();});
        noKeys.offerDisplay(video,video.local,video.peer);
        noKeys.receive(concat(registration,offer,enter,drag,key));
        require(!deny.live&&deny.requested==0&&deny.entries==0&&deny.keys==0,"screen grant never admits keys");
        System.out.println("PASS: background synergy isolation, screen and keyboard grants independent");
        Pad pending=new Pad();pending.prepared=false;
        List<byte[]> sent=new ArrayList<>();
        SynergyProtocol.Stream waiting=new SynergyProtocol.Stream(pending,sent::add);
        waiting.receive(registration);
        require(pending.requested==0&&sent.size()==1,"descriptor must not start HID");
        waiting.receive(concat(offer,enter,drag,key));
        require(pending.requested==1&&pending.entries==0&&sent.size()==1,"wait for real input");
        pending.prepared=true;
        waiting.pollReturn();waiting.pollReturn();
        waiting.receive(enter);
        require(sent.size()==2&&pending.entries==1,"only one deferred acceptance");
        System.out.println("PASS: display/registration never starts HID, deferred share acceptance only");
        s.receive(concat(registration,offer,drag,key));
        require(replies.size()==2&&pad.moved==0&&pad.keys==0,"await actual pointer handover");
        s.receive(concat(enter,drag,key));
        require(pad.entries==1&&pad.moved==10&&pad.clicks==1&&pad.wheel==-1,"mouse drag and wheel");
        require(pad.keys==1&&pad.mods==2&&pad.first==4,"keyboard state");
        s.receive(concat(report(2,0,0,0,0,0,0,0,0),report(1,0,0,0,0)));
        require(pad.keys==2&&pad.mods==0&&pad.first==0&&pad.clicks==0,"all up");
        s.receive(concat(report(1,1),report(1,1,1,1),report(1,0,-50,0,0,0,0,0,0)));
        require(pad.moved==-40&&pad.releases==0,"real display scale, malformed ignored");
        s.receive(concat(report(1,0,-55,0,0),key,drag));
        require(pad.releases==1&&pad.keys==2&&pad.moved==-40&&replies.size()==3,"return then ignore");
        s.receive(enter);
        pad.returnRequested=true;
        s.pollReturn();s.pollReturn();
        require(pad.releases==2&&replies.size()==4,"service return must run once on transport thread");
        s.receive(concat(enter,key,report(2,0,0,41,0,0,0,0,0),drag));
        require(!pad.live&&pad.releases==3&&pad.keys==3&&pad.entries==3&&pad.moved==-40,"Esc exits and releases");
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        require(TabletHid.inset(.94f,TabletHid.span(1920))==-64&&
            TabletHid.inset(.06f,TabletHid.span(1920))==64&&
            TabletHid.inset(0f,TabletHid.span(1200))>0,"calibrated edge placement");
        TabletHid usb=new TabletHid(out);
        rejected(()->usb.mouse(0,0,0,0));
        usb.register();
        rejected(usb::register);
        usb.mouse(256,-2,3,-1);
        usb.keyboard(2,new int[]{4,0,0,0,0,0});
        rejected(()->usb.keyboard(0,new int[]{41,0,0,0,0,0}));
        rejected(()->usb.keyboard(0,new int[]{0,0,0,0,0,102}));
        usb.close();usb.close();
        rejected(()->usb.mouse(0,0,0,0));
        String[] lines=out.toString("US-ASCII").split("\n");
        require(lines.length==6&&lines[0].contains("TabletShare Mouse")&&lines[1].contains("TabletShare Keyboard"),"static registrations");
        require(lines[2].endsWith("[3,0,1,254,255,255]}")&&lines[3].endsWith("[2,0,4,0,0,0,0,0]}"),"fixed output");
        require(lines[4].endsWith("[0,0,0,0,0,0]}")&&lines[5].endsWith("[0,0,0,0,0,0,0,0]}"),"unplug cleanup");
        System.out.println("PASS: global HID explicit entry, release, drag, wheel, keyboard, offset, edge return, Esc, bounded numeric reports");
    }
}
