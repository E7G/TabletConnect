// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.net.InetAddress;
import java.security.KeyPair;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.InboxCheck.ok;

/** Only local protocol frames. No input events are dispatched to any OS. */
final class SynergyCheck implements SynergyProtocol.Gate {
 private boolean live=true;
 private SynergyProtocol.Request ticket;
 public SynergyProtocol.Request request(){return ticket;}
 private int messages,inputs;
 public boolean active(){return live;}
 public void status(String s){}
 public void observed(int type,boolean input){
  messages++;
  if(input)inputs++;
 }
 static void run(LyraAccountAuth parent,KeyPair pc, KeyPair pad)throws Exception{
  SynergyCheck gate=new SynergyCheck();
  class Invitation implements SynergyProtocol.Invitation {
   boolean enabled;
   SynergyProtocol.Request pending;
   public boolean active(){return true;}
   public void status(String m){}
   public SynergyProtocol.Gate foreground(){return enabled?gate:null;}
   public void pending(SynergyProtocol.Request request){pending=request;}
  }
  Invitation standby=new Invitation();
  ExpressInbox.Gate files=(ExpressInbox.Gate)java.lang.reflect.Proxy.newProxyInstance(
    SynergyCheck.class.getClassLoader(),new Class<?>[]{ExpressInbox.Gate.class},
    (p,m,x)->{
     if("handheld".equals(m.getName()))return false;
     throw new AssertionError("routing must not accept an offer");
    });
  LyraChannel.Services services=new LyraChannel.Services(files,standby);
  ok(services.select("com.miui.mishare.connectivity:miLyraShareTransfer")==files);
  ok(services.select("pcmanager:miLyraShareTransfer")==files);
  ok(services.select(SynergyProtocol.SERVICE)==standby);
  ok(services.select("unverified:test")==null);
  ok(services.select("com.xiaomi.mirror:cast")==null);
  ok(services.select(null)==null);

  String service=SynergyProtocol.SERVICE;
  ok(InboundShare.supports(gate,service)&&!InboundShare.supports(gate,"pcmanager:miLyraShareTransfer"));
  ok(!InboundShare.supports(gate,"com.xiaomi.mirror:cast")&&!InboundShare.supports(null,service));
  byte[] adv=LyraNetworking.synergyService(true);
  ok(LyraNetworking.synergyService(false).length==0);
  ok(Arrays.equals(adv,bytes(14,concat(text(1,"synergy"),text(2,"com.xiaomi.mirror"),
     bytes(3,new byte[]{12,12,64,0}),number(4,1)))));
  LyraAccountAuth c=new LyraAccountAuth(InboxCheck.id(pc,pad));
  int id=8391;
  ArrayDeque<byte[]> replies=new ArrayDeque<>();
  InetAddress local=InetAddress.getByName("127.0.0.1");
  try(LyraChannel link=new LyraChannel("00150323",new byte[0],new LyraChannel.Listener(){
    public void state(String s){}public void opened(){}public void received(byte[] b){throw new AssertionError();}
  });InboundShare in=new InboundShare(link,parent,1,local,local,"pc","local.test",replies::add)){
    boolean[] accepting={true};
    ExpressInbox.Gate auto=(ExpressInbox.Gate)java.lang.reflect.Proxy.newProxyInstance(
        SynergyCheck.class.getClassLoader(),new Class<?>[]{ExpressInbox.Gate.class},
        (p,m,x)->{ if("active".equals(m.getName()))return accepting[0];throw new AssertionError(); });
    LyraChannel.Services scoped=new LyraChannel.Services(auto,standby);
    try(LyraChannel other=new LyraChannel("00150323",new byte[0],new LyraChannel.Listener(){
        public void state(String s){} public void opened(){} public void received(byte[] b){throw new AssertionError();}
    })){
     ok(scoped.forSession(null,false,null,null,false,null,null)==null);
     ok(scoped.forSession(link,false,other,files,true,files,other)==auto);
     ok(scoped.forSession(link,false,link,files,true,files,link)==auto);
     ok(scoped.forSession(link,true,null,null,false,null,link)==standby);
     ok(scoped.forSession(link,true,other,files,false,null,other)==scoped);
     ok(scoped.forSession(link,true,link,null,false,null,null)==null);
     ok(scoped.forSession(link,true,link,auto,false,null,null)==auto);
     accepting[0]=false;
     ok(scoped.forSession(link,false,other,files,true,files,other)==null);
     ok(scoped.forSession(link,true,null,null,true,auto,null)==null);
     ok(scoped.forSession(link,true,null,null,false,null,null)==standby);
     System.out.println("PASS: scoped PC controls leave unrelated verified tablet inbox independent; closed gates stay closed");
    }
    in.handle(logicalRequest("pcmanager:miLyraShareTransfer",16,c.accountFeature(),id),standby);
    ok(replies.isEmpty());
    in.handle(logicalRequest(service,16,c.accountFeature(),id),standby);
    ok(logicalMessage(replies.remove()).type==5);
    in.handle(authFrame(c.start(),128,id),standby);
    c.accept(logicalMessage(replies.remove()).authData);
    in.handle(authFrame(c.nextHandshake(),128,id),standby);
    c.accept(logicalMessage(replies.remove()).authData);
    ok(c.ready()&&standby.pending==null&&!standby.enabled);
    in.handle(encryptedRequest(c,128,new byte[0],service,id),standby);
    in.poll(standby);
    ok(replies.isEmpty()&&!in.usingSocket()&&gate.messages==0);
    SynergyProtocol.Request ticket=standby.pending;
    ok(ticket!=null&&ticket.pending());
    SynergyProtocol.Request old=new SynergyProtocol.Request(System.nanoTime()+10000000000L);
    old.dismiss();gate.ticket=old;
    ok(!old.claim(gate)&&!old.live());
    standby.enabled=true;in.poll(standby);
    ok(replies.isEmpty()&&ticket.pending());
    gate.ticket=null;in.poll(standby);
    ok(replies.isEmpty()&&ticket.pending());
    gate.ticket=ticket;in.poll(standby);
    ok(!ticket.pending()&&ticket.live()&&!ticket.claim(gate));
    ok(logicalMessage(replies.remove(),c).type==2);
    in.handle(responseAck(c,128,id),standby);
    in.handle(userPayload(c,128,proxyRequest(id)),standby);
    ok(receivedPayload(replies.remove(),c)[2]==6);
    ok(replies.isEmpty()&&!in.usingSocket());
    byte[] first=LyraDesktopProtocol.frame(44,bytes(6,number(1,2)));
    byte[] other=concat(LyraDesktopProtocol.frame(3,new byte[0]),LyraDesktopProtocol.keyboard(3,1,12,0,true));
    in.handle(userPayload(c,128,proxyData(1,Arrays.copyOf(first,3))),standby);
    ok(gate.messages==0);
    in.handle(userPayload(c,128,proxyData(1,concat(Arrays.copyOfRange(first,3,first.length),other))),standby);
    ok(gate.messages==3&&gate.inputs==1&&replies.isEmpty());
    standby.enabled=false;
    in.poll(standby);
    in.handle(userPayload(c,128,proxyData(1,other)),standby);
    ok(gate.messages==3&&gate.inputs==1&&parent.ready()&&!ticket.live());
  }finally{c.clear();}
  for(int action=0;action<5;action++){
   Invitation invite=new Invitation();
   LyraAccountAuth other=new LyraAccountAuth(InboxCheck.id(pc,pad));
   id++;
   try(LyraChannel link=new LyraChannel("00150323",new byte[0],new LyraChannel.Listener(){
    public void state(String s){}public void opened(){}public void received(byte[] b){throw new AssertionError();}
   });InboundShare in=new InboundShare(link,parent,1,local,local,"pc","local.test",replies::add)){
    in.handle(logicalRequest(service,16,other.accountFeature(),id),invite);
    ok(logicalMessage(replies.remove()).type==5);
    in.handle(authFrame(other.start(),128,id),invite);
    other.accept(logicalMessage(replies.remove()).authData);
    in.handle(authFrame(other.nextHandshake(),128,id),invite);
    other.accept(logicalMessage(replies.remove()).authData);
    ok(other.ready()&&invite.pending==null);
    byte[] inline=bytes(10,concat(number(1,7),number(2,1),number(3,id),bytes(4,new byte[32])));
    in.handle(encryptedRequest(other,128,inline,service,id),invite);
    in.poll(invite);
    ok(!in.usingSocket()&&replies.isEmpty());
    SynergyProtocol.Request ticket=invite.pending;
    ok(ticket.pending()&&replies.isEmpty());
    gate.ticket=ticket;
    invite.enabled=true;
    switch(action){
     case 0: ticket.dismiss();in.poll(invite);break;
     case 1: in.poll(invite,System.nanoTime()+21000000000L);break;
     case 2: in.poll(null);break;
     case 3: in.close();break;
     case 4:
      in.poll(invite);
      ok(in.usingSocket()&&logicalMessage(replies.remove(),other).type==2);
      ok(receivedPayload(replies.remove(),other)[2]==3&&gate.inputs==1);
      invite.enabled=false;
      break;
    }
    in.poll(invite);
    ok(!ticket.live()&&!ticket.claim(gate)&&replies.isEmpty()&&!in.usingSocket());
   }finally{other.clear();}
  }
  System.out.println("PASS: inline Synergy SDK socket only after exact foreground grant; closed on withdrawal");
  System.out.println("PASS: Synergy single request, no handshake prompt, decline, timeout, stale grant, disconnect");
  System.out.println("PASS: authenticated inbound Synergy proxy, standby cannot grant access, foreground approval, service isolation, split control, input shape, withdrawal");
 }
}

