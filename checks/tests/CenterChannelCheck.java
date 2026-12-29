// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.net.InetAddress;
import java.security.KeyPair;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.InboxCheck.ok;

/** All identities, commands and telemetry here are synthetic. No Android or audio. */
final class CenterChannelCheck implements CenterChannel.Host {
 boolean live=true,allowed=false,playing;
 int count,seen=-1;
 int verified;
 public void phoneRequestVerified(){verified++;}
 public boolean live(){return live;}
 public int percent(){return 73;}
 int plug=2;
 public int plugged(){return plug;}
 public boolean allowsRing(){return allowed;}
 public boolean sounding(){return playing;}
 LocateTone.Playback captured;
 public LocateTone.Playback playback(){return captured;}
 public int ring(int m){
  if(m==3)return playing?100:101;
  count++;playing=m==1;return 0;
 }
 boolean handset=true,phone;
 public boolean phonePeer(){return phone;}
 boolean panel;
 public boolean powerPanelVisible(){return panel;}
 public boolean desktop(){return !handset;}
 public boolean queryBattery(){return handset;}
 int readings,lastPlug=-1;
 public void observed(int percent,int plug){seen=percent;lastPlug=plug;readings++;}
 private static void phoneFairness(){
  CenterChannel.Probe probe=new CenterChannel.Probe();
  ok(!probe.schedule(400,false,true)&&!probe.schedule(450,true,false));
  ok(probe.schedule(500,true,true)); // no 15 minute penalty after boot
  ok(!probe.schedule(600,true,true));
  ok(!probe.schedule(1000,false,true)&&!probe.beginAttempt(2000));
  probe.finished(); // left before the 1.5 s debounce, no phone request
  ok(probe.schedule(2100,true,true)&&probe.beginAttempt(3600)&&!probe.beginAttempt(3601));
  probe.finished();
  ok(!probe.schedule(200000,true,true)); // no periodic poll on a stationary page
  ok(!probe.schedule(200001,false,true)&&probe.schedule(200002,true,true));
  ok(probe.beginAttempt(201502));probe.finished();
  ok(!probe.schedule(202000,false,true)&&!probe.schedule(202001,true,true));
  ok(!probe.schedule(291501,true,true)&&probe.schedule(291502,true,true));probe.finished();
  ok(!probe.schedule(291503,true,true)); // aborted while still visible: no polling loop
  ok(!probe.schedule(291504,false,true)&&probe.schedule(291505,true,true));probe.finished();
  long wall=System.currentTimeMillis();
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=true;
  CenterChannel phoneGate=new CenterChannel(host);
  CenterChannel.Exchange lane=phoneGate.openInbound(false);
  byte[] ask=CenterChannel.request(CenterChannel.POWER,wall);
  if(lane.tick(0)!=null)throw new AssertionError("unsolicited reverse power on background phone child");
  host.panel=true;
  ok(lane.tick(1)==null&&!lane.yieldPhone(9999,true)&&lane.yieldPhone(10000,true));
  lane=phoneGate.openInbound(false);
  ok(Arrays.equals(lane.tick(10001),ask));
  host.panel=false;
  ok(lane.tick(70001)==null);
  lane.closeInbound();
  lane=phoneGate.openInbound(false);
  ok(lane.receive(ask,10002,wall)[3]==73&&lane.tick(10003)==null);
  host.panel=true;
  ok(lane.tick(10004)==null);
  lane.closeInbound();
  lane=phoneGate.openInbound(false);
  host.panel=false;
  ok(lane.tick(10005)==null);
  lane.closeInbound();
  System.out.println("PASS: background phone answers first, foreground reverse read scoped to original visible visit");
  ok(!phoneGate.hasInbound());
  lane=phoneGate.openInbound(false);
  ok(lane.receive(ask,12000,wall)[3]==73);
  ok(!lane.yieldPhone(13999,true)&&!lane.yieldPhone(14000,false));
  java.util.concurrent.CompletableFuture<byte[]> query=phoneGate.submit(CenterChannel.STATUS);
  ok(!lane.yieldPhone(14001,true));
  ok(Arrays.equals(lane.tick(14002),new byte[]{3,0,3}));
  lane.receive(ask,14003,wall);
  ok(!lane.yieldPhone(16500,true)&&!query.isDone());
  lane.receive(new byte[]{6,1,3,101},17000,wall);
  ok(query.isDone()&&!lane.yieldPhone(18999,true)&&lane.yieldPhone(19000,true));
  ok(!phoneGate.hasInbound()&&phoneGate.submit(CenterChannel.POWER)==null);
  CenterChannel.Exchange newer=phoneGate.openInbound(false);
  lane.closeInbound();
  ok(phoneGate.hasInbound()&&newer.receive(ask,19001,wall)[3]==73);
  newer.closeInbound();
  host.phone=false;host.handset=false;
  CenterChannel.Exchange pc=phoneGate.openInbound(true);
  pc.receive(ask,100,wall);
  ok(!pc.yieldPhone(85000,true));
  pc.closeInbound();
  System.out.println("PASS: no background redial, first-boot probe, phone idle release after ACK, manual command held, PC isolation");
 }
 static void inboundCardBudget(){
  long wall=System.currentTimeMillis();
  byte[] power=CenterChannel.request(0,wall),status=CenterChannel.request(3,wall);
  for(int test=0;test<6;test++){
   CenterChannelCheck h=new CenterChannelCheck();
   h.allowed=h.phone=true;
   CenterChannel gate=new CenterChannel(h);
   CenterChannel.Exchange original=test==2?gate.openInbound(false):null;
   CenterChannel.Exchange lane=gate.openInbound(false);
   long first=70000,end=first+20000;
   for(long t=first;t<end;t+=1000){
    byte[] ask=test==0?power:status;
    ok(lane.receive(ask,t,wall)!=null);
    ok(!lane.yieldPhone(t,true));
   }
   if(test==3||test==4){
    h.captured=new LocateTone.Playback();
    ok(CenterChannel.response(1,lane.receive(CenterChannel.request(1,wall),end-1,wall))==0);
    ok(!lane.yieldPhone(end,true)&&lane.tick(end)[3]==100&&h.playing);
    ok(!lane.yieldPhone(end+10000,true));
    if(test==3){
     ok(CenterChannel.response(2,lane.receive(CenterChannel.request(2,wall+1),end+11000,wall))==0);
     ok(!lane.yieldPhone(end+11000,true)&&lane.tick(end+11000)[3]==101);
     end+=13000;
    }else{
     h.captured.finish(LocateTone.End.TIMEOUT);
     h.playing=false;
     ok(!lane.yieldPhone(end+20001,true));
     ok(Arrays.equals(lane.tick(end+20001),new byte[]{6,1,4,1,46}));
     end+=22001;
    }
   }else if(test==5){
    java.util.concurrent.CompletableFuture<byte[]> query=gate.submit(CenterChannel.STATUS);
    ok(Arrays.equals(lane.tick(end-1),status)&&!lane.yieldPhone(end,true));
    lane.receive(new byte[]{6,1,3,101},end+10,wall);
    ok(query.isDone());
    end+=2010;
   }
   ok(!lane.yieldPhone(end-1,true)&&!lane.yieldPhone(end,false));
   ok(lane.receive(power,end+2,wall)!=null);
   if(!lane.yieldPhone(end+3,true))throw new AssertionError("recurring profile stalled release: "+test);
   ok(lane.receive(status,end+4,wall)==null&&!h.playing);
   ok(gate.hasInbound()==(original!=null));
   if(original!=null)original.closeInbound();
   CenterChannel.Exchange fresh=gate.openInbound(false);
   ok(fresh.receive(power,end+5,wall)[3]==73&&!fresh.yieldPhone(end+10,true));
   fresh.closeInbound();
  }
  System.out.println("PASS: bounded inbound phone power/status, parallel child, late ACK, ringing, stop, timeout, pending command and fresh child");
 }
 static void playbackCause(){
  long wall=System.currentTimeMillis();
  for(LocateTone.End reason:LocateTone.End.values()){
   int expected;
   switch(reason){
    case TIMEOUT:expected=302;break;
    case NOTIFICATION:case BUTTON:expected=303;break;
    case REMOTE:expected=101;break;
    case FOCUS:expected=301;break;
    default:expected=300;
   }
   CenterChannelCheck h=new CenterChannelCheck();
   h.allowed=h.phone=true;
   CenterChannel gate=new CenterChannel(h);
   CenterChannel.Exchange lane=gate.openInbound(false);
   LocateTone.Playback first=h.captured=new LocateTone.Playback();
   ok(lane.tick(999)==null);
   ok(CenterChannel.response(1,lane.receive(CenterChannel.request(1,wall),1000,wall))==0);
   ok(Arrays.equals(lane.tick(1001),new byte[]{6,1,4,100}));
   // User taps at 19.99s, the transport polls late. Conversely, a new
   // child attached toward the end of a tone can see a very early timeout.
   first.finish(reason);
   first.finish(LocateTone.End.RELEASE);
   h.playing=false;
   h.captured=new LocateTone.Playback();
   long poll=reason==LocateTone.End.TIMEOUT?2100:21100;
   byte[] actual=lane.tick(poll);
   byte[] notice=expected<256?new byte[]{6,1,4,(byte)expected}:new byte[]{6,1,4,1,(byte)expected};
   if(!Arrays.equals(actual,notice))throw new AssertionError("incorrect end reason: "+reason+" "+Arrays.toString(actual));
   ok(lane.tick(poll+1)==null&&h.captured.state()==100&&first.state()==expected);
   ok(!lane.yieldPhone(poll+2000,false)&&lane.yieldPhone(poll+2000,true));
  }
  System.out.println("PASS: OS4 locate cause at source, delayed poll, reconnect timeout, focus, duplicate cleanup and session isolation");
 }
 static void sharedReads(){
  byte[] ask=CenterChannel.request(0,0),reply={5,1,-128,57,2,0,0,0,0,0,0};
  CenterChannelCheck h=new CenterChannelCheck();
  h.phone=h.allowed=true;
  CenterChannel gate=new CenterChannel(h);
  CenterChannel.Exchange warm=gate.exchange();
  ok(warm.welcomePhone(0)&&!warm.pendingPower(1)&&warm.refreshPower(2)==null);
  ok(Arrays.equals(warm.tailPower(9600),ask)&&warm.pendingPower(9700));
  ok(warm.visitRequest(0,9800,0)==null);
  ok(warm.receive(reply,9900,0)==null&&warm.powerAcceptedAt(9900)&&!warm.pendingPower(9900));
  ok(h.readings==1&&warm.visitRequest(0,9900,0)==null);
  ok(warm.visitRequest(0,10000,0)!=null&&warm.pendingPower(10000));
  ok(warm.receive(reply,10200,0)==null&&h.readings==2&&!warm.pendingPower(10201));
  ok(warm.visitSeconds(12000)==0&&warm.visitRequest(0,12000,0)==null);
  CenterChannel.Exchange fg=gate.exchange();
  ok(fg.refreshPower(0)==null&&Arrays.equals(fg.tick(10),ask)&&fg.pendingPower(10));
  ok(fg.refreshPower(20)==null&&fg.receive(reply,30,0)==null&&h.readings==3);
  ok(fg.offerLocate(30)&&Arrays.equals(fg.refreshPower(4000),ask));
  ok(fg.receive(reply,4050,0)==null&&h.readings==4&&fg.powerAcceptedAt(4050));
  ok(fg.awaitingCard(90029)&&!fg.awaitingCard(90030));
  CenterChannel.Exchange in=gate.openInbound(false);
  ok(fg.refreshPower(90031)==null&&in.refreshPower(90032)==null);
  in.closeInbound();
  h.live=false;
  ok(fg.refreshPower(90033)==null);
  System.out.println("PASS: one pending phone read, fresh same-level confirmation, no slot renewal or superseded refresh");
 }
 static void explicitReaders(){
  byte[] ask=CenterChannel.request(0,0);
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=host.panel=host.allowed=true;
  CenterChannel gate=new CenterChannel(host);
  CenterChannel.Exchange lane=gate.openInbound(false);
  ok(Arrays.equals(lane.tick(0),ask));
  ok(lane.receive(new byte[]{5,1,-128,55,0,0,0,0,0,0,0},20,0)==null);
  ok(host.readings==1&&host.seen==55);
  if(lane.tick(21)!=null)throw new AssertionError("phone battery response started unrequested tablet power feed");
  host.panel=false;
  ok(lane.receive(new byte[]{2,0,-127},100,0)[2]==-127);
  host.plug=1;
  if(lane.tick(3100)!=null)throw new AssertionError("nonstandard request promoted to standard subscription");
  ok(lane.receive(ask,3200,0)[4]==1);
  host.plug=0;
  ok(lane.tick(6199)==null&&lane.tick(6200)[4]==0);
  CenterChannel.Exchange other=gate.openInbound(false);
  ok(other.receive(ask,6300,0)[4]==0);
  host.plug=2;
  ok(lane.tick(9300)==null&&other.tick(9300)[4]==2);
  other.closeInbound();
  host.plug=4;
  ok(lane.tick(12300)==null&&host.count==0);
  lane.closeInbound();
  System.out.println("PASS: phone reverse read and nonstandard mask never subscribe, latest explicit reader only");
 }
 static void commandPowerTail(){
  byte[] ask=CenterChannel.request(0,0),status=CenterChannel.request(3,0);
  for(int mode=0;mode<11;mode++){
   CenterChannelCheck h=new CenterChannelCheck();
   h.phone=h.allowed=true;
   CenterChannel gate=new CenterChannel(h);
   CenterChannel.Exchange lane=gate.exchange();
   ok(lane.welcomePhone(0));
   ok(CenterChannel.response(3,lane.receive(status,4000,0))==101);
   // Status grants 8s; the first late power read extends once to 14.5s.
   ok(lane.receive(ask,11000,0)[4]==2);
   ok(lane.receive(mode==1?new byte[]{2,0,-127}:ask,14000,0)[4]==2);
   if(mode!=2)h.plug=0;
   if(mode==3)lane.cancelVisit();
   if(mode==4)h.allowed=false;
   if(mode==5)gate.openInbound(false).closeInbound();
   if(mode==6)h.playing=true;
   if(mode==7)h.live=false;
   if(mode==8)lane.closeInbound();
   long at=mode==9?15000:14500;
   ok(lane.visitSeconds(at)==0);
   boolean finalOnly=lane.finishingPower(at);
   if(mode==0&&!finalOnly)throw new AssertionError("unplug lost after STATUS and repeated late power");
   ok(finalOnly==(mode==0||mode==10));
   ok(lane.receive(status,at+1,0)==null&&lane.visitRequest(3,at+2,0)==null);
   if(mode==10)h.plug=2;
   if(mode==2)h.plug=0;
   ok(lane.tick(16999)==null);
   byte[] last=lane.tick(17000);
   if(mode==0)ok(Arrays.equals(last,new byte[]{5,1,-128,73,0,0,0,0,0,0,0}));
   else ok(last==null);
   ok(!lane.finishingPower(17001)&&lane.tick(19000)==null&&h.count==0);
  }
  System.out.println("PASS: STATUS and repeated late power, one final unplug, no command window renewal, cancel and revoke");
 }
 static void overlappingPower(){
  byte[] ask=CenterChannel.request(0,0),status=CenterChannel.request(3,0);
  CenterChannelCheck h=new CenterChannelCheck();
  h.phone=true;
  CenterChannel gate=new CenterChannel(h);
  CenterChannel.Exchange main=gate.openInbound(false),reader=gate.openInbound(false);
  ok(reader.tick(0)==null&&reader.receive(ask,100,0)[4]==2);
  h.plug=0;
  if(reader.yieldPhone(2100,true))throw new AssertionError("power reader retired before unplug could be sent");
  ok(reader.tick(3099)==null);
  byte[] unplug=reader.tick(3100);
  ok(unplug!=null&&unplug[0]==5&&unplug[4]==0);
  ok(reader.tick(3101)==null&&!reader.yieldPhone(3101,false));
  h.allowed=true;
  main.closeInbound();
  ok(gate.hasInbound()&&!gate.exchange().welcomePhone(3102));
  ok(gate.submit(0)==null&&reader.tick(3102)==null);
  ok(reader.yieldPhone(3103,true)&&!gate.hasInbound());
  main=gate.openInbound(false);reader=gate.openInbound(false);
  ok(main.receive(ask,4000,0)[4]==0&&reader.receive(ask,4100,0)[4]==0);
  java.util.concurrent.CompletableFuture<byte[]> action=gate.submit(3);
  ok(Arrays.equals(main.tick(4200),status)&&reader.tick(4200)==null);
  h.plug=1;
  ok(main.tick(7000)==null&&!reader.yieldPhone(7100,true)&&reader.tick(7100)[4]==1);
  main.receive(new byte[]{6,1,3,101},7200,0);
  ok(action.isDone()&&!action.isCompletedExceptionally());
  reader.closeInbound();
  ok(main.tick(7300)==null); // an old reader must not regain its subscription
  ok(main.receive(ask,7400,0)[4]==1);
  reader=gate.openInbound(false);
  ok(reader.receive(new byte[]{2,0,1},7450,0)==null);
  ok(reader.receive(status,7500,0)!=null);
  h.plug=2;
  ok(reader.tick(10500)==null&&main.tick(10500)[4]==2);
  ok(reader.receive(ask,10600,0)[4]==2);
  h.live=false;h.plug=0;
  ok(!gate.hasInbound()&&reader.tick(13600)==null&&main.tick(13600)==null);
  reader.closeInbound();main.closeInbound();
  System.out.println("PASS: overlapping inbound phone battery, latest reader only, throttle, release, revoke and command ownership");
 }
 private static void profileRetirement(){
  long wall=System.currentTimeMillis();
  CenterChannelCheck host=new CenterChannelCheck();
  host.handset=false;host.allowed=true;
  CenterChannel gate=new CenterChannel(host);
  byte[] ask=CenterChannel.request(0,wall),status=CenterChannel.request(3,wall);
  CenterChannel.Exchange pc=gate.openInbound(true),locate=gate.openInbound(true);
  ok(pc.receive(ask,0,wall)[3]==73);
  ok(pc.receive(new byte[]{3,0,1},1,wall)==null);
  host.plug=1;
  ok(pc.tick(3000)[4]==1&&!pc.yieldDesktop(30000,true));
  ok(CenterChannel.response(1,locate.receive(CenterChannel.request(1,wall),31000,wall))==0);
  ok(!locate.yieldDesktop(51000,true));
  ok(CenterChannel.response(3,locate.receive(status,51000,wall))==CenterChannel.RINGING);
  ok(!locate.yieldDesktop(56000,true));
  ok(CenterChannel.response(2,locate.receive(new byte[]{3,0,2},58000,wall))==0);
  ok(!locate.yieldDesktop(62999,true)&&!locate.yieldDesktop(63000,false));
  ok(locate.yieldDesktop(63001,true)&&!locate.yieldDesktop(63002,true));
  ok(locate.receive(ask,64000,wall)==null&&!pc.yieldDesktop(64000,true));
  CenterChannel.Exchange newer=gate.openInbound(true);
  ok(newer.receive(ask,64000,wall)[4]==1&&pc.yieldDesktop(64001,true));
  ok(!newer.yieldDesktop(100000,true)&&host.count==2&&!host.playing);
  newer.closeInbound();
  host.handset=true;host.phone=true;
  CenterChannel.Exchange first=gate.openInbound(false),second=gate.openInbound(false);
  ok(first.tick(0)==null&&second.tick(0)==null);
  ok(first.receive(ask,100,wall)[4]==1);
  host.plug=0;
  ok(!first.yieldPhone(2100,true)&&first.tick(2100)==null);
  ok(!first.yieldPhone(3100,true)&&first.tick(3100)[4]==0);
  ok(!first.yieldPhone(3110,false)&&first.yieldPhone(3150,true));
  ok(second.tick(3151)==null&&!gate.hasInbound()&&second.yieldPhone(3151,true));
  CenterChannel.Exchange fresh=gate.openInbound(false),duplicate=gate.openInbound(false);
  ok(duplicate.receive(ask,3200,wall)[4]==0&&duplicate.tick(3500)==null);
  ok(!duplicate.yieldPhone(5200,false)&&duplicate.yieldPhone(5300,true));
  ok(gate.hasInbound()&&fresh.tick(5400)==null);
  fresh.closeInbound();
  System.out.println("PASS: PC locate ACK and cooldown, newest power lane, phone cable change before release, passive duplicate");
 }
 static void lateCardPower(){
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=host.allowed=true;
  CenterChannel gate=new CenterChannel(host);
  byte[] status=CenterChannel.request(3,0),power=CenterChannel.request(0,0);
  for(int variant=0;variant<6;variant++){
   CenterChannel.Exchange card=gate.exchange();
   host.plug=1;
   ok(card.welcomePhone(0));
   ok(CenterChannel.response(3,card.receive(status,4051,0))==101);
   ok(card.receive(power,7254,0)[4]==1);
   ok(CenterChannel.response(3,card.receive(status,11533,0))==101);
   if(variant==0){
    ok(card.receive(new byte[]{2,0,-127},11545,0)!=null);
    ok(!card.awaitingCard(12051));continue;
   }
   ok(card.receive(power,11545,0)[4]==1);
   if(!card.awaitingCard(12178))throw new AssertionError("automatic card closed before cable throttle");
   if(variant==1){
    host.plug=0;
    ok(card.tick(14341)==null&&card.tick(14544)==null);
    ok(Arrays.equals(card.tick(14545),new byte[]{5,1,-128,73,0,0,0,0,0,0,0}));
   }else if(variant==2){
    for(int t=12200;t<15000;t+=200)ok(card.receive(power,t,0)!=null);
   }else if(variant==3){
    host.allowed=false;
    ok(!card.awaitingCard(12300)&&card.tick(14545)==null);
    host.allowed=true;continue;
   }else if(variant==4){
    card.cancelVisit();ok(!card.awaitingCard(12300));continue;
   }else{
    CenterChannel.Exchange inbound=gate.openInbound(false);
    ok(!card.awaitingCard(12300));inbound.closeInbound();continue;
   }
   ok(card.tick(15044)==null&&!card.awaitingCard(15045));
   ok(card.receive(power,15046,0)==null&&card.tick(18000)==null);
  }
  CenterChannel.Exchange late=gate.exchange();
  ok(late.welcomePhone(0)&&late.receive(status,11999,0)!=null);
  ok(late.receive(power,19998,0)!=null&&late.awaitingCard(19999)&&!late.awaitingCard(20000));
  ok(host.count==0);
  System.out.println("PASS: late automatic power reply, cable update once, bounded retries, revoke, inbound and 20s cap");
 }
 // No STATUS: a handset can read battery just before its automatic lane expires.
 static void lateBatteryOnly(){
  byte[] ask=CenterChannel.request(CenterChannel.POWER,0);
  byte[] unplugged={5,1,-128,73,0,0,0,0,0,0,0};
  for(int mode=0;mode<13;mode++){
   CenterChannelCheck host=new CenterChannelCheck();
   host.allowed=host.phone=true;
   CenterChannel gate=new CenterChannel(host);
   CenterChannel.Exchange v=gate.exchange();
   ok(v.welcomePhone(0));
   if(mode==1)ok(v.receive(ask,8000,0)[4]==2);
   if(mode==2)ok(v.idlePhoneSnapshot(9000)!=null);
   if(mode!=3)ok(v.receive(mode==4?new byte[]{2,0,-127}:ask,11500,0)[4]==2);
   if(mode!=5)host.plug=0;
   ok(v.tick(11999)==null&&!v.awaitingCard(12000));
   if(mode==5)host.plug=0;
   if(mode==6)v.cancelVisit();
   if(mode==7)host.live=false;
   if(mode==8)host.allowed=false;
   if(mode==9)gate.openInbound(false);
   if(mode==10)host.plug=2;
   if(mode==11)host.plug=-1;
   if(mode==12)v.closeInbound();
   ok(v.visitSeconds(12001)==0&&v.receive(ask,12001,0)==null);
   ok(v.receive(CenterChannel.request(1,1711111111111L),12002,1711111111111L)==null&&host.count==0);
   ok(v.tick(14499)==null);
   byte[] update=v.tick(14500);
   if(mode<3){
    if(!Arrays.equals(update,unplugged))throw new AssertionError("lost unplug after late battery-only read "+mode);
   }else ok(update==null);
   host.plug=1;
   ok(v.tick(14501)==null&&v.tick(17600)==null);
  }
  for(int mode=0;mode<6;mode++){
   CenterChannelCheck h=new CenterChannelCheck(); h.phone=h.allowed=true;
   CenterChannel gate=new CenterChannel(h);
   CenterChannel.Exchange v=gate.exchange();
   ok(v.welcomePhone(0)&&v.receive(ask,11999,0)!=null);
   h.plug=0;
   if(mode==0){ok(!v.awaitingCard(12500)&&!v.finishingPower(12500));continue;}
   ok(!v.awaitingCard(12000)&&v.finishingPower(12000));
   switch(mode){
    case 1:ok(!v.finishingPower(15499));break;
    case 2:h.playing=true;break;
    case 3:h.plug=2;break;
    case 4:h.allowed=false;break;
    case 5:gate.openInbound(false).closeInbound();break;
   }
   if(mode!=1)ok(!v.finishingPower(12100));
   h.playing=false;h.plug=0;h.allowed=true;
   ok(!v.finishingPower(14999)&&v.tick(14999)==null);
  }
  System.out.println("PASS: battery-only tail, real change once; no card extension, rearm, status or wake");
 }
 private static void quietCard(){
  for(int mode=0;mode<=12;mode++){
   CenterChannelCheck h=new CenterChannelCheck();
   h.phone=h.allowed=true;
   CenterChannel gate=new CenterChannel(h);
   CenterChannel.Exchange v=gate.exchange();
   if(mode==1)ok(v.listenForCard(0));else ok(v.welcomePhone(0));
   ok(v.idlePhoneSnapshot(7999)==null);
   switch(mode){
    case 0:
     ok(Arrays.equals(v.idlePhoneSnapshot(8000),new byte[]{5,1,-128,73,2,0,0,0,0,0,0}));
     h.plug=0;
     ok(v.idlePhoneSnapshot(8200)==null&&v.tick(11300)==null&&h.verified==0);
     ok(v.awaitingCard(11999)&&!v.awaitingCard(12000));continue;
    case 2:h.live=false;break;
    case 3:h.allowed=false;break;
    case 4:v.cancelVisit();break;
    case 5:gate.openInbound(false);break;
    case 6:ok(v.receive(CenterChannel.request(0,0),7000,0)!=null);break;
    case 7:ok(v.receive(CenterChannel.request(3,0),7000,0)!=null);break;
    case 8:h.playing=true;break;
    case 9:ok(v.visitRequest(0,7000,0)!=null);break;
    case 10:h.plug=-1;break;
    case 11:ok(v.idlePhoneSnapshot(9500)==null&&v.tailPower(9500)!=null);continue;
    case 12:
     ok(v.idlePhoneSnapshot(9499)!=null);
     h.plug=1;
     ok(v.receive(CenterChannel.request(0,0),9600,0)[4]==1&&h.verified==1);
     ok(!v.awaitingCard(12000));continue;
   }
   ok(v.idlePhoneSnapshot(8100)==null&&h.count==0);
  }
  System.out.println("PASS: idle profile snapshot once, no grant expansion, no renewal, no subscription");
 }
 static void locatePowerTail(){
  final long wall=1700000000000L;
  for(int mode=0;mode<16;mode++){
   CenterChannelCheck h=new CenterChannelCheck();
   h.phone=h.allowed=true;
   CenterChannel gate=new CenterChannel(h);
   CenterChannel.Exchange v=gate.exchange();
   LocateTone.Playback first=h.captured=new LocateTone.Playback();
   ok(v.welcomePhone(0));
   if(mode!=5)ok(v.receive(mode==6?new byte[]{2,0,-127}:CenterChannel.request(0,wall),500,wall)[4]==2);
   ok(CenterChannel.response(3,v.receive(CenterChannel.request(3,wall),700,wall))==101);
   if(mode!=7){
    ok(CenterChannel.response(1,v.receive(CenterChannel.request(1,wall),900,wall))==0);
    ok(Arrays.equals(v.tick(1100),new byte[]{6,1,4,100}));
   }
   if(mode!=4)h.plug=0;
   if(mode!=7)ok(v.tick(1550)==null);
   if(mode==8)v.cancelVisit();
   if(mode==9)gate.openInbound(false).closeInbound();
   long end=mode==2?5600:mode==10?9100:1800;
   if(mode!=7)ok(v.tick(end-1)==null);
   v.visitSeconds(end); // CenterDuplex checks expiry before the notice
   boolean remote=mode==0||mode==7;
   if(remote)ok(CenterChannel.response(2,v.receive(CenterChannel.request(2,wall+1),end,wall+1))==0);
   else{first.finish(LocateTone.End.BUTTON);h.playing=false;}
   ok(v.holdingLocate(end));
   ok(Arrays.equals(v.tick(end),remote?new byte[]{6,1,4,101}:new byte[]{6,1,4,1,47}));
   ok(v.visitSeconds(end+1)==0&&!v.holdingLocate(end+1));
   ok(v.receive(CenterChannel.request(3,wall),end+1,wall)==null);
   boolean eligible=mode<=3||mode>=11;
   if(v.finishingPower(end+1)!=eligible)throw new AssertionError("post-locate battery drain mode="+mode);
   if(mode==3)h.plug=1; // coalesce to most recent sample
   if(mode==11)h.plug=2;
   if(mode==12)h.allowed=false;
   if(mode==13)gate.openInbound(false).closeInbound();
   if(mode==14)v.cancelVisit();
   if(mode==15)h.live=false;
   if(end<3500)ok(v.tick(3499)==null);
   long at=Math.max(end+200,3500);
   byte[] packet=v.tick(at);
   if(mode<=3)ok(Arrays.equals(packet,new byte[]{5,1,-128,73,(byte)(mode==3?1:0),0,0,0,0,0,0}));
   else ok(packet==null);
   h.plug=4;
   ok(!v.finishingPower(at+1)&&v.tick(at+4000)==null);
  }
  System.out.println("PASS: post-locate power, STOP and local cause first, throttle, latest plug, no renewal or stale send");
 }
 private static void autoPhone(){
  locatePowerTail();
  lateBatteryOnly();
  quietCard();
  lateCardPower();
  CenterChannel.Welcome prepare=new CenterChannel.Welcome();
  ok(!prepare.ready(0,false,true,false)&&!prepare.ready(2000,true,false,false));
  ok(!prepare.ready(4000,true,true,false)&&!prepare.ready(4999,true,true,false));
  ok(!prepare.ready(5000,false,true,false)&&!prepare.ready(5100,true,true,false));
  ok(prepare.ready(6100,true,true,false)&&prepare.claim()&&!prepare.claim());
  ok(!prepare.ready(1000000,true,true,false));
  CenterChannel.Welcome incoming=new CenterChannel.Welcome();
  ok(!incoming.ready(0,true,true,false)&&!incoming.ready(1100,true,true,true));
  ok(!incoming.ready(12100,true,true,false)&&!incoming.claim());
  CenterChannel.Welcome restored=new CenterChannel.Welcome();
  ok(restored.claim()&&!restored.restarted(30000,60000));
  restored.declined(1,1000);
  ok(!restored.restarted(999,31000)&&!restored.restarted(1100,30999));
  ok(!restored.restarted(27000,31000)&&restored.restarted(27000,32000));
  ok(!restored.ready(32000,true,true,false)&&!restored.ready(33000,true,false,false));
  ok(!restored.ready(34000,true,true,false)&&restored.ready(35000,true,true,false)&&restored.claim());
  restored.declined(1,36000);
  ok(!restored.restarted(68000,73000));
  CenterChannel.Welcome other=new CenterChannel.Welcome();
  ok(other.claim());
  other.declined(2,0);
  ok(!other.restarted(30000,40000));
  other.declined(1,41000);
  ok(!other.ready(42000,true,true,true)&&!other.restarted(72000,78000));
  System.out.println("PASS: phone service restart after refusal, one recovery, inbound and grant checks");
  CenterChannel.Probe probe=new CenterChannel.Probe();
  probe.covered(100);
  ok(!probe.schedule(33000,true,true)&&!probe.schedule(200000,true,true));
  ok(!probe.schedule(200001,false,false)&&probe.schedule(200002,true,true));
  CenterChannelCheck host=new CenterChannelCheck();
  CenterChannel gate=new CenterChannel(host);
  host.phone=true;
  CenterChannel.Exchange slot=gate.exchange();
  ok(!slot.welcomePhone(0));
  host.allowed=true;
  ok(slot.welcomePhone(0)&&!slot.welcomePhone(1)&&slot.visitSeconds(1)==12);
  ok(slot.tick(1000)==null&&slot.tailPower(9499)==null);
  ok(Arrays.equals(slot.tailPower(9500),new byte[]{2,0,-128})&&slot.tailPower(9501)==null);
  ok(slot.receive(new byte[]{5,1,-128,63,2,0,0,0,0,0,0},10000,0)==null&&host.seen==63);
  ok(!slot.awaitingCard(12000)&&slot.visitRequest(1,12001,1)==null);
  slot=gate.exchange();
  ok(slot.welcomePhone(0)&&slot.visitRequest(99,1,1)==null);
  ok(Arrays.equals(slot.visitRequest(3,10,10),new byte[]{3,0,3}));
  ok(slot.receive(new byte[]{2,0,0},880,20)==null&&host.verified==0);
  ok(slot.receive(new byte[]{2,0,-128},881,20)[3]==73&&slot.visitSeconds(881)==4);
  ok(host.verified==1);
  ok(CenterChannel.response(3,slot.receive(new byte[]{3,0,3},3420,20))==101);
  ok(slot.visitSeconds(3420)==8&&slot.tailPower(10000)==null);
  ok(CenterChannel.response(3,slot.receive(new byte[]{3,0,3},10585,20))==101);
  ok(slot.visitSeconds(11419)==1&&slot.visitSeconds(11420)==0&&host.count==0&&host.verified==1);
  ok(slot.receive(new byte[]{3,0,3},11421,20)==null);
  System.out.println("PASS: phone card replay 881/3420/10585ms, repeated queries cannot renew automatic slot");
  slot=gate.exchange();
  ok(slot.welcomePhone(0));
  host.allowed=false;
  ok(slot.visitRequest(0,5,1)==null&&slot.receive(new byte[]{3,0,3},10,10)==null);
  System.out.println("PASS: automatic silent phone visit, inbound priority, single foreground tail read, consent and expiry");
 }
 private static void existingPhoneCard(){
  long wall=System.currentTimeMillis();
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=true;
  CenterChannel gate=new CenterChannel(host);
  byte[] sample={5,1,-128,67,1,0,0,0,0,0,0},status={3,0,3};
  for(int i=0;i<6;i++){
   host.allowed=i!=0;
   CenterChannel.Exchange child=gate.exchange();
   ok(!child.offerLocate(0));
   ok(Arrays.equals(child.tick(100),CenterChannel.request(0,wall)));
   child.receive(sample,300,wall);
   if(i==0){ok(!child.offerLocate(300)&&!child.awaitingCard(301));continue;}
   ok(child.offerLocate(300)&&!child.offerLocate(301)&&child.awaitingCard(1100));
   ok(child.tick(1100)[0]==5&&child.tick(61100)==null);
   if(i==1){
    ok(child.awaitingCard(90299)&&!child.awaitingCard(90300));
   }else if(i==2){
    host.allowed=false;
    ok(!child.awaitingCard(62000));
    host.allowed=true;
    ok(!child.awaitingCard(62001));
   }else if(i==3){
    CenterChannel.Exchange incoming=gate.openInbound(false);
    ok(!child.awaitingCard(62000));
    incoming.closeInbound();
   }else if(i==4){
    ok(CenterChannel.response(3,child.receive(status,62000,wall))==101);
    ok(!child.awaitingCard(62001)&&child.holdingLocate(62001)&&!child.holdingLocate(70000));
   }else{
    host.live=false;
    ok(!child.awaitingCard(62000)&&child.receive(status,62000,wall)==null);
   }
  }
  ok(host.count==0);
  host.live=true;
  CenterChannel.Exchange quiet=gate.exchange();
  host.allowed=false;
  ok(!quiet.listenForCard(10));
  host.allowed=true;
  ok(quiet.listenForCard(20)&&!quiet.listenForCard(30));
  ok(quiet.tick(25)==null&&quiet.tick(61000)==null&&quiet.awaitingCard(62000));
  ok(quiet.receive(new byte[]{2,0,-128},62020,wall)[3]==73);
  host.plug=1;
  ok(Arrays.equals(quiet.tick(67000),new byte[]{5,1,-128,73,1,0,0,0,0,0,0})&&quiet.awaitingCard(67100));
  ok(CenterChannel.response(3,quiet.receive(status,68000,wall))==101);
  ok(quiet.visitSeconds(68100)==22&&!quiet.holdingLocate(68100));
  ok(CenterChannel.response(1,quiet.receive(CenterChannel.request(1,wall),70000,wall))==0);
  ok(Arrays.equals(quiet.tick(70100),new byte[]{6,1,4,100}));
  ok(CenterChannel.response(2,quiet.receive(CenterChannel.request(2,wall+1),76000,wall))==0);
  ok(Arrays.equals(quiet.tick(76100),new byte[]{6,1,4,101})&&!host.playing);
  ok(quiet.tick(82000)==null&&!quiet.holdingLocate(82000));
  ok(quiet.visitSeconds(82000)==9&&quiet.visitSeconds(90019)==1&&quiet.visitSeconds(90020)==0);
  System.out.println("PASS: silent phone card until explicit power request, remote battery and locate only");
  System.out.println("PASS: one existing phone channel for card, no repeated probe, expiry, revocation, takeover, idle and disconnect");
 }
 static void visitPower(){
  long wall=1700000000000L;
  byte[] ask=CenterChannel.request(0,wall),status=CenterChannel.request(3,wall);
  for(boolean automatic:new boolean[]{true,false}){
   CenterChannelCheck host=new CenterChannelCheck();
   host.allowed=host.phone=true;
   CenterChannel gate=new CenterChannel(host);
   CenterChannel.Exchange lane=gate.exchange();
   ok(automatic?lane.welcomePhone(0):lane.listenForCard(0));
   host.plug=1;
   ok(lane.tick(200)==null&&lane.receive(ask,500,wall)[4]==1);
   host.plug=2;
   ok(lane.tick(3499)==null);
   host.plug=0;
   ok(Arrays.equals(lane.tick(3500),new byte[]{5,1,-128,73,0,0,0,0,0,0,0}));
   ok(lane.tick(3501)==null&&lane.visitSeconds(3501)==(automatic?1:87));
   host.plug=4;
   ok(lane.tick(automatic?4500:90000)==null);
   ok(!lane.awaitingCard(90000));
  }
  for(int i=0;i<10;i++){
   CenterChannelCheck h=new CenterChannelCheck();
   h.phone=h.allowed=true;
   CenterChannel gate=new CenterChannel(h);
   CenterChannel.Exchange lane=gate.exchange();
   ok(lane.welcomePhone(0));
   if(i==0){
    ok(lane.visitRequest(0,100,wall)!=null);
    ok(lane.receive(new byte[]{5,1,-128,61,2,0,0,0,0,0,0},200,wall)==null);
   }else if(i==1)ok(lane.receive(status,100,wall)!=null);
   else ok(lane.receive(i==2?new byte[]{2,0,-127}:ask,100,wall)!=null);
   h.plug=0;
   if(i==3)lane.cancelVisit();
   if(i==4)h.allowed=false;
   if(i==5)h.live=false;
   if(i==6)gate.openInbound(true);
   if(i==7)lane.closeInbound();
   if(i==8)h.playing=true;
   if(i==9){
    ok(CenterChannel.response(1,lane.receive(CenterChannel.request(1,wall),3000,wall))==0);
    ok(Arrays.equals(lane.tick(3100),new byte[]{6,1,4,100}));
   }
   ok(lane.tick(3210)==null);
  }
  System.out.println("PASS: phone power changes after explicit query only, coalesced and scoped to original card lifetime");
 }
 private static void repeatVisit(){
  CenterChannelCheck host=new CenterChannelCheck();
  host.phone=host.allowed=true;
  CenterChannel gate=new CenterChannel(host);
  CenterChannel.Exchange visit=gate.exchange();
  long wall=System.currentTimeMillis();
  byte[] status=CenterChannel.request(3,wall);
  ok(visit.listenForCard(0)&&visit.visitSeconds(0)==90);
  ok(CenterChannel.response(3,visit.receive(status,6000,wall))==101);
  ok(visit.visitSeconds(22000)==68&&visit.tick(22000)==null);
  for(int t:new int[]{23000,57000,89000}){
   byte[] start=CenterChannel.request(1,wall+t);
   ok(CenterChannel.response(1,visit.receive(start,t,wall+t))==0&&visit.visitPlaying());
   ok(visit.receive(start,t+1,wall+t+1)==null);
   ok(Arrays.equals(visit.tick(t+10),new byte[]{6,1,4,100}));
   if(t==89000){
    ok(visit.visitSeconds(90000)==0&&visit.holdingLocate(90000));
    ok(visit.receive(CenterChannel.request(1,wall+90000),90000,wall+90000)==null);
   }
   ok(CenterChannel.response(2,visit.receive(CenterChannel.request(2,wall+t+2000),t+2000,wall+t+2000))==0);
   ok(Arrays.equals(visit.tick(t+2010),new byte[]{6,1,4,101})&&!visit.visitPlaying());
   ok(visit.visitSeconds(t+2020)==Math.max(0,88-t/1000));
  }
  ok(!visit.holdingLocate(92000)&&!host.playing&&host.count==6);
  for(int mode=0;mode<3;mode++){
   CenterChannel.Exchange child=gate.exchange(),incoming=null;
   ok(child.listenForCard(0)&&child.receive(status,500,wall)!=null);
   if(mode==0)child.cancelVisit();
   else if(mode==1)host.allowed=false;
   else incoming=gate.openInbound(false);
   ok(child.visitSeconds(600)==0);
   host.allowed=true;
   if(incoming!=null)incoming.closeInbound();
   ok(child.receive(CenterChannel.request(1,wall+95000),1000,wall+95000)==null);
   ok(!child.holdingLocate(1000)&&!child.listenForCard(1100)&&host.count==6);
  }
  System.out.println("PASS: manual visit reuses fixed 90s, replay ignored, late STOP only, cancel, revoke and takeover");
 }
 private static void phoneCard(){
  CenterChannelCheck h=new CenterChannelCheck();
  h.phone=true;
  CenterChannel gate=new CenterChannel(h);
  CenterChannel.Exchange lane=gate.openInbound(false);
  long wall=System.currentTimeMillis();
  byte[] probe={3,0,3},idle={6,1,3,101},running={6,1,3,100};
  byte[] header={3,0,1};
  byte[] start=concat(header,("Phone//"+wall).getBytes(java.nio.charset.StandardCharsets.UTF_8));
  byte[] stop=concat(new byte[]{3,0,2},("userName/deviceName/"+(wall+1)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
  ok(CenterChannel.response(3,lane.receive(probe,50,wall))==303&&!lane.holdingLocate(55));
  ok(CenterChannel.response(1,lane.receive(concat(header,("Test//"+(wall-1)).getBytes()),60,wall))==303);
  ok(!lane.holdingLocate(100)&&h.count==0);
  h.allowed=true;
  byte[] battery=CenterChannel.request(0,wall);
  ok(lane.tick(100)==null&&lane.receive(battery,102,wall)[3]==73);
  ok(Arrays.equals(lane.receive(probe,150,wall),idle)&&!lane.yieldPhone(3100,true));
  for(String label:new String[]{"Phone/","//","Phone///","a/b/c/","a\n//"})
   ok(lane.receive(concat(header,(label+wall).getBytes()),3200,wall)==null);
  ok(lane.receive(concat(header,new byte[]{(byte)0xff,47,47},Long.toString(wall).getBytes()),3210,wall)==null);
  ok(lane.receive(start,3220,wall+30001)==null&&h.count==0);
  ok(Arrays.equals(lane.receive(start,4000,wall),new byte[]{6,1,1,0})&&h.playing);
  ok(Arrays.equals(lane.tick(4010),new byte[]{6,1,4,100})&&lane.tick(4020)==null);
  ok(!lane.yieldPhone(14500,true)&&lane.receive(start,15000,wall)==null&&h.count==1);
  ok(Arrays.equals(lane.receive(probe,15020,wall),running));
  ok(Arrays.equals(lane.receive(stop,15050,wall),new byte[]{6,1,2,0}));
  ok(Arrays.equals(lane.tick(15060),new byte[]{6,1,4,101})&&!h.playing);
  ok(!lane.yieldPhone(17100,false)&&lane.yieldPhone(17100,true));
  for(int end=0;end<3;end++){
   h.captured=new LocateTone.Playback();
   lane=gate.openInbound(false);
   lane.tick(0);
   ok(CenterChannel.response(1,lane.receive(CenterChannel.request(1,wall+10+end),5,wall))==0);
   ok(lane.tick(10)[3]==100);
   h.captured.finish(end==1?LocateTone.End.TIMEOUT:LocateTone.End.NOTIFICATION);
   h.playing=false;
   if(end==2)h.allowed=false;
   byte[] notice=lane.tick(end==1?20010:300);
   ok(end==2?notice==null:Arrays.equals(notice,new byte[]{6,1,4,1,(byte)(end==1?46:47)}));
   ok(!lane.holdingLocate(21000)&&lane.tick(21001)==null);
   lane.closeInbound();
  }
  h.allowed=true;h.phone=false;
  ok(new CenterChannel(h).answer(start,wall)==null);
  System.out.println("PASS: OS4 PadCard power/status, empty second label, start/notify/stop, local exit, timeout, grant and SKU scope");
 }
 private static void continuousPower(){
  long wall=System.currentTimeMillis();
  CenterChannelCheck host=new CenterChannelCheck();
  CenterChannel gate=new CenterChannel(host);
  byte[] ask=CenterChannel.request(0,wall),ac={5,1,-128,80,1,0,0,0,0,0,0};
  byte[] off=ac.clone();off[4]=0;
  CenterChannel.Exchange phone=gate.openInbound(false);
  phone.receive(ac,0,wall);
  ok(host.readings==0&&Arrays.equals(phone.tick(1),ask));
  phone.receive(ac,13000,wall); // first response too late
  ok(host.readings==0&&Arrays.equals(phone.tick(60001),ask));
  phone.receive(ac,60002,wall);
  phone.receive(ac,68000,wall);
  ok(host.readings==1&&host.lastPlug==1);
  phone.receive(off,95000,wall);
  ok(host.readings==2&&host.seen==80&&host.lastPlug==0);
  phone.receive(off,97000,wall);
  phone.receive(ac,185001,wall);
  ok(host.readings==2&&Arrays.equals(phone.tick(185002),ask));
  phone.receive(off,185003,wall);
  ok(host.readings==3);
  phone.closeInbound();
  phone.receive(ac,185004,wall);
  ok(host.readings==3&&phone.tick(245003)==null);

  host.handset=false;
  CenterChannel.Exchange unguarded=gate.openInbound(false),pc=gate.openInbound(true),other=gate.openInbound(true);
  ok(pc.tick(1)==null&&pc.receive(ask,10,wall)[4]==2);
  ok(unguarded.receive(ask,10,wall)[4]==2);
  host.plug=4;
  ok(unguarded.tick(3100)==null&&other.tick(3100)==null&&pc.tick(3009)==null);
  ok(pc.tick(3010)[4]==4&&pc.tick(6100)==null);
  ok(other.receive(ask,6300,wall)[4]==4);
  host.plug=0;
  ok(pc.tick(9500)==null&&other.tick(9500)[4]==0);
  other.receive(CenterChannel.request(3,wall),9600,wall);
  host.plug=1;
  ok(other.tick(13000)==null&&other.receive(ask,13001,wall)[4]==1);
  host.plug=8;host.live=false;
  ok(other.tick(16500)==null);
  other.closeInbound();host.live=true;
  ok(other.tick(17000)==null&&pc.tick(17000)==null);
  for(int p=-1;p<=16;p++)for(int n=-1;n<=101;n++){
   boolean valid=p>=0&&p<=15&&n>=0&&n<=100;
   ok(CenterChannel.packPower(n,p)==(valid?((n<<8)|p):-1));
  }
  System.out.println("PASS: live power between polls, cable type, expiry, guarded PC lane isolation, close and revoke");
 }
 private static byte[] reply(ArrayDeque<byte[]> out,LyraAccountAuth c)throws Exception{
  byte[] p=receivedPayload(out.remove(),c);
  ok(p[2]==1&&p.length>=28&&p[20]==(byte)0x82);
  return Arrays.copyOfRange(p,28,p.length);
 }
 private static void concurrent(LyraAccountAuth parent,KeyPair pc,KeyPair pad)throws Exception{
  CenterChannelCheck h=new CenterChannelCheck();
  h.handset=false;h.allowed=true;
  CenterChannel gate=new CenterChannel(h);
  InetAddress loop=InetAddress.getLoopbackAddress();
  ArrayDeque<byte[]> out=new ArrayDeque<>();
  InboundShare[] slots=new InboundShare[InboundShare.PROFILE_COUNT];
  LyraAccountAuth[] peers=new LyraAccountAuth[slots.length];
  for(int i=0;i<slots.length;i++){
   slots[i]=new InboundShare(null,parent,4,loop,loop,"test","local.test",out::add).centerOnly(i);
   peers[i]=new LyraAccountAuth(InboxCheck.id(pc,pad));
  }
  try{
   long now=System.currentTimeMillis();
   for(int i=0;i<slots.length;i++){
    int child=9300+i,id=129+i;
    LyraAccountAuth c=peers[i];
    byte[] hello=logicalRequest(CenterChannel.SERVICE,16,c.accountFeature(),child);
    ok(InboundShare.routeCenter(hello,slots,gate));
    ok(logicalMessage(out.remove()).localNetId==id);
    ok(InboundShare.routeCenter(hello,slots,gate)&&out.isEmpty());
    ok(InboundShare.routeCenter(authFrame(c.start(),id,child),slots,gate));
    c.accept(logicalMessage(out.remove()).authData);
    ok(InboundShare.routeCenter(authFrame(c.nextHandshake(),id,child),slots,gate));
    c.accept(logicalMessage(out.remove()).authData);
    ok(c.ready());
    ok(InboundShare.routeCenter(encryptedRequest(c,id,new byte[0],CenterChannel.SERVICE,child),slots,gate));
    ok(logicalMessage(out.remove(),c).type==2);
    ok(InboundShare.routeCenter(responseAck(c,id,child),slots,gate));
    ok(InboundShare.routeCenter(userPayload(c,id,proxyRequest(child)),slots,gate));
    ok(receivedPayload(out.remove(),c)[2]==6);
    int method=i;
    byte[] event=CenterChannel.request(method,now+i);
    ok(InboundShare.routeCenter(userPayload(c,id,proxyData(1,event)),slots,gate));
    ok(CenterChannel.response(method,reply(out,c))==(i==0?73:i==3?101:0));
    ok(h.playing==(i==1));
   }
   ok(InboundShare.routeCenter(logicalRequest(CenterChannel.SERVICE,16,peers[0].accountFeature(),9812),slots,gate));
   ok(out.isEmpty()&&!InboundShare.routeCenter(logicalRequest(LanInboxCheck.SERVICE,16,peers[0].accountFeature(),9813),slots,gate));
   ok(InboundShare.routeCenter(userPayload(peers[0],129,proxyData(1,CenterChannel.request(1,now+1))),slots,gate));
   ok(out.isEmpty()&&h.count==2&&!h.playing);
   ok(InboundShare.routeCenter(userPayload(peers[0],129,proxyData(1,CenterChannel.request(0,now))),slots,gate));
   ok(CenterChannel.response(0,reply(out,peers[0]))==73);
   h.live=false;
   for(InboundShare slot:slots)slot.poll(gate);
   ok(!gate.hasInbound()&&parent.ready());
   System.out.println("PASS: parallel PC status, locate start, stop, replay denial, cap and original power channel");
  }finally{for(InboundShare slot:slots)slot.close();for(LyraAccountAuth c:peers)c.clear();}
 }
 static void run(LyraAccountAuth parent,KeyPair pc,KeyPair pad)throws Exception{
  commandPowerTail();
  sharedReads();
  explicitReaders();
  visitPower();
  phoneFairness();
  inboundCardBudget();
  playbackCause();
  existingPhoneCard();
  autoPhone();
  repeatVisit();
  phoneCard();
  profileRetirement();
  overlappingPower();
  continuousPower();
  CenterChannelCheck desktop=new CenterChannelCheck();
  CenterChannel model=new CenterChannel(desktop);
  byte[] go=concat(new byte[]{3,0,1},"Test/Notebook".getBytes(java.nio.charset.StandardCharsets.UTF_8));
  byte[] halt={3,0,2};
  long wall=System.currentTimeMillis();
  ok(model.openInbound(true).receive(go,0,wall)==null);
  desktop.handset=false;
  ok(model.openInbound(false).receive(go,0,wall)==null&&model.answer(halt,wall)==null);
  CenterChannel.Exchange win=model.openInbound(true),win2=model.openInbound(true);
  ok(CenterChannel.response(1,win.receive(go,0,wall))==303&&desktop.count==0);
  desktop.allowed=true;
  for(byte[] bad:new byte[][]{{3,0,1},{3,0,1,47},{3,0,1,1,47,2},{3,0,1,65,47,47,66},
          {3,0,1,47,(byte)255},{3,0,2,1},CenterChannel.request(1,wall-60000)})
   ok(win.receive(bad,1,wall)==null);
  ok(CenterChannel.response(1,win.receive(go,2,wall))==0&&desktop.playing);
  ok(CenterChannel.response(1,win2.receive(go,5,wall))==0&&desktop.count==1);
  ok(CenterChannel.response(2,win2.receive(halt,6,wall))==0&&!desktop.playing);
  ok(CenterChannel.response(1,win.receive(go,8,wall))==303&&desktop.count==2);
  ok(CenterChannel.response(1,win.receive(go,30002,wall))==0);
  desktop.live=false;
  ok(win.receive(go,60002,wall)==null&&desktop.count==3);
  try(SdkFileLane a=new SdkFileLane();SdkFileLane b=new SdkFileLane()){
   b.guardProfile();
   ok(a.port(b.acceptRequest(a.request(912),912,4132))==4132);
   a.confirm(b.acceptAssociation(a.associate()));
   byte[] packet=a.encode(go);
   ok(Arrays.equals(b.decode(packet),go));
   try{b.decode(packet);throw new AssertionError("repeated GCM packet");}
   catch(java.io.IOException expected){}
  }
  System.out.println("PASS: compact PC locate, permission, cooldown, GCM replay, strict handset and malformed rejection");
  concurrent(parent,pc,pad);
  CenterChannelCheck h=new CenterChannelCheck();
  for(int flags=0;flags<128;flags++){
   boolean grant=(flags&1)!=0,alarm=(flags&2)!=0,idle=(flags&4)!=0,quietOff=(flags&8)!=0;
   boolean normal=(flags&16)!=0,vibrate=(flags&32)!=0,sound=(flags&64)!=0;
   boolean expected=grant&&idle&&quietOff&&sound&&(normal||vibrate&&alarm);
   ok(LocateTone.audible(grant,alarm,idle,quietOff,normal,vibrate,sound,19999)==expected);
   ok(!LocateTone.audible(grant,alarm,idle,quietOff,normal,vibrate,sound,20000));
  }
  ok(LocateTone.cooldownSeconds(-1,0)==0);
  long first=12345678900L;
  ok(LocateTone.cooldownSeconds(first,first-1)==30);
  ok(LocateTone.cooldownSeconds(first,first+1950)==29);
  ok(LocateTone.cooldownSeconds(first,first+20000)==10);
  ok(LocateTone.cooldownSeconds(first,first+29999)==1);
  ok(LocateTone.cooldownSeconds(first,first+30000)==0);
  for(int i=0;i<10;i++){
   long time=first+19211+10*i;
   ok(LocateTone.rejectEarly(CenterChannel.START,false,first,time));
   ok(!LocateTone.rejectEarly(CenterChannel.STOP,false,first,time));
   ok(!LocateTone.rejectEarly(CenterChannel.STATUS,false,first,time));
   ok(!LocateTone.rejectEarly(CenterChannel.START,true,first,time));
  }
  ok(!LocateTone.rejectEarly(CenterChannel.START,false,first,first+30000));
  System.out.println("PASS: reconnect burst during cooldown, original deadline, live owner, STOP and STATUS preserved");
  short[] wave=LocateTone.samples();
  ok(wave.length==LocateTone.RATE*2&&wave[0]==0&&wave[wave.length-1]==0);
  int peak=0;
  for(short sample:wave)peak=Math.max(peak,Math.abs(sample));
  ok(peak>20000&&peak<25000&&LocateTone.gain(0)<LocateTone.gain(500)&&
     LocateTone.gain(18000)<=.72f&&LocateTone.gain(20000)==0);
  System.out.println("PASS: locate alarm opt-in, mute and DND, calls, 20s cut-off, PCM loop and gradual gain");
  CenterChannel server=new CenterChannel(h);
  String service=CenterChannel.SERVICE;
  ok(InboundShare.supports(server,service)&&!InboundShare.supports(server,SynergyProtocol.SERVICE)&&
     !InboundShare.supports(server,LanInboxCheck.SERVICE));
  ok(LyraNetworking.centerService(false).length==0&&Arrays.equals(LyraNetworking.centerService(true),
     bytes(14,concat(text(1,"shared_channel"),text(2,"com.milink.service"),bytes(3,new byte[]{1}),number(4,1)))));
  long now=System.currentTimeMillis();
  byte[] ask=new byte[]{2,0,(byte)128},power={5,1,(byte)128,73,2,0,0,0,0,0,0};
  CenterChannel.Exchange early=server.exchange();
  h.live=false;
  ok(early.tick(0)==null);
  h.live=true;
  ok(Arrays.equals(early.tick(10),ask));
  ok(early.tick(11)==null&&early.tick(300)==null);
  ok(early.receive(power,350,now)==null&&h.seen==73&&Arrays.equals(early.tick(400),power));
  ok(early.tick(4000)==null);
  h.seen=-1;
  System.out.println("PASS: query before snapshot on granted phone, no unsolicited first frame, no duplicate");
  CenterChannel.Exchange exchange=server.exchange();
  ok(Arrays.equals(exchange.tick(0),ask)&&exchange.tick(1000)==null);
  byte[] peerPower=power.clone();peerPower[3]=78;
  ok(exchange.receive(peerPower,1100,now)==null&&h.seen==78);
  ok(Arrays.equals(exchange.tick(1200),power)&&exchange.tick(5500)==null);
  h.plug=0;
  byte[] changed=exchange.tick(6000);
  ok(changed!=null&&changed[4]==0&&changed[3]==73);
  h.plug=2;
  ok(exchange.tick(7010)==null&&Arrays.equals(exchange.tick(9010),power));
  ok(Arrays.equals(exchange.receive(ask,9400,now),power));
  h.live=false;
  ok(exchange.tick(60000)==null&&exchange.receive(ask,60000,now)==null);
  h.live=true;h.seen=-1;
  System.out.println("PASS: duplex power request, verified response, local push, cable changes, duplicate suppression, revocation");
  ok(Arrays.equals(ask,CenterChannel.request(0,now))&&Arrays.equals(server.answer(ask,now),power));
  ok(CenterChannel.response(0,power)==73&&CenterChannel.response(0,Arrays.copyOf(power,10))==-1);
  byte[] malformed=power.clone();malformed[3]=101;
  ok(CenterChannel.response(0,malformed)==-1);
  CenterChannel.Exchange next=server.exchange();
  ok(next.receive(power,1000,now)==null&&h.seen==-1);
  ok(Arrays.equals(next.tick(1001),ask)&&next.tick(1501)==null);
  ok(server.answer(new byte[]{2,0,1},now)==null&&server.answer(new byte[]{3,0,1},now)==null);
  ok(CenterChannel.response(1,server.answer(CenterChannel.request(1,now-2),now))==303&&h.count==0);
  h.allowed=true;
  ok(server.answer(CenterChannel.request(1,now-90000),now)==null);
  ok(server.answer(CenterChannel.request(1,now+90000),now)==null);
  ok(server.answer(new byte[513],now)==null&&h.count==0);
  InetAddress loop=InetAddress.getLoopbackAddress();
  ArrayDeque<byte[]> out=new ArrayDeque<>();
  ok(InboundShare.profileTransport(128,null)&&InboundShare.profileTransport(384,new byte[0]));
  ok(!InboundShare.profileTransport(128,new byte[]{1})&&!InboundShare.profileTransport(32,null));
  ok(!InboundShare.profileTransport(0,0L)&&!InboundShare.profileTransport(-1,new byte[0]));
  int full=8767,slot=129;
  LyraAccountAuth c=new LyraAccountAuth(InboxCheck.id(pc,pad));
  try(InboundShare inbound=new InboundShare(null,parent,1,loop,loop,"test","local.test",out::add).centerOnly()){
   byte[] hello=logicalRequest(service,16,c.accountFeature(),full);
   ok(InboundShare.centerFrame(hello));
   ok(!InboundShare.centerFrame(logicalRequest(LanInboxCheck.SERVICE,16,c.accountFeature(),full)));
   inbound.handle(hello,server);ok(logicalMessage(out.remove()).type==5);
   byte[] auth=authFrame(c.start(),slot,full);ok(InboundShare.centerFrame(auth));
   inbound.handle(auth,server);c.accept(logicalMessage(out.remove()).authData);
   inbound.handle(authFrame(c.nextHandshake(),slot,full),server);c.accept(logicalMessage(out.remove()).authData);
   ok(c.ready());
   inbound.handle(encryptedRequest(c,slot,new byte[0],service,full),server);
   ok(logicalMessage(out.remove(),c).type==2);
   inbound.handle(responseAck(c,slot,full),server);
   inbound.handle(userPayload(c,slot,proxyRequest(full)),server);
   ok(receivedPayload(out.remove(),c)[2]==6);
   inbound.poll(server);
   ok(Arrays.equals(reply(out,c),ask));
   inbound.handle(userPayload(c,slot,proxyData(1,power)),server);
   ok(h.seen==73&&out.isEmpty());
   inbound.handle(userPayload(c,slot,proxyData(1,ask)),server);
   ok(Arrays.equals(reply(out,c),power));
   ok(server.hasInbound());
   java.util.concurrent.CompletableFuture<byte[]> manual=server.submit(CenterChannel.STATUS);
   try{server.submit(CenterChannel.START);throw new AssertionError("overlapping command");}
   catch(IllegalStateException expected){}
   inbound.poll(server);
   ok(Arrays.equals(reply(out,c),new byte[]{3,0,3}));
   inbound.poll(server);
   ok(out.isEmpty()&&!manual.isDone());
   inbound.handle(userPayload(c,slot,proxyData(1,ask)),server);
   ok(!manual.isDone()&&Arrays.equals(reply(out,c),power));
   inbound.handle(userPayload(c,slot,proxyData(1,new byte[]{6,1,3,101})),server);
   ok(manual.isDone()&&CenterChannel.response(3,manual.join())==101);
   java.util.concurrent.CompletableFuture<byte[]> cancel=server.submit(CenterChannel.START);
   cancel.cancel(false);
   inbound.poll(server);
   ok(out.isEmpty());
   java.util.concurrent.CompletableFuture<byte[]> refresh=server.submit(CenterChannel.POWER);
   inbound.poll(server);
   ok(Arrays.equals(reply(out,c),ask));
   inbound.handle(userPayload(c,slot,proxyData(1,power)),server);
   ok(refresh.isDone()&&Arrays.equals(refresh.join(),power));
   long t=System.nanoTime();
   h.plug=0;
   inbound.poll(server,t+3500000000L);
   byte[] unplugged=power.clone();unplugged[4]=0;
   ok(Arrays.equals(reply(out,c),unplugged));
   inbound.poll(server,t+7000000000L);
   ok(out.isEmpty());
   System.out.println("PASS: inbound profile update after unplug, no duplicate, independent session");
   byte[] ring=concat(new byte[]{3,0,1},("Test/Phone/"+now).getBytes(java.nio.charset.StandardCharsets.UTF_8));
   byte[] start=userPayload(c,slot,proxyData(1,ring));
   ok(InboundShare.centerFrame(start));
   inbound.handle(start,server);
   ok(Arrays.equals(reply(out,c),new byte[]{6,1,1,0})&&h.count==1&&h.playing);
   inbound.handle(userPayload(c,slot,proxyData(1,ring)),server);
   ok(out.isEmpty()&&h.count==1);
   inbound.handle(userPayload(c,slot,proxyData(1,new byte[]{3,0,3})),server);
   ok(CenterChannel.response(3,reply(out,c))==100);
   inbound.handle(userPayload(c,slot,proxyData(1,CenterChannel.request(2,now+1))),server);
   ok(CenterChannel.response(2,reply(out,c))==0&&!h.playing&&h.count==2);
   java.util.concurrent.CompletableFuture<byte[]> lost=server.submit(CenterChannel.START);
   h.live=false;
   inbound.poll(server);
   ok(lost.isCompletedExceptionally()&&!server.hasInbound()&&server.submit(0)==null);
   System.out.println("PASS: inbound status and refresh, simultaneous remote request, cancel, busy and revoked without replay");
   inbound.handle(userPayload(c,slot,proxyData(1,ask)),server);
   ok(out.isEmpty()&&server.answer(ring,now)==null&&parent.ready());
  }finally{c.clear();}
  System.out.println("PASS: authenticated shared_channel, battery query and reply, ring start/status/stop, opt-out, expiry, replay and revoked session");
 }
}
