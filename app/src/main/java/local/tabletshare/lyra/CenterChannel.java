// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/** Only the DeviceProfile and RingFind byte packets on a verified MiLink child.
 * No intent forwarding, arbitrary method dispatch, account names or locations. */
public final class CenterChannel implements LyraChannel.Receiver {
 public static final String SERVICE="com.milink.service:shared_channel";
 public static final int POWER=0, START=1, STOP=2, STATUS=3;
 public static final int RINGING=100, IDLE=101, DENIED=303;
 // Per authenticated parent: a service announcement can be repeated.
 // Prefer the phone's own connection. Reserve at most one silent warm-up
 // after a short settling period. No retries for the same service.
 public static final class Welcome {
  private long since=-1;
  private boolean done;
  private long refusedAt=-1;
  private boolean recovered;
  public synchronized void declined(int status,long now){
   refusedAt=done&&!recovered&&status==1?now:-1;
  }
  // A single fresh visit only on a verified service withdrawal AND
  // republication after the failed attempt. No timer-based re-dial.
  public synchronized boolean restarted(long withdrawal,long now){
   if(!done||recovered||refusedAt<0||withdrawal<=refusedAt||
      now-withdrawal<5000||now-refusedAt<30000)return false;
   recovered=true;
   done=false;
   since=-1;
   refusedAt=-1;
   return true;
  }
  public synchronized boolean consumed(){return done;}
  public synchronized boolean claim(){
   refusedAt=-1;
   if(done)return false;
   done=true;
   return true;
  }
  public synchronized boolean ready(long now,boolean available,boolean granted,boolean incoming){
   if(incoming){done=true;refusedAt=-1;}
   if(done)return false;
   if(!available||!granted||now<0){since=-1;return false;}
   if(since<0)since=now;
   return now-since>=1000;
  }
 }
 public interface Host {
  boolean live();
  int percent();
  int plugged();
  default int powerState(){return packPower(percent(),plugged());}
  boolean allowsRing();
  int ring(int method);
  default boolean sounding(){return false;}
  default LocateTone.Playback playback(){return null;}
  default boolean queryBattery(){return false;}
  default boolean desktop(){return false;}
  default boolean phonePeer(){return false;}
  default boolean powerPanelVisible(){return false;}
  default void observed(int percent,int plug){}
  default void phoneRequestVerified(){}
 }
 // One foreground probe per visit. The first request must work even if
 // the tablet was just booted; a busy/declined peer is never polled in a loop.
 public static final class Probe {
  private long last=-1;
  private boolean consumed,running,attempted;
  public synchronized boolean schedule(long now,boolean visible,boolean eligible){
   if(!visible){consumed=false;return false;}
   if(!eligible||running||consumed||now<0||last>=0&&now-last<90000)return false;
   consumed=true;running=true;attempted=false;
   return true;
  }
  // Reserving a foreground visit starts a debounce, not an actual phone
  // request. Leaving the UI before it fires must not spend the cooldown.
  public synchronized boolean beginAttempt(long now){
   if(!running||!consumed||attempted||now<0)return false;
   attempted=true;last=now;
   return true;
  }
  public synchronized void finished(){running=false;}
  // A prepared visit already owns this foreground opportunity, including
  // when explicitly cancelled. Do not immediately open a battery child.
  public synchronized void covered(long now){last=now;consumed=true;}
 }
 private final Host host;
 public static int packPower(int level,int plug){
  return level<0||level>100||plug<0||(plug&~15)!=0?-1:(level<<8)|plug;
 }
 // Only the latest guarded PC lane explicitly requesting battery alone
 // may receive updates. Never send them to a separate locate/status lane.
 private final AtomicReference<Exchange> pcPower=new AtomicReference<>();
 // A phone can open a second profile for its battery read while the
 // first one still owns manual commands. Never move those commands.
 private final AtomicReference<Exchange> phoneReader=new AtomicReference<>();
 private final java.util.concurrent.atomic.AtomicLong phoneArrival=new java.util.concurrent.atomic.AtomicLong();
 private final AtomicReference<Exchange> inbound=new AtomicReference<>();
 private static final class Pending {
  final int method;
  final long deadline=System.nanoTime()+8000000000L;
  final CompletableFuture<byte[]> answer=new CompletableFuture<>();
  boolean sent;
  Pending(int method){this.method=method;}
  boolean expired(){return answer.isDone()||System.nanoTime()-deadline>=0;}
 }
 boolean desktop(){return host.desktop()&&!host.queryBattery();}
 boolean phonePower(){return host.phonePeer()&&host.queryBattery()&&!host.desktop();}
 Exchange openInbound(boolean guarded){
  Exchange session=exchange();
  session.pcLane=guarded&&desktop();
  if(!active())throw new IllegalStateException("设备状态连接已更换");
  session.phoneResponder=host.phonePeer();
  if(session.phoneResponder)phoneArrival.incrementAndGet();
  session.answerOnly=session.phoneResponder&&!host.powerPanelVisible();
  // Only the first handset channel owns manual commands. Extra children
  // can answer independently but never acquire an in-flight command.
  if(host.queryBattery()&&!inbound.compareAndSet(null,session))session.passivePhone=host.phonePeer();
  return session;
 }
 private boolean hasProfile(){return inbound.get()!=null||phoneReader.get()!=null;}
 public boolean hasInbound(){return hasProfile()&&active();}
 // A null result is the only case in which opening an outgoing channel
 // is allowed. Once claimed, an action must never be retried elsewhere.
 CompletableFuture<byte[]> submit(int method){
  if(method<POWER||method>STATUS)throw new IllegalArgumentException();
  Exchange current=inbound.get();
  if(current==null)return null;
  if(!active())throw new IllegalStateException("设备已离线");
  Pending command=new Pending(method);
  synchronized(current){
   if(current.closed||inbound.get()!=current||!active())throw new IllegalStateException("设备状态通道已结束");
   if(!current.pending.compareAndSet(null,command))throw new IllegalStateException("正在处理另一请求");
  }
  return command.answer;
 }
 private long lastCommand;
 private long lastPcStart=Long.MIN_VALUE;
 public CenterChannel(Host host){this.host=java.util.Objects.requireNonNull(host);}
 public boolean active(){return host.live();}
 /** One authenticated, duplex shared_channel. The peer may issue its own
  * queries on the socket we opened. Query before publishing: a peer may
  * consume only the first frame and immediately close the channel. */
 public final class Exchange {
  private boolean pcLane,passivePhone,phoneResponder,answerOnly;
  private long pcRetireAt=-1;
  // A guarded desktop profile may use a fresh child for each locate.
  // Only retire after a validated exchange, never on a new incoming hello.
  // The current battery subscription and unacknowledged replies stay live.
  synchronized boolean yieldDesktop(long elapsed,boolean drained){
   if(closed||!pcLane||!drained||pcRetireAt<0||elapsed<pcRetireAt||
      pcPower.get()==this||pending.get()!=null)return false;
   closeInbound();
   return true;
  }
  private static final long CARD_BUDGET_MS=20000;
  private long phoneIdle=-1;
  private long inboundCardEnd=-1,finishAfter=-1;
  // The handset can poll the same shared child repeatedly. Idle time moves
  // with each reply, but the first exchange owns a single visit budget.
  // Only yieldPhone (the inbound transport) enforces this deadline.
  private void activity(long now,boolean completing){
   phoneIdle=now;
   if(!host.phonePeer()||listenOnly)return;
   if(inboundCardEnd<0)inboundCardEnd=now+CARD_BUDGET_MS;
   if(completing)finishAfter=now+2000;
  }
  private long phoneCardUntil=-1,phoneRingUntil=-1;
  private long phoneOfferUntil=-1;
  private boolean listenOnly,phonePowerRequested;
  private long warmLimit=-1;
  private boolean cardQueried;
  private boolean powerTailUsed;
  private long finalPowerUntil=-1;
  private long powerArrival;
  private boolean snapshotSent;
  private boolean verifiedRequest;
  // No power query at open: it starts a one-shot service on the handset
  // which can close the shared child before the card requests locate.
  public boolean welcomePhone(long now){
   if(!listenForCard(now))return false;
   // Some phones permit one AndroidPad profile at a time. Never borrow
   // the user's 90 s manual window for a background service announcement.
   warmLimit=now+CARD_BUDGET_MS;
   phoneOfferUntil=now+12000;
   return true;
  }
  // Wire-thread only. The response carries no request ID. Join a read on
  // this child rather than issuing two indistinguishable POWER requests.
  public boolean pendingPower(long now){
   return !closed&&phonePower()&&asked>=0&&accepted<asked&&now>=asked&&now-asked<8000;
  }
  public boolean powerAcceptedAt(long now){
   return !closed&&asked>=0&&accepted==now&&accepted>=asked;
  }
  // A user refresh after the foreground query finished is not another
  // visit. Use the same duplex child and don't renew its locate deadline.
  public byte[] refreshPower(long now){
   if(closed||listenOnly||phoneResponder||!phonePower()||!active()||hasProfile()||
      asked<0||accepted<asked||now<=accepted)return null;
   asked=now;
   return request(POWER,now);
  }
  public byte[] visitRequest(int method,long now,long wall){
   if(warmLimit<0||!awaitingCard(now)||method<POWER||method>STATUS)return null;
   if(method==POWER){
    // Even if the local waiter timed out, a reply could still arrive.
    // Never have two indistinguishable reads outstanding.
    if(asked>=0&&(accepted<asked||now<=accepted))return null;
    asked=now;
   }
   return request(method,wall);
  }
  // One real sample near the end of an otherwise silent automatic visit.
  // The OS4 proxy can cache a sample before a card listener is attached.
  // This is NOT a subscription, a query, a peer ACK or a reason to stay open.
  public byte[] idlePhoneSnapshot(long now){
   if(warmLimit<0||snapshotSent||closed||!listenOnly||!phonePower()||
      now<warmLimit-CARD_BUDGET_MS+8000||now>=phoneOfferUntil-2500||
      asked>=0||phoneIdle>=0||cardQueried||supported||host.sounding()||!awaitingCard(now))return null;
   byte[] sample=power((byte)128);
   if(sample==null||!awaitingCard(now))return null;
   snapshotSent=true;
   return sample;
  }
  // If the user is viewing the center and the phone didn't open its
  // card, spend the tail of the same quiet child on a single power read.
  public byte[] tailPower(long now){
   if(warmLimit<0||asked>=0||cardQueried||phoneIdle>=0||
      now<phoneOfferUntil-2500||!awaitingCard(now))return null;
   return visitRequest(POWER,now,now);
  }
  // A remote DeviceProfile IntentService can release its SharedChannel
  // as soon as it has answered. A locate-only visit must never start
  // that service by asking for a battery sample first.
  public boolean listenForCard(long now){
   if(now<0||closed||asked>=0||supported||phoneOfferUntil!=-1||!phonePower()||
      hasProfile()||!active()||!host.allowsRing())return false;
   listenOnly=true;
   phoneOfferUntil=now+90000;
   return true;
  }
  // A phone may decline to originate a second tablet channel, but can
  // reuse the verified one on which it just answered us. Reserve that
  // exact child for one card visit only. No dial, publish or polling here.
  public boolean offerLocate(long now){
   if(closed||!phonePower()||accepted<0||now<accepted||now-accepted>750||
      phoneOfferUntil!=-1||phoneCardUntil>=0||phoneRingUntil>=0||notifyState>=0||
      hasProfile()||!active()||!host.allowsRing())return false;
   phoneOfferUntil=now+90000;
   return true;
  }
  public boolean awaitingCard(long now){
   if(phoneOfferUntil<0)return false;
   if(closed||now>=phoneOfferUntil||hasProfile()||!active()||!host.allowsRing()){
    // A late or repeated battery query can reset the 3 s throttle even
    // after a STATUS visit has used its one extension. Keep only the
    // final reply path for a cable/level change already present
    // at expiry, never the ability to send new commands. The proxy polls
    // every 200 ms; don't revive an old visit after sleep.
    if(warmLimit>=0&&phonePowerRequested&&sent>=0&&
       now>=phoneOfferUntil&&now-phoneOfferUntil<500){
     finalPowerUntil=Math.min(warmLimit,sent+3500);
     finishingPower(now);
    }
    phoneOfferUntil=-2;
    return false;
   }
   return true;
  }
  public boolean finishingPower(long now){
   if(finalPowerUntil<0)return false;
   if(now<finalPowerUntil&&!closed&&!hasProfile()&&phoneArrival.get()==powerArrival&&active()&&host.allowsRing()
       &&phonePower()&&phoneRingUntil<0&&!host.sounding()){
    int state=host.powerState();
    if(state>=0&&state!=last)return true;
   }
   finalPowerUntil=-1;
   return false;
  }
  // A manual visit owns one fixed window, not a sliding timeout. A
  // STATUS, a STOP or a retry cannot shorten or renew it. Automatic
  // battery probes and incoming profiles still yield after one visit.
  public int visitSeconds(long now){
   return listenOnly&&awaitingCard(now)?(int)((phoneOfferUntil-now+999)/1000):0;
  }
  public void cancelVisit(){
   finalPowerUntil=-1;
   if(listenOnly)phoneOfferUntil=-2;
  }
  public boolean visitPlaying(){return listenOnly&&phoneRingUntil>=0;}
  private LocateTone.Playback acceptedTone;
  private int notifyState=-1;
  // The phone reads battery, then requests locate state, and sends START
  // only after the user taps the newly rendered button. Don't retire that
  // channel on the shorter battery-only timer. No background redial.
  public boolean holdingLocate(long now){
   return !closed&&host.phonePeer()&&(notifyState>=0||now<phoneCardUntil||phoneRingUntil>=0)
       &&active()&&host.allowsRing();
  }
  // A locate suspends change updates. End the command window immediately,
  // but allow the previously requested battery delta to follow the terminal
  // notice on this child only. Never rearm a cancelled/expired visit.
  private void endPhoneTone(long now){
   boolean tail=warmLimit>=0&&phoneRingUntil>=0&&now<phoneOfferUntil&&
       phonePowerRequested&&sent>=0;
   acceptedTone=null;
   phoneRingUntil=phoneCardUntil=-1;
   if(warmLimit<0)return;
   long cutoff=Math.min(warmLimit,phoneOfferUntil);
   phoneOfferUntil=-2;
   if(tail){
    // The proxy polls every 200 ms. Preserve the 3 s sample throttle,
    // the 20 s visit budget and the original card's remaining lifetime.
    finalPowerUntil=Math.min(cutoff,Math.max(now+500,sent+3500));
    finishingPower(now);
   }
  }
  private byte[] phoneNotice(long now){
   if(!host.phonePeer()||notifyState<0&&phoneRingUntil<0)return null;
   if(!host.allowsRing()){
    notifyState=-1;phoneRingUntil=phoneCardUntil=-1;acceptedTone=null;return null;
   }
   if(phoneRingUntil>=0){
    // A late transport poll cannot distinguish a local tap from a timeout.
    // The player publishes the terminal event before clearing sounding.
    boolean sounding=host.sounding();
    int state=acceptedTone==null?RINGING:acceptedTone.state();
    if(state!=RINGING||!sounding||now>=phoneRingUntil){
     // Missing terminal information is an interruption, not evidence of
     // a timeout or a user tap.
     notifyState=state!=RINGING?state:LocateTone.End.POLICY.state;
     endPhoneTone(now);
    }
   }
   if(notifyState<0)return null;
   int state=notifyState;
   notifyState=-1;activity(now,true);
   android.util.Log.i("TabletCenter",state==RINGING?"PHONE_LOCATE_PLAYING":"PHONE_LOCATE_ENDED");
   return resultFrame(4,state);
  }
  // A shared channel on the phone can prevent it querying another tablet.
  // Retire only our own child after the response and its transport ACK.
  synchronized boolean yieldPhone(long elapsed,boolean drained){
   if(closed||!host.phonePeer()||!drained||pending.get()!=null||phoneIdle<0||elapsed<finishAfter)return false;
   boolean spent=inboundCardEnd>=0&&elapsed>=inboundCardEnd;
   // An idle STATUS response can hold the card for a tap, but repeated
   // STATUS must not pin the only slot. Never interrupt an accepted ring,
   // its final notice, a local command, or the transport draining its ACK.
   if(!spent&&elapsed-phoneIdle<2000)return false;
   if(holdingLocate(elapsed)&&(!spent||phoneRingUntil>=0||notifyState>=0))return false;
   // A plug/unplug immediately following a query used to be lost because
   // the 2 s release happened before the 3 s change throttle expired.
   // Allow at most one extra update window; tick() still checks the grant.
   if(canUpdate()&&supported&&sent>=0&&elapsed-phoneIdle<3500&&
       (!spent||elapsed-inboundCardEnd<3500)&&active()){
    int state=host.powerState();
    if(state>=0&&state!=last)return false;
   }
   closeInbound();
   return true;
  }
  private final AtomicReference<Pending> pending=new AtomicReference<>();
  synchronized void closeInbound(){
   closed=true;
   pcPower.compareAndSet(this,null);
   phoneReader.compareAndSet(this,null);
   inbound.compareAndSet(this,null);
   Pending p=pending.getAndSet(null);
   if(p!=null)p.answer.completeExceptionally(new IllegalStateException("设备状态会话已结束"));
  }
  private volatile boolean closed;
  private long asked=-1,sent=-1,checked=-1,accepted=-1;
  private int last=-1,remote=-1;
  private boolean supported;
  public byte[] tick(long now){
   if(closed)return null;
   if(pcLane){
    if(pcPower.get()!=this||!desktop()||!active())return null;
    return changed(now);
   }
   if(!active()||!host.queryBattery())return null;
   byte[] notice=phoneNotice(now);
   if(notice!=null)return notice;
   if(listenOnly){
    // A locate visit must never start a reverse query. A phone that has
    // requested the tablet's battery on this same child may still receive
    // changes. Neither a status probe nor our own tail read qualifies.
    // Never poll while a tone is active or redial for a power update.
    if(!phonePowerRequested||phoneRingUntil>=0||host.sounding())return null;
    if(!awaitingCard(now)){
     if(!finishingPower(now))return null;
     byte[] update=changed(now);
     if(update!=null)finalPowerUntil=-1;
     return update;
    }
    return changed(now);
   }
   // A concurrent child may answer its own queries, but must not become
   // an untracked outbound poller when the original child disconnects.
   if(passivePhone){
    if(phoneIdle<0)phoneIdle=now;
    return changed(now);
   }
   Pending task=pending.get();
   if(task!=null){
    if(task.expired()){
     if(pending.compareAndSet(task,null))task.answer.completeExceptionally(new java.util.concurrent.TimeoutException());
     return null;
    }
    if(task.sent||inbound.get()!=this)return null;
    task.sent=true;
    if(task.method==POWER)asked=now;
    return request(task.method,System.currentTimeMillis());
   }
   if(inbound.get()!=null&&inbound.get()!=this)return null;
   // A phone-originated profile is not itself a request to read the phone.
   // In the background, don't start the peer's one-shot battery service
   // before it has a chance to query this tablet. Explicit actions above,
   // replies and updates to an existing subscription remain available.
   if(phoneResponder){
    if(phoneIdle<0)phoneIdle=now+8000; // silent peer: yield after 10 s
    if(!answerOnly&&!host.powerPanelVisible())answerOnly=true;
    if(answerOnly)return changed(now);
   }
   if(asked>=0&&awaitingCard(now))return changed(now);
   if(asked<0||now-asked>=60000){
    asked=now;return request(POWER,now);
   }
   return changed(now);
  }
  private boolean canUpdate(){
   if(!phoneResponder)return true;
   // Learning the phone's power is not a request for tablet updates.
   // Both primary and parallel phone lanes need their own standard
   // request. A superseded reader never resumes after its successor exits.
   return phonePowerRequested&&phoneReader.get()==this;
  }
  private byte[] changed(long now){
   if(!supported||!canUpdate()||sent>=0&&now-sent<3000||checked>=0&&now-checked<500)return null;
   checked=now;
   byte[] snapshot=power((byte)128);
   if(snapshot==null)return null;
   int state=(snapshot[3]<<8)|snapshot[4];
   if(last==state)return null;
   sent=now;last=state;
   return snapshot;
  }
  public byte[] receive(byte[] data,long elapsed,long wall){
   if(closed||!active())return null;
   // A late STOP must still be able to silence an accepted START.
   // No new work on an expired, cancelled or superseded manual child.
   if(listenOnly&&!awaitingCard(elapsed)&&!(phoneRingUntil>=0&&data!=null&&
      data.length>=3&&data[0]==3&&data[2]==STOP))return null;
   Pending task=pending.get();
   if(task!=null&&task.sent&&!task.expired()&&inbound.get()==this&&response(task.method,data)>=0&&
       pending.compareAndSet(task,null)){
    activity(elapsed,true);
    task.answer.complete(data.clone());
   }
   int level=response(POWER,data);
   if(level>=0){
    // First response must follow our own query. An established duplex
    // peer can subsequently send cable/level changes between 60s polls.
    // A duplicate cannot prolong a stale sample outside a query.
    boolean solicited=asked>=0&&elapsed>=asked&&elapsed-asked<=12000&&accepted<asked;
    int state=packPower(level,data[4]);
    boolean changed=accepted>=0&&elapsed>=accepted&&elapsed-accepted<90000&&remote!=state;
    if(host.queryBattery()&&(solicited||changed)){
     supported=true;
     accepted=elapsed;
     remote=state;
     activity(elapsed,false);
     host.observed(level,data[4]);
    }
    return null;
   }
   byte[] reply=answer(data,wall,pcLane,elapsed);
   if(!verifiedRequest&&host.phonePeer()&&reply!=null&&
      (reply[0]==5||reply[0]==6&&reply[2]==STATUS&&
       (response(STATUS,reply)==IDLE||response(STATUS,reply)==RINGING))){
    verifiedRequest=true;
    host.phoneRequestVerified();
   }
   if(reply!=null)activity(elapsed,false);
   if(warmLimit>=0&&!cardQueried&&reply!=null&&reply[0]==5)
    phoneOfferUntil=Math.min(phoneOfferUntil,elapsed+4000);
   if(host.phonePeer()&&reply!=null&&reply[0]==6){
    if(!listenOnly)phoneOfferUntil=-2;
    int code=response(reply[2],reply);
    if(warmLimit>=0&&!cardQueried&&phoneOfferUntil>=0&&
       (reply[2]==STATUS&&(code==IDLE||code==RINGING)||reply[2]==START&&code==0)){
     cardQueried=true;
     phoneOfferUntil=Math.min(warmLimit,elapsed+8000);
    }
    if(reply[2]==STATUS){
     if(!listenOnly&&(code==IDLE||code==RINGING))phoneCardUntil=elapsed+8000;
     android.util.Log.i("TabletCenter",code==IDLE?"PHONE_LOCATE_IDLE":
         code==RINGING?"PHONE_LOCATE_ACTIVE":"PHONE_LOCATE_NOT_GRANTED");
    }else if(reply[2]==START&&code==0&&phoneRingUntil<0){
     acceptedTone=host.playback();
     // elapsed precedes the bounded main-thread dispatch. This is only a
     // transport watchdog, not a playback duration or timer reset.
     phoneRingUntil=elapsed+LocateTone.LIMIT+500+2200;
     notifyState=RINGING;
    }else if(reply[2]==STOP&&code==0){
     endPhoneTone(elapsed);
     notifyState=IDLE;
    }
   }
   if(pcLane&&reply!=null){
    pcPower.compareAndSet(this,null);
    if(reply[0]==6){
     int method=reply[2],code=response(method,reply);
     boolean ongoing=method==START&&code==0||method==STATUS&&code==RINGING;
     pcRetireAt=elapsed+5000L+(ongoing?LocateTone.LIMIT:0);
    }else{
     // The newest power-only lane is protected above. Older subscriptions
     // can drain without occupying a slot for the full 120 s idle timeout.
     pcRetireAt=elapsed+25000L;
    }
   }
   if(reply!=null&&reply[0]==5){
    supported=true;sent=elapsed;last=(reply[3]<<8)|reply[4];
    if(listenOnly){
     phonePowerRequested=reply[2]==(byte)128;
     powerArrival=phoneArrival.get();
    }
    if(phoneResponder&&reply[2]==(byte)128){
     phonePowerRequested=true;
     phoneReader.set(this);
    }
    // The phone may check locate first, then read power just before
    // the 8 s card expires. Allow for changed()'s 3 s throttle and
    // one 500 ms sample, once on this same automatic child only.
    if(warmLimit>=0&&cardQueried&&phonePowerRequested&&!powerTailUsed&&
       phoneRingUntil<0&&phoneOfferUntil>elapsed&&phoneOfferUntil-elapsed<3500){
     powerTailUsed=true;
     phoneOfferUntil=Math.min(warmLimit,elapsed+3500);
    }
    if(pcLane&&reply[2]==(byte)128)pcPower.set(this);
   }
   return reply;
  }
 }
 public Exchange exchange(){return new Exchange();}
 private byte[] power(byte mask){
  int state=host.powerState();
  if(state<0||state>0x640f||(state&0xf0)!=0||!active())return null;
  return new byte[]{5,1,mask,(byte)(state>>8),(byte)state,0,0,0,0,0,0};
 }
 public void status(String unused){}
 public static byte[] request(int method,long now){
  if(method==POWER)return new byte[]{2,0,(byte)128};
  if(method==STATUS)return new byte[]{3,0,3};
  if(method!=START&&method!=STOP)throw new IllegalArgumentException();
  return LyraProtocol.concat(new byte[]{3,0,(byte)method},
      ("Android/TabletConnect/"+now).getBytes(StandardCharsets.UTF_8));
 }
 public static int response(int method,byte[] body){
  if(body==null)return -1;
  if(method==POWER){
   if(body.length!=11||body[0]!=5||body[1]!=1||body[2]!=(byte)128||
      body[3]<0||body[3]>100||body[4]<0||(body[4]&~15)!=0)return -1;
   return body[3];
  }
  if(method<START||method>STATUS||body.length<4||body.length>5||
     body[0]!=6||body[1]!=1||body[2]!=method)return -1;
  int result=body.length==4?body[3]&255:ByteBuffer.wrap(body,3,2).getShort()&65535;
  return result==0||result==RINGING||result==IDLE||result==200||result==201||
          (result>=300&&result<=304)?result:-1;
 }
 public byte[] answer(byte[] body,long now){return answer(body,now,false,0);}
 // Windows 5.8 sends two UTF-8 labels separated by '/', and no labels at
 // all on STOP. These are display metadata only, never identity evidence.
 private static boolean pcLabels(byte[] bytes){
  if(bytes.length<5)return false;
  int split=-1;
  for(int i=3;i<bytes.length;i++){
   if((bytes[i]&255)<32||bytes[i]==127)return false;
   if(bytes[i]=='/'){if(split!=-1)return false;split=i;}
  }
  if(split<3)return false;
  try{
   StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes,3,bytes.length-3));
   return true;
  }catch(java.nio.charset.CharacterCodingException bad){return false;}
 }
 private synchronized byte[] answer(byte[] body,long now,boolean pcLane,long elapsed){
  if(!active()||body==null||body.length<3||body.length>512||body[1]!=0)return null;
  if(body[0]==2&&body.length==3&&(body[2]&128)!=0){
   return power(body[2]);
  }
  if(body[0]!=3)return null;
  int method=body[2];
  boolean compact=pcLane&&desktop()&&((method==STOP&&body.length==3)||(method==START&&pcLabels(body)));
  if(method==STATUS){if(body.length!=3)return null;}
  else if(compact){
   android.util.Log.i("TabletCenter",method==START?"LOCATE_PC_START":"LOCATE_PC_STOP");
  }
  else if(method==START||method==STOP){
   android.util.Log.i("TabletCenter",method==START?"LOCATE_START_PACKET":"LOCATE_STOP_PACKET");
   int end=body.length-13,separator=-1;
   if(end<5||body[end-1]!='/')return null;
   // Ignore the two display labels. They never select an authorized device.
   for(int i=3;i<end-1;i++){
    if((body[i]&255)<32||body[i]==127)return null;
    if(body[i]=='/'){if(separator!=-1)return null;separator=i;}
   }
   // OS4 BleView.A3 passes an empty device label on START. It is
   // presentation data, not an identity. Still require both separators,
   // valid UTF-8, the fresh timestamp, certified phone and explicit grant.
   boolean emptyDevice=host.phonePeer()&&method==START&&separator==end-2;
   if(separator<=3||separator>=end-2&&!emptyDevice)return null;
   try{StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body,3,end-4));}
   catch(java.nio.charset.CharacterCodingException bad){return null;}
   long time=0;
   for(int i=end;i<body.length;i++){
    if(body[i]<'0'||body[i]>'9')return null;
    time=time*10+(body[i]-'0');
   }
   if(time<=lastCommand||Math.abs(now-time)>30000)return null;
   lastCommand=time;
  }else return null;
  if(!active())return null;
  boolean allowed=host.allowsRing();
  int result=DENIED;
  if(allowed){
   // One cooldown per verified parent across parallel SDK children. A retry
   // can acknowledge an active tone but cannot extend or restart it.
   if(compact&&method==START&&LocateTone.cooldownSeconds(lastPcStart,elapsed)>0){
    result=host.ring(STATUS)==RINGING?0:DENIED;
   }else{
    result=host.ring(method);
    if(compact&&method==START&&result==0)lastPcStart=elapsed;
   }
  }
  if(method==START)android.util.Log.i("TabletCenter",!allowed?"LOCATE_NOT_GRANTED":
      result==0?"LOCATE_START_ACCEPTED":"LOCATE_START_DECLINED");
  else if(method==STOP)android.util.Log.i("TabletCenter","LOCATE_STOP_REQUEST");
  else android.util.Log.i("TabletCenter","LOCATE_STATUS_QUERY");
  return resultFrame(method,result);
 }
 private static byte[] resultFrame(int method,int result){
  return result>255?new byte[]{6,1,(byte)method,(byte)(result>>>8),(byte)result}
      :new byte[]{6,1,(byte)method,(byte)result};
 }
}
