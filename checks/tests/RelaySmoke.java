// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.Arrays;
import static local.tabletshare.lyra.LyraProtocol.*;
public final class RelaySmoke {
 private static final String APP="org.example.app";
 private static final String URL="https://example.org/test";
 private static final byte[] APP_MSG=concat(text(4,APP),number(6,1),number(11,1));
 private static byte[] link(String url,long id){return concat(text(2,url),number(5,id),text(6,APP));}
 private static void check(boolean value){if(!value)throw new AssertionError();}
 private static DesktopScreen.Update screen(int id,String pkg,int port){
  return DesktopScreen.Update.read(fields(concat(number(1,107),number(2,id),number(3,0),
    number(5,port),number(6,1080),number(7,2340),text(11,pkg))));
 }
 private static byte[] prepare(long id,int mode){
  return concat(number(1,id),number(2,16),number(4,mode));
 }
 private static void phone()throws Exception{
  MirrorRelay tablet=new MirrorRelay();
  check(!tablet.accept(18,prepare(1,1),1));
  tablet.accept(22,APP_MSG,1);
  check(tablet.application(2)==null);
  byte[] announced=concat(text(1,"示例应用"),bytes(2,new byte[128]),text(4,APP),number(10,1));
  byte[] initial=concat(LyraDesktopProtocol.frame(22,announced),LyraDesktopProtocol.frame(18,prepare(42,1)));
  for(int split=0;split<=initial.length;split++){
   MirrorRelay phone=new MirrorRelay(true);
   LyraDesktopProtocol.Decoder decoder=new LyraDesktopProtocol.Decoder();
   LyraDesktopProtocol.Receiver r=(type,b)->check(phone.accept(type,b,42));
   decoder.accept(Arrays.copyOf(initial,split),r);
   decoder.accept(Arrays.copyOfRange(initial,split,initial.length),r);
   MirrorRelay.App card=phone.application(43);
   check(card.reason==1&&APP.equals(card.source)&&"示例应用".equals(card.label));
   check(!phone.accept(18,prepare(42,1),44)&&phone.application(44)==card);
   MirrorRelay.Launch launch=phone.take(card,45);
   check(Arrays.equals(launch.first,new byte[]{18,6,0,0,0,8,42,16,17,32,1}));
   check(Arrays.equals(launch.second,new byte[]{12,4,0,0,0,24,4,56,6}));
   check(phone.take(card,46)==null&&phone.application(46)==null);
   check(launch.assign(screen(0,"",8000))==null&&launch.assign(screen(2,"org.other.app",8000))==null);
   check(launch.assign(screen(2,APP,80))==null);
   DesktopScreen s=launch.assign(screen(2,APP+"/.Activity",8000));
   check(s!=null&&s.session==107&&s.id==2);
   check(Arrays.equals(s.key(4,0,true),LyraDesktopProtocol.keyboard(107,2,4,0,true)));
   check(Arrays.equals(s.closeFrame(),LyraDesktopProtocol.destroyDesktop(107,2)));
  }
  MirrorRelay phone=new MirrorRelay(true);
  check(phone.accept(22,announced,1));
  MirrorRelay.App first=phone.application(1);
  phone.accept(22,concat(text(4,"org.example.other"),number(12,1)),2);
  check(phone.application(2)==first);
  phone.accept(22,concat(text(4,APP),number(7,1)),3);
  check(phone.take(first,4)==null);
  phone.accept(22,APP_MSG,10);
  check(phone.take(phone.application(10),60010)==null);
  phone.accept(22,APP_MSG,11);
  MirrorRelay.App previous=phone.application(11);
  phone.accept(22,concat(announced,number(5,2)),12);
  check(phone.take(previous,13)==null);
  MirrorRelay.App office=phone.application(13);
  phone.accept(23,concat(text(2,"https://example.org/unused"),text(3,"private"),number(8,4),text(9,APP)),14);
  check(office==phone.application(14)&&office.kind==2&&phone.peek(14)==null);
  MirrorRelay.Launch remote=phone.take(office,14);
  check(remote.second==null&&Arrays.equals(remote.first,LyraDesktopProtocol.frame(62,concat(number(1,0),text(4,APP)))));
  check(remote.assign(screen(0,"",6000))==null&&remote.assign(screen(1,APP,6500))!=null);
  phone.accept(22,APP_MSG,30);
  phone.accept(30,concat(text(3,"intent://bad"),number(4,6),text(5,APP)),31);
  check(phone.peek(31)==null&&phone.application(31)!=null);
  phone.accept(32,concat(link(URL,7),text(3,"cookie-not-for-transfer")),32);
  check(URL.equals(phone.consume(phone.peek(32),32)));
  phone.accept(22,concat(text(4,"com.miui.home"),number(6,1)),33);
  check(phone.peek(33)==null&&phone.application(33)==null);
  for(byte[] bad:new byte[][]{prepare(0,1),prepare(9,3),concat(prepare(9,1),number(4,2)),new byte[]{8,-128},new byte[140]})
    check(!phone.accept(18,bad,36)&&phone.application(36)==null);
  check(phone.accept(18,prepare(12,1),40));
  MirrorRelay.Launch attach=phone.take(phone.application(40),41);
  check(attach.assign(screen(0,APP,8000))==null&&attach.assign(screen(3,"",8000))==null);
  check(attach.assign(screen(3,APP,8000))!=null);
  check(phone.accept(18,prepare(99,1),41));
  MirrorRelay.App anonymous=phone.application(41);
  phone.accept(22,announced,42);
  check(phone.take(anonymous,42)==null);
  MirrorRelay.App labelled=phone.application(42);
  check(labelled.reason==1&&APP.equals(labelled.source));
  MirrorRelay.Launch ordered=phone.take(labelled,43);
  check(ordered.second!=null&&ordered.assign(screen(0,APP,8000))==null);
  check(phone.accept(18,prepare(13,2),42));
  MirrorRelay.App desktop=phone.application(42);
  check(desktop.reason==2&&desktop.source==null);
  MirrorRelay.Launch display=phone.take(desktop,43);
  check(display.assign(screen(1,APP,8000))==null&&display.assign(screen(0,"",8000))!=null);
  check(Arrays.equals(display.second,new byte[]{12,2,0,0,0,24,4}));
  System.out.println("PASS: phone relay app and Send App splits, selected-only 16/17, CAST 62, window identity, withdrawal, expiry, remote Office, browser, no arbitrary intents");
 }
 private static void preset(){
  MirrorRelay parked=new MirrorRelay(true);
  parked.accept(22,APP_MSG,1);
  MirrorRelay.App prior=parked.application(1);
  parked.accept(32,link(URL,33),2);
  check(!parked.selectShortcut("com.miui.home",3)&&parked.peek(3)!=null);
  check(parked.selectShortcut("org.example.calendar",4)&&parked.peek(5)==null);
  check(parked.take(prior,5)==null&&!parked.accept(18,prepare(88,2),6));
  check(!parked.selectShortcut(APP,7)&&!new MirrorRelay().selectShortcut(APP,7));
  MirrorRelay.Launch chosen=parked.take(parked.application(8),9);
  check(chosen.second==null&&Arrays.equals(chosen.first,
    LyraDesktopProtocol.frame(62,concat(number(1,0),text(4,"org.example.calendar")))));
  System.out.println("PASS: foreground shortcut takes over parked phone, stale web removed, no full desktop or target swap");
  for(String bad:new String[]{null,"","org.test/.Main","intent://bad","com.miui.home","local.tabletshare.desktop","a".repeat(260)+".x"}){
   try{MirrorRelay.preset(bad);throw new AssertionError();}catch(IllegalArgumentException expected){}
  }
  check(!new MirrorRelay().beginPreset(0)&&!new MirrorRelay(true).beginPreset(0));
  MirrorRelay m=MirrorRelay.preset(APP);
  check(m.isPreset()&&m.application(1)==null&&!m.beginPreset(-1));
  check(m.beginPreset(2)&&!m.beginPreset(3));
  MirrorRelay.App tile=m.application(3);
  check(tile.reason==0&&tile.source.equals(APP));
  // Phone messages queued before the surface opened cannot replace a local tile.
  check(!m.accept(18,prepare(47,2),4)&&!m.accept(18,prepare(48,1),4));
  check(!m.accept(22,concat(text(4,"org.example.other"),number(6,1)),5));
  check(!m.accept(32,link(URL,49),6)&&m.peek(7)==null&&m.application(7)==tile);
  MirrorRelay other=MirrorRelay.preset(APP);
  check(other.beginPreset(1)&&m.take(other.application(1),8)==null);
  MirrorRelay.Launch l=m.take(tile,9);
  check(l!=null&&l.second==null&&Arrays.equals(l.first,LyraDesktopProtocol.frame(62,concat(number(1,0),text(4,APP)))));
  check(l.assign(screen(0,APP,4000))==null&&l.assign(screen(1,"org.example.app2",4001))==null);
  check(l.assign(screen(1,"",4001))==null&&l.assign(screen(1,APP+"/.Main",4001)).id==1);
  check(m.take(tile,10)==null&&!m.beginPreset(10));
  check(other.take(other.application(5),60001)==null);
  System.out.println("PASS: single-app preset, one request, no desktop substitution, incoming offer isolation, expiry");
 }
 private static void savedPhone(){
  String id="1234ABCD",pin=id+"A".repeat(56),other=id+"B".repeat(56),saved="1:"+pin;
  PcSendRoute phone=PcSendRoute.forHandheld(1,id,pin);
  check(TabletDisplayLease.matchesSavedPhone(saved,saved,pin,phone,59999));
  check(!TabletDisplayLease.matchesSavedPhone(saved,saved,pin,phone,60000));
  check(!TabletDisplayLease.matchesSavedPhone(saved,saved,pin,phone,-1));
  check(!TabletDisplayLease.matchesSavedPhone(saved,null,pin,phone,1));
  check(!TabletDisplayLease.matchesSavedPhone(saved,"1:"+other,pin,phone,1));
  check(!TabletDisplayLease.matchesSavedPhone(saved,saved,other,PcSendRoute.forHandheld(1,id,other),1));
  check(!TabletDisplayLease.matchesSavedPhone(saved,saved,pin,PcSendRoute.forHandheld(2,id,pin),1));
  phone.revoke();
  check(!TabletDisplayLease.matchesSavedPhone(saved,saved,pin,phone,1));
  System.out.println("PASS: saved phone foreground wait identity, same prefix, wrong type, pause, expiry and revocation");
 }
 private static void refresh(){
  MirrorRelay phone=new MirrorRelay(true);
  byte[] info=concat(text(1,"Browser"),text(4,APP),number(5,1),number(10,1));
  phone.accept(22,info,0);
  MirrorRelay.App first=phone.application(0);
  phone.accept(32,link(URL,1),1);
  MirrorRelay.Offer link=phone.peek(1);
  check(first!=null&&link!=null);
  phone.accept(22,info,7);
  check(phone.application(8)==first&&phone.peek(8)==link);
  check(!phone.accept(32,concat(text(2,URL),number(5,2),text(6,"org.example.previous")),10));
  check(!phone.accept(32,link(URL,1),12));
  check(phone.application(12)==first&&phone.peek(12)==link);
  phone.accept(22,concat(text(1,"New title"),text(4,APP),number(5,1),number(10,1)),13);
  check(phone.take(first,14)==null&&phone.peek(14)==link);
  check(phone.peek(60000)==link&&phone.peek(60001)==null);
  check(!phone.accept(32,link(URL,1),60002)&&phone.peek(60002)==null);
  phone.accept(22,info,70000);
  phone.accept(32,link(URL,3),70001);
  phone.accept(22,concat(text(1,"Other"),text(4,"org.example.other")),70002);
  check(phone.peek(70002)==null&&"org.example.other".equals(phone.application(70002).source));
  phone.accept(22,concat(text(4,APP),bytes(2,new byte[]{1})),70003);
  check(APP.equals(phone.application(70003).source));
  phone.accept(22,concat(text(1,"Browser"),text(4,APP),number(10,0)),70004);
  check(phone.application(70005)==null);
  phone.accept(22,info,80000);
  phone.accept(22,info,139999);
  check(phone.application(140000)==null);
  phone.accept(22,concat(info,number(7,1)),140001);
  check(phone.application(140001)==null);
  System.out.println("PASS: phone metadata refresh keeps tap and URL, stale source and replay isolated, legacy metadata and fixed expiry");
 }
 public static void main(String[] args)throws Exception{
  for(String system:new String[]{"com.xiaomi.mirror","com.milink.service","com.xiaomi.mi_connect_service"}){
   MirrorRelay r=new MirrorRelay(true);
   check(r.accept(22,concat(text(1,"Service"),text(4,system),number(10,1)),1));
   if(r.application(2)!=null)throw new AssertionError("service offered as user app");
   check(r.accept(22,APP_MSG,3));
   MirrorRelay.App shown=r.application(4);
   check(shown!=null&&APP.equals(shown.source));
   r.accept(22,concat(text(4,system),number(7,1)),5);
   check(r.application(6)==shown);
   r.accept(22,concat(text(4,system),number(10,1)),7);
   check(r.application(8)==null&&r.take(shown,9)==null);
  }
  System.out.println("PASS: phone service placeholders never launch or replace app identity");
  refresh();
  savedPhone();
  preset();
  NoticeCheck.run();
  phone();
  byte[] both=concat(LyraDesktopProtocol.frame(22,APP_MSG),LyraDesktopProtocol.frame(32,link(URL,42)));
  for(int split=0;split<=both.length;split++){
   MirrorRelay m=new MirrorRelay();
   LyraDesktopProtocol.Decoder d=new LyraDesktopProtocol.Decoder();
   LyraDesktopProtocol.Receiver r=(type,b)->check(m.accept(type,b,100));
   d.accept(Arrays.copyOfRange(both,0,split),r);
   d.accept(Arrays.copyOfRange(both,split,both.length),r);
   MirrorRelay.Offer q=m.peek(101);
   check(q!=null&&"example.org".equals(q.host)&&APP.equals(q.source));
   check(Arrays.equals(q.receipt(),new byte[]{18,6,0,0,0,8,42,16,15,32,1}));
   check(URL.equals(m.consume(q,102))&&m.consume(q,103)==null);
   m.accept(32,link(URL,42),104);
   check(m.peek(104)==null);
  }
  MirrorRelay m=new MirrorRelay();
  for(String bad:new String[]{"file:///x","javascript:alert(1)","https://evil.test@ok.test/",
    "https://ok.test:445/a","https://x.local/","https://127.0.0.1/","https://ok.test\\@bad.test/",
    "http://example.org","https://[::1]/","intent://app#Intent;end","https://a.com/\nabc"}){
   m.accept(22,APP_MSG,1);m.accept(32,link(bad,1),2);check(m.peek(2)==null);
  }
  for(byte[] bad:new byte[][]{link(URL,0),concat(link(URL,1),text(2,URL)),
    concat(text(2,URL),new byte[]{40,-127,0},text(6,APP)),
    concat(text(2,URL),new byte[]{40,-127,-128,-128,-128,-128,-128,-128,-128,-128,2},text(6,APP)),
    concat(text(2,URL),number(5,2),text(6,"com.other.app")),new byte[]{18,99},new byte[33000]}){
   m.accept(22,APP_MSG,1);m.accept(32,bad,2);check(m.peek(2)==null);
  }
  m.accept(22,APP_MSG,0);m.accept(32,link(URL,5),60000);check(m.peek(60000)==null);
  m.accept(22,APP_MSG,10);m.accept(32,concat(link(URL,6),text(3,"unused")),11);
  MirrorRelay.Offer first=m.peek(11);check(first!=null);
  m.accept(30,concat(text(3,URL),number(4,7),text(5,APP)),12);
  check(m.consume(first,13)==null);
  MirrorRelay.Offer next=m.peek(13);check(next!=null);
  m.accept(22,concat(APP_MSG,number(12,1)),14);check(m.consume(next,14)==null);
  m.accept(22,APP_MSG,20);m.accept(32,link(URL,8),20);
  check(m.peek(60019)!=null&&m.peek(60020)==null);
  m.accept(22,APP_MSG,23);m.accept(32,link(URL,9),24);m.clear();check(m.peek(24)==null);
  System.out.println("PASS: Mirror relay frame splits, ACK, source binding, revocation, replay, expiry and explicit HTTPS-only consumption");
 }
}
