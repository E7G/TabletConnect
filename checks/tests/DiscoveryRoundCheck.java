// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import android.content.Context;
import android.net.nsd.*;
import android.os.Handler;
import java.net.InetAddress;
import java.util.*;

/** Exercise the app's actual LanDiscovery with delayed and missing framework callbacks. */
final class DiscoveryRoundCheck extends NsdManager implements LanDiscovery.Listener {
    private DiscoveryListener observer;
    private final List<NsdServiceInfo> queried=new ArrayList<>();
    private final List<Step> steps=new ArrayList<>();
    public void progress(String key,Step step){steps.add(step);}
    private final List<ResolveListener> attempts=new ArrayList<>();
    private final List<String> order=new ArrayList<>(),found=new ArrayList<>();
    private final Set<ResolveListener> stopped=new HashSet<>();
    private boolean throwOnce,paused,asleep;
    private int starts,stops;
    private int rememberedType=-1;
    public int boundType(String name){return name.equals("0102030A")?rememberedType:-1;}
    public boolean allowLateRefresh(String name,int type){
        return !asleep&&type==rememberedType&&rememberedType>0&&name.equals("0102030A")&&interested(name);
    }
    private final LanDiscovery app=new LanDiscovery(new Context(this));
    public void discoverServices(String type,int protocol,DiscoveryListener listener){
        starts++;observer=listener;listener.onDiscoveryStarted(type);
    }
    public void stopServiceDiscovery(DiscoveryListener listener){stops++;listener.onDiscoveryStopped("fixture");}
    public void resolveService(NsdServiceInfo info,ResolveListener l){
        attempts.add(l);order.add(info.getServiceName());queried.add(info);
        if(throwOnce){throwOnce=false;throw new IllegalArgumentException("busy");}
    }
    public void stopServiceResolution(ResolveListener l){stopped.add(l);}
    public void status(String ignored){}
    public void found(LanDiscovery.Target t){found.add(t.id);}
    public boolean interested(String service){return !paused&&!service.equalsIgnoreCase("FFFFFFFF");}
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static NsdServiceInfo info(int id,boolean empty)throws Exception{
        byte[] app={0,0,(byte)(id==10?1:4),1,2,3,(byte)id,10,3,1,1,2};
        return new NsdServiceInfo(String.format(Locale.ROOT,"010203%02x",id),Base64.getEncoder().encode(app),
            empty?new InetAddress[0]:new InetAddress[]{InetAddress.getByAddress(new byte[]{10,33,55,(byte)id})});
    }
    public static void main(String[] args)throws Exception{run();}
    private static NsdServiceInfo waking(int type,boolean hasPort)throws Exception{
        byte[] data={0,0,(byte)type,1,2,3,10,10,3,1,1,2};
        if(!hasPort)data=Arrays.copyOf(data,7);
        return new NsdServiceInfo("0102030A",Base64.getEncoder().encode(data),
            InetAddress.getByAddress(new byte[]{10,33,55,10}));
    }
    private static void wakeup()throws Exception{
        for(int type:new int[]{1,2,4,21}){
            DiscoveryRoundCheck r=new DiscoveryRoundCheck();
            r.app.watchOverview(r);
            NsdServiceInfo early=waking(type,false),ready=waking(type,true);
            r.observer.onServiceFound(early);Handler.advance(0);
            r.attempts.get(0).onServiceResolved(early);Handler.advance(500);
            check(r.found.isEmpty()&&r.attempts.size()==2,"missing port cached as a finished discovery");
            r.attempts.get(1).onServiceResolved(early);Handler.advance(2000);
            r.attempts.get(2).onServiceResolved(early);Handler.advance(0);
            for(int i=0;i<50;i++)r.observer.onServiceFound(ready);
            Handler.advance(499);
            check(r.attempts.size()==3,"duplicate callback bypassed retry spacing");
            Handler.advance(1);
            check(r.attempts.size()==4&&r.queried.get(3)==ready,"latest announcement was lost");
            r.attempts.get(2).onServiceResolved(early);r.attempts.get(3).onServiceResolved(ready);
            Handler.advance(0);
            r.observer.onServiceFound(ready);Handler.advance(120000);
            check(r.found.equals(List.of("0102030A"))&&r.attempts.size()==4,"resolved more than once");
            check(r.steps.equals(List.of(Step.ANNOUNCED,Step.WAIT_PORT,Step.READY)),"phase history");
            r.app.stop();Handler.advance(0);check(Handler.idle(),"late retry after success");
        }
        System.out.println("PASS: wake announcements, late KCP port, fresh NSD handle, no duplicate resolutions");
    }
    private static DiscoveryRoundCheck waiting(boolean watch,NsdServiceInfo info)throws Exception{
        DiscoveryRoundCheck r=new DiscoveryRoundCheck();
        if(watch)r.app.watchOverview(r);else r.app.startOverview(r);
        r.observer.onServiceFound(info);Handler.advance(0);
        for(int attempt=0;attempt<3;attempt++){
            r.attempts.get(attempt).onServiceResolved(info);Handler.advance(attempt==0?500:attempt==1?2000:0);
        }
        return r;
    }
    private static void bounds()throws Exception{
        NsdServiceInfo early=waking(1,false),ready=waking(1,true),noHost=info(10,true);
        DiscoveryRoundCheck r=waiting(true,early);
        Handler.advance(7999);check(r.attempts.size()==3,"watch recovery too early");
        Handler.advance(1);r.attempts.get(3).onServiceResolved(early);Handler.advance(29999);
        check(r.attempts.size()==4,"unbounded refresh");
        Handler.advance(1);r.attempts.get(4).onServiceResolved(early);Handler.advance(0);
        for(int i=0;i<100;i++)r.observer.onServiceFound(ready);
        Handler.advance(120000);
        check(r.attempts.size()==5&&r.found.isEmpty()&&Handler.idle()&&
            r.steps.equals(List.of(Step.ANNOUNCED,Step.WAIT_PORT,Step.UNRESOLVED)),"watch attempt cap");
        r.observer.onServiceLost(early);r.observer.onServiceFound(ready);Handler.advance(0);
        r.attempts.get(5).onServiceResolved(ready);Handler.advance(0);
        check(r.found.size()==1,"genuine rediscovery");
        r.app.stop();Handler.advance(0);
        r=waiting(false,early);Handler.advance(120000);
        check(r.attempts.size()==3&&Handler.idle(),"single scan budget");
        for(int mode=0;mode<4;mode++){
            r=waiting(true,noHost);
            if(mode==0)r.observer.onServiceLost(early);
            if(mode==1)r.app.stop();
            if(mode==2)r.paused=true;
            if(mode==3)r.app.watchOverview(r);
            Handler.advance(120000);
            check(r.attempts.size()==3&&r.found.isEmpty()&&Handler.idle(),"cancel delayed attempt "+mode);
            r.app.stop();Handler.advance(0);
        }
        r=waiting(true,early);Handler.advance(8000);
        r.attempts.get(3).onServiceResolved(waking(4,true));Handler.advance(120000);
        check(r.found.isEmpty()&&r.attempts.size()==4&&Handler.idle(),"type changed during retry");
        r.app.stop();Handler.advance(0);
        r=waiting(true,noHost);Handler.advance(8000);
        r.observer.onServiceFound(ready);r.attempts.get(3).onServiceResolved(noHost);
        Handler.advance(500);
        check(r.attempts.size()==5&&r.queried.get(4)==ready,"refresh during resolve");
        r.attempts.get(4).onServiceResolved(ready);Handler.advance(0);
        check(r.found.size()==1&&r.steps.equals(List.of(Step.ANNOUNCED,Step.WAIT_HOST,Step.READY)),"late host");
        r.app.stop();Handler.advance(0);
        System.out.println("PASS: bounded late port and host, sleep budget, withdrawal, replaced watch, stale type, in-flight refresh");
    }
    private static DiscoveryRoundCheck exhausted(NsdServiceInfo early,int type)throws Exception{
        DiscoveryRoundCheck r=waiting(true,early);
        r.rememberedType=type;
        Handler.advance(8000);
        r.attempts.get(3).onServiceResolved(early);Handler.advance(30000);
        r.attempts.get(4).onServiceResolved(early);Handler.advance(0);
        check(r.attempts.size()==5&&r.steps.contains(Step.UNRESOLVED),"missing exhaustion");
        return r;
    }
    private static void silentRecovery()throws Exception{
        int cases=0;
        for(int type:new int[]{1,2,4,21}) for(String mode:List.of("silent","ready","pc-first","late",
                "paused","asleep","locked","unknown","stop","rotate","incomplete","busy","withdrawn","rebound",
                "late-old","revoked","same-peer","empty","wrong","idle","joined")){
            DiscoveryRoundCheck r=new DiscoveryRoundCheck();
            String id="0102030A";
            r.rememberedType=mode.equals("unknown")?-1:type;
            boolean[] unlocked={true};
            NsdServiceInfo early=waking(type,false),ready=waking(type,true),pc=info(11,false);
            List<String> waiting=new ArrayList<>();
            if(!mode.equals("empty"))waiting.add(id);
            if(mode.equals("idle"))r.app.watchOverview(r);
            else r.app.watchAfterRestore(r,waiting,()->unlocked[0]);
            waiting.clear(); // do not retain the service's mutable collection
            Handler.advance(0);
            DiscoveryListener first=r.observer;
            if(mode.equals("pc-first")){
                first.onServiceFound(pc);Handler.advance(0);
                r.attempts.get(0).onServiceResolved(pc);Handler.advance(0);
                check(r.found.equals(List.of("0102030B")),"early computer");
            }
            Handler.advance(14999);
            check(first==r.observer,"premature listener restart");
            if(mode.equals("locked"))unlocked[0]=false;
            if(mode.equals("asleep"))r.asleep=true;
            if(mode.equals("paused"))r.paused=true;
            if(mode.equals("rotate"))r.app.watchOverview(r);
            if(mode.equals("stop"))r.app.stop();
            if(mode.equals("rebound"))r.rememberedType=3;
            if(mode.equals("busy"))first.onServiceFound(pc);
            if(mode.equals("incomplete")||mode.equals("same-peer")||mode.equals("withdrawn")||mode.equals("joined")){
                first.onServiceFound(early);Handler.advance(0);
                if(mode.equals("withdrawn"))first.onServiceLost(early);
                else if(mode.equals("incomplete"))r.attempts.get(0).onServiceResolved(early);
                else if(mode.equals("joined"))r.attempts.get(0).onServiceResolved(ready);
            }
            Handler.advance(1);
            boolean restart=List.of("silent","ready","pc-first","late","late-old","withdrawn","revoked","wrong").contains(mode);
            check(r.starts==(mode.equals("rotate")||restart?2:1),"restore listener decision "+type+" "+mode);
            check(r.steps.stream().filter(s->s.name().equals("RECHECK")).count()==(restart?1:0),"restore phase "+mode);
            if(restart){
                DiscoveryListener next=r.observer;
                int before=r.attempts.size();
                first.onServiceFound(ready);first.onDiscoveryStopped("old");Handler.advance(0);
                check(r.attempts.size()==before&&r.observer==next&&r.stops==1,"retired callback");
                if(mode.equals("late"))Handler.advance(70000);
                if(!mode.equals("silent")&&!mode.equals("late-old")){
                    next.onServiceFound(ready);Handler.advance(0);
                    check(r.attempts.size()==before+1,"resolve fresh announcement");
                    if(mode.equals("revoked"))r.paused=true;
                    r.attempts.get(before).onServiceResolved(mode.equals("wrong")?info(11,false):ready);
                }
                Handler.advance(120000);
                boolean found=List.of("ready","pc-first","late","withdrawn").contains(mode);
                check(r.found.contains(id)==found && r.starts==2 && r.stops==1,"no recycled address or repeat "+mode);
                if(mode.equals("pc-first"))check(r.found.equals(List.of("0102030B",id)),"computer interrupted");
            }
            r.app.stop();Handler.advance(0);
            check(Handler.idle()&&r.stops==r.starts,"restore cleanup "+mode);
            cases++;
        }
        System.out.println("PASS: "+cases+" restore watches: 15s silent recovery, other discovery preserved, no blind endpoint, no timer loop");
    }
    private static void finalAttemptUpdate()throws Exception{
        int cases=0;
        for(int type:new int[]{1,2,4,21})for(String mode:List.of("ready","failed","hung",
                "stop","withdrawn","paused","asleep","type","unknown","lost","rebound","wrong","unbound","silent")){
            NsdServiceInfo early=waking(type,false),ready=waking(type,true);
            DiscoveryRoundCheck r=waiting(true,early);
            r.rememberedType=mode.equals("unknown")?-1:type;
            Handler.advance(8000);
            r.attempts.get(3).onServiceResolved(early);Handler.advance(30000);
            check(r.attempts.size()==5,"missing fifth lookup");
            if(!mode.equals("silent")){
                for(int i=0;i<25;i++)r.observer.onServiceFound(early);
                r.observer.onServiceFound(ready);
            }
            if(mode.equals("asleep"))r.asleep=true;
            if(mode.equals("hung"))Handler.advance(3500);
            else if(mode.equals("failed"))r.attempts.get(4).onResolveFailed(early,3);
            else r.attempts.get(4).onServiceResolved(early);
            Handler.advance(0);
            if(mode.equals("stop"))r.app.stop();
            if(mode.equals("withdrawn"))r.observer.onServiceLost(ready);
            if(mode.equals("paused"))r.paused=true;
            if(mode.equals("type"))r.rememberedType=3;
            Handler.advance(499);
            check(r.attempts.size()==5&&r.found.isEmpty(),"required debounce");
            Handler.advance(1);
            boolean resolve=List.of("ready","hung","failed","lost","rebound","wrong","unbound").contains(mode);
            check(r.attempts.size()==(resolve?6:5),"lost announcement during fifth lookup "+type+" "+mode);
            if(resolve){
                check(r.queried.get(5)==ready,"not using latest NSD handle");
                if(mode.equals("lost"))r.observer.onServiceLost(ready);
                if(mode.equals("rebound"))r.rememberedType=50;
                if(mode.equals("unbound"))r.rememberedType=-1;
                r.attempts.get(4).onServiceResolved(ready);
                Handler.advance(0);check(r.found.isEmpty(),"accepted superseded lookup");
                r.attempts.get(5).onServiceResolved(mode.equals("wrong")?waking(3,true):ready);
                Handler.advance(0);
                if(!mode.equals("lost"))r.observer.onServiceFound(ready);
            }
            Handler.advance(120000);
            boolean found=List.of("ready","failed","hung").contains(mode);
            check(r.found.size()==(found?1:0)&&r.attempts.size()==(resolve?6:5)&&Handler.idle(),
                    "callback, binding or retry budget "+mode);
            r.app.stop();Handler.advance(0);
            cases++;
        }
        System.out.println("PASS: "+cases+" fifth resolution races: new handle, hung, pause, screen, withdrawal and binding");
    }
    private static void lateKnown()throws Exception{
        for(int type:new int[]{1,2,4,21}){
            NsdServiceInfo early=waking(type,false), ready=waking(type,true);
            DiscoveryRoundCheck r=exhausted(early,type);
            for(int i=0;i<100;i++)r.observer.onServiceFound(early);
            Handler.advance(8000);
            check(r.attempts.size()==5&&Handler.idle(),"no polling after the ordinary watch expires");
            // No onServiceLost was received. A fresh announcement alone must
            // not be used as the target or bypass a new resolve.
            r.observer.onServiceFound(early);
            for(int i=0;i<100;i++)r.observer.onServiceFound(ready);
            Handler.advance(499);check(r.attempts.size()==5,"lost debounce");
            Handler.advance(1);
            check(r.attempts.size()==6&&r.queried.get(5)==ready,"late known service stuck until watch rotation");
            r.attempts.get(4).onServiceResolved(ready);Handler.advance(0);
            check(r.found.isEmpty(),"stale resolver resurrected");
            r.attempts.get(5).onServiceResolved(ready);Handler.advance(0);
            r.observer.onServiceFound(ready);Handler.advance(120000);
            check(r.found.equals(List.of("0102030A"))&&r.attempts.size()==6&&Handler.idle(),"late success count");
            r.app.stop();Handler.advance(0);
        }
        NsdServiceInfo noHost=info(10,true),ready=waking(1,true);
        for(String mode:List.of("unknown","wrong-type","rebound","sleep","stop","lost","paused",
                "stale-type","stale-id","absent","withdrawn","rotate","unbound","ready")){
            DiscoveryRoundCheck r=exhausted(noHost,mode.equals("unknown")?-1:mode.equals("wrong-type")?2:1);
            if(mode.equals("sleep"))r.paused=true;
            Handler.advance(9000);
            if(mode.equals("sleep"))r.paused=false;
            r.observer.onServiceFound(ready);Handler.advance(0);
            if(mode.equals("stop"))r.app.stop();
            if(mode.equals("lost"))r.observer.onServiceLost(ready);
            if(mode.equals("rebound"))r.rememberedType=2;
            if(mode.equals("paused"))r.paused=true;
            if(mode.equals("rotate"))r.app.watchOverview(r);
            Handler.advance(500);
            boolean resolve=List.of("stale-type","stale-id","absent","withdrawn","unbound","ready").contains(mode);
            check(r.attempts.size()==(resolve?6:5),"late eligibility "+mode);
            if(resolve){
                if(mode.equals("withdrawn"))r.paused=true;
                if(mode.equals("unbound"))r.rememberedType=-1;
                NsdServiceInfo wrong=new NsdServiceInfo(ready.getServiceName(),
                        info(11,false).getAttributes().get("appDATA"),ready.getHostAddresses().get(0));
                r.attempts.get(5).onServiceResolved(mode.equals("stale-type")?waking(2,true):
                        mode.equals("stale-id")?wrong:mode.equals("absent")?noHost:ready);
                Handler.advance(9000);
                for(int i=0;i<100;i++)r.observer.onServiceFound(ready);
            }
            Handler.advance(120000);
            check(r.found.size()==(mode.equals("ready")?1:0)&&r.attempts.size()==(resolve?6:5)
                    &&Handler.idle(),"late no rearm or stale endpoint "+mode);
            r.app.stop();Handler.advance(0);
        }
        System.out.println("PASS: exhausted watch, fresh announcement for known peers only, one late resolve, no stale delivery");
    }
    private static void missingRecord()throws Exception{
        NsdServiceInfo blank=new NsdServiceInfo("0102030a",null);
        for(int type:new int[]{1,2,4,21}){
            for(String mode:List.of("txt","callback","hung","during","port","second-failure",
                    "foreign","wrong-type","bad-final","bad-early","sleep","paused","pause-in-flight",
                    "lost","rotated","stop","rebound","unbound","short","other","silent")){
                DiscoveryRoundCheck r=new DiscoveryRoundCheck();
                r.rememberedType=mode.equals("unbound")?-1:mode.equals("other")?50:type;
                if(mode.equals("short"))r.app.startOverview(r);else r.app.watchOverview(r);
                NsdServiceInfo ready=waking(type,true);
                NsdServiceInfo wrong=new NsdServiceInfo("0102030a",info(11,false).getAttributes().get("appDATA"),
                    ready.getHostAddresses().get(0));
                r.observer.onServiceFound(blank);Handler.advance(0);
                for(int i=0;i<3;i++){
                    ResolveListener attempt=r.attempts.get(i);
                    if(i==2&&mode.equals("during"))r.observer.onServiceFound(ready);
                    if(mode.equals("hung"))Handler.advance(3500);
                    else if(mode.equals("callback"))attempt.onResolveFailed(blank,3);
                    else attempt.onServiceResolved(i==2&&mode.equals("bad-early")?wrong:blank);
                    Handler.advance(i==0?500:i==1?2000:0);
                }
                if(!mode.equals("during")){
                    Handler.advance(9000);
                    check(r.attempts.size()==3,"no new lookup without a fresh event");
                    if(mode.equals("sleep"))r.asleep=true;
                    if(!mode.equals("silent")){
                        for(int i=0;i<100;i++)r.observer.onServiceFound(blank);
                        r.observer.onServiceFound(ready);Handler.advance(0);
                    }
                    if(mode.equals("paused"))r.paused=true;
                    if(mode.equals("lost"))r.observer.onServiceLost(ready);
                    if(mode.equals("rotated"))r.app.watchOverview(r);
                    if(mode.equals("stop"))r.app.stop();
                    if(mode.equals("rebound"))r.rememberedType=type==1?2:1;
                }
                Handler.advance(499);check(r.attempts.size()==3,"missing-record burst not merged");
                Handler.advance(1);
                boolean retry=List.of("txt","callback","hung","during","port","second-failure",
                        "foreign","wrong-type","bad-final","pause-in-flight").contains(mode);
                check(r.attempts.size()==(retry?4:3),"missing TXT recovery "+mode+" "+type);
                if(retry){
                    check(r.queried.get(3)==ready,"must resolve the latest handle");
                    r.attempts.get(2).onServiceResolved(ready);Handler.advance(0);
                    check(r.found.isEmpty(),"ignore previous callback");
                    if(mode.equals("pause-in-flight"))r.paused=true;
                    ResolveListener pending=r.attempts.get(3);
                    if(mode.equals("second-failure"))pending.onResolveFailed(ready,3);
                    else pending.onServiceResolved(mode.equals("foreign")?wrong:mode.equals("port")?
                        waking(type,false):mode.equals("wrong-type")?waking(type==1?2:1,true):
                        mode.equals("bad-final")?new NsdServiceInfo("0102030a",new byte[]{42}):ready);
                    Handler.advance(0);
                    for(int i=0;i<100;i++)r.observer.onServiceFound(ready);
                }
                Handler.advance(120000);
                boolean found=List.of("txt","callback","hung","during").contains(mode);
                check(r.found.size()==(found?1:0)&&r.attempts.size()==(retry?4:3),"stale endpoint or rearmed "+mode);
                r.app.stop();Handler.advance(0);check(Handler.idle(),"pending work "+mode);
            }
        }
        System.out.println("PASS: missing TXT or resolver unavailable, 84 watch cases, one verified-type refresh, no cached endpoint");
    }
    static void run()throws Exception{
        silentRecovery();
        missingRecord();
        wakeup();
        bounds();
        lateKnown();
        finalAttemptUpdate();
        NsdServiceInfo phone=info(10,false),pc=info(11,false);
        DiscoveryRoundCheck r=new DiscoveryRoundCheck();
        r.app.watchOverview(r);
        r.observer.onServiceFound(new NsdServiceInfo("FFFFFFFF",null));
        r.observer.onServiceFound(phone);r.observer.onServiceFound(pc);Handler.advance(0);
        check(r.order.equals(List.of(phone.getServiceName())),"only first eligible service");
        ResolveListener old=r.attempts.get(0);
        Handler.advance(3500);
        check(r.stopped.contains(old)&&r.attempts.size()==2,"hung phone blocked computer");
        old.onServiceResolved(phone);Handler.advance(0);
        check(r.found.isEmpty(),"late result after timeout");
        r.attempts.get(1).onServiceResolved(pc);Handler.advance(500);
        check(r.found.equals(List.of("0102030B"))&&r.attempts.size()==3,"computer first, retry phone");
        r.attempts.get(2).onServiceResolved(info(10,true));Handler.advance(2000);
        check(r.attempts.size()==4,"retry incomplete address");
        r.attempts.get(3).onServiceResolved(phone);Handler.advance(0);
        check(r.found.equals(List.of("0102030B","0102030A")),"both discovered");
        r.app.stop();Handler.advance(0);check(Handler.idle(),"no pending tasks");
        r=new DiscoveryRoundCheck();r.throwOnce=true;r.app.watchOverview(r);
        r.observer.onServiceFound(phone);Handler.advance(500);
        check(r.attempts.size()==2,"retry synchronous failure");
        r.attempts.get(1).onResolveFailed(phone,3);Handler.advance(2000);
        r.attempts.get(2).onResolveFailed(phone,3);Handler.advance(120000);
        check(r.attempts.size()==3&&Handler.idle(),"no unlimited retries");
        r.observer.onServiceLost(phone);r.observer.onServiceFound(phone);Handler.advance(0);
        old=r.attempts.get(3);
        r.observer.onServiceLost(phone);r.observer.onServiceFound(phone);Handler.advance(0);
        old.onResolveFailed(phone,3);old.onServiceResolved(phone);Handler.advance(0);
        check(r.stopped.contains(old)&&r.attempts.size()==5&&r.found.isEmpty(),"withdrawal and generation isolation");
        r.attempts.get(4).onResolveFailed(phone,3);Handler.advance(0);
        r.paused=true;Handler.advance(6000);
        check(r.attempts.size()==5,"pause cancels retries");
        r.app.stop();Handler.advance(0);
        r=new DiscoveryRoundCheck();r.app.startOverview(r);
        r.observer.onServiceFound(phone);Handler.advance(0);
        r.app.stop();r.attempts.get(0).onServiceResolved(phone);Handler.advance(0);
        check(r.stopped.size()==1&&Handler.idle()&&r.found.isEmpty(),"stop cancels everything");
        r=new DiscoveryRoundCheck();r.app.startOverview(r);
        r.observer.onServiceFound(phone);r.observer.onServiceFound(phone);Handler.advance(0);
        check(r.attempts.size()==1,"duplicate discovery");
        r.attempts.get(0).onServiceResolved(pc);Handler.advance(4000);
        check(r.attempts.size()==1&&r.found.isEmpty(),"different service is not a transient failure");
        r.observer.onServiceLost(phone);r.observer.onServiceFound(phone);Handler.advance(0);
        r.attempts.get(1).onServiceResolved(new NsdServiceInfo(phone.getServiceName(),
                pc.getAttributes().get("appDATA"),pc.getHostAddresses().get(0)));
        Handler.advance(4000);
        check(r.attempts.size()==2&&r.found.isEmpty(),"wrong AppData id");
        r.observer.onServiceLost(phone);r.observer.onServiceFound(phone);Handler.advance(0);
        r.attempts.get(2).onServiceResolved(new NsdServiceInfo(phone.getServiceName(),null));
        Handler.advance(500);check(r.attempts.size()==4,"missing TXT");
        Handler.advance(6500);
        check(r.attempts.size()==5&&r.stopped.contains(r.attempts.get(4))&&Handler.idle(),
                "15 second scan deadline still applies");
        r=new DiscoveryRoundCheck();r.app.watchOverview(r);
        r.observer.onServiceFound(phone);Handler.advance(0);
        r.paused=true;r.attempts.get(0).onServiceResolved(phone);Handler.advance(3500);
        check(r.found.isEmpty()&&r.attempts.size()==1,"paused before completion");
        r.app.stop();Handler.advance(0);check(Handler.idle(),"cleanup after pause");
        System.out.println("PASS: real discovery queue, hung phone releases PC, retry incomplete host, bounded failure, withdrawal, pause, stop and late callbacks");
    }
}
