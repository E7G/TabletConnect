// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/**
 * Page-owned MessageCenter grant. Passive by default. Only a separate
 * confirmation may change one subscription. No remote app list, click,
 * key exchange, notification access service or cloud methods.
 * The authenticated LAN parent (not a display name) owns the grant.
 */
public final class PhoneTopic implements AutoCloseable {
    private static final byte[] NAME=ContinuityText.NOTIFICATION_TOPIC.getBytes(StandardCharsets.US_ASCII);
    private final Object channel;
    // Opaque, local-only notification reference. Neither a peer identifier
    // nor an authorization to issue a command to the phone.
    public final String watchId=UUID.randomUUID().toString();
    private final String peer,app;
    private final long opened,wall;
    private static final long PAGE_MS=120_000L, WATCH_MS=900_000L;
    private long parkedAt=-1;
    private boolean closed,untilLock,announced;
    private int updates;
    // Receipt evidence is local to this grant, not evidence of a phone subscription.
    public synchronized void announced(Object parent,String verified,long now){
        if(live(parent,verified,now))announced=true;
    }
    public synchronized boolean announced(){return announced;}
    public synchronized int updates(){return updates;}
    public synchronized boolean untilLock(){return untilLock&&!closed;}
    public static final int MAX_APPS=8;
    public static final int MAX_KEYS=64;
    private static final class Bucket {
        final Map<ByteBuffer,Long> seen=new HashMap<>();
        int updates;
    }
    // Scope even identical notification keys to their selected package.
    // A busy application may fill its own quota, never another app's.
    private final Map<String,Bucket> apps=new LinkedHashMap<>();
    public static final class Tally {
        public final String packageName;
        public final int count,updates;
        private Tally(String name,Bucket bucket){
            packageName=name; count=bucket.seen.size(); updates=bucket.updates;
        }
    }
    public synchronized List<Tally> tallies(){
        List<Tally> out=new ArrayList<>(apps.size());
        apps.forEach((name,bucket)->out.add(new Tally(name,bucket)));
        return Collections.unmodifiableList(out);
    }
    public static boolean validApp(String name){
        return name!=null&&name.length()<=160&&name.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    }
    public PhoneTopic(Object channel,String peer,String app,long now,long wall){
        this(channel,peer,Collections.singletonList(app),true,now,wall);
    }
    // A passive selection cannot be upgraded into a subscription, even
    // when it contains just one package or before handoff to the watch.
    public static PhoneTopic passive(Object channel,String peer,List<String> selected,long now,long wall){
        return new PhoneTopic(channel,peer,selected,false,now,wall);
    }
    private PhoneTopic(Object channel,String peer,List<String> selected,boolean management,long now,long wall){
        if(channel==null||peer==null||!peer.matches("[a-fA-F0-9]{64}")||
           selected==null||selected.isEmpty()||selected.size()>MAX_APPS||now<0||wall<1)
            throw new IllegalArgumentException();
        for(String name:selected){
            if(!validApp(name)||apps.put(name,new Bucket())!=null)throw new IllegalArgumentException();
        }
        this.channel=channel;this.peer=peer;this.app=management?selected.get(0):null;
        opened=now;this.wall=wall;
    }
    static byte[] advertisement(boolean live){
        // This is topic availability, not a remote subscription or a grant.
        return live?bytes(14,concat(text(1,"notifi_trans"),text(2,"io.github.e7g.tabletconnect"),
            bytes(3,new byte[]{1}),number(4,1))):new byte[0];
    }
    public boolean owns(Object parent){return parent==channel;}
    private boolean expired(long now){
        long start=parkedAt<0?opened:parkedAt;
        return now<start||(!untilLock&&now-start>=(parkedAt<0?PAGE_MS:WATCH_MS));
    }
    public synchronized boolean live(Object parent,String verified,long now){
        if(parent!=channel)return false;
        if(!peer.equals(verified)||expired(now))close();
        return !closed;
    }
    // Only a deliberate action in the unlocked page transfers ownership.
    // No second extension, pending subscription or remote action is allowed.
    public synchronized boolean park(Object parent,String verified,long now){
        return park(parent,verified,now,false);
    }
    // Explicitly selected lifetime for this unlocked, visible notification.
    // Never persisted and cannot extend a previously handed-off watch.
    public synchronized boolean park(Object parent,String verified,long now,boolean untilLock){
        if(!live(parent,verified,now)||parkedAt>=0||pending!=null)return false;
        this.untilLock=untilLock;
        parkedAt=now;
        return true;
    }
    public synchronized long remaining(Object parent,String verified,long now){
        if(!live(parent,verified,now))return 0;
        if(untilLock)return Long.MAX_VALUE;
        return parkedAt<0?PAGE_MS-(now-opened):WATCH_MS-(now-parkedAt);
    }
    public synchronized List<Tally> review(String id,Object parent,String verified,long now,boolean unlocked){
        if(!unlocked || parkedAt<0 || !watchId.equals(id) || !live(parent,verified,now))
            return Collections.emptyList();
        return tallies();
    }
    public synchronized int count(){
        int total=0;
        for(Bucket b:apps.values())total+=b.seen.size();
        return total;
    }
    @Override public synchronized void close(){
        closed=true;apps.clear();updates=0;announced=false;pending=null;state=Status.IDLE;
    }

    public enum Action { SUBSCRIBE, UNSUBSCRIBE }
    public enum Status {
        IDLE, QUEUED, WAITING, SUBSCRIBED, UNSUBSCRIBED, SWITCH_OFF, PERMISSION,
        MISSING, DECLINED, NOT_SENT, UNKNOWN
    }
    private Action pending;
    private Status state=Status.IDLE;
    private long since;
    private void finish(Status result){pending=null;state=result;}
    private void expire(long now){
        if(pending==null)return;
        if(state==Status.QUEUED && (now<since||now-since>=3000L))finish(Status.NOT_SENT);
        else if(state==Status.WAITING && (now<since||now-since>=15000L))finish(Status.UNKNOWN);
    }
    public synchronized Status status(long now){
        if(expired(now))close();
        expire(now);return state;
    }
    public synchronized boolean confirm(Object parent,String verified,Action action,long now){
        if(app==null||action==null||!live(parent,verified,now)||parkedAt>=0||now-opened>=100_000L||pending!=null)return false;
        pending=action;since=now;state=Status.QUEUED;return true;
    }
    public interface Outbound { void send(byte[] frame)throws java.io.IOException; }
    // The link worker calls this after its local topic announcement, never
    // on discovery or from received commands. No retry or session migration.
    public synchronized void dispatch(Object parent,String verified,long now,Outbound out){
        if(app==null||!live(parent,verified,now)||status(now)!=Status.QUEUED)return;
        String method=pending==Action.SUBSCRIBE?"sub":"un_sub";
        // app has already passed the strict ASCII package-name grammar.
        byte[] json=("{\"className\":\"noti_trans\",\"methodName\":\""+method+
            "\",\"data\":{\"app_list\":[{\"packageName\":\""+app+"\"}]}}")
            .getBytes(StandardCharsets.US_ASCII);
        int n=json.length;
        byte[] length=n<127?new byte[]{(byte)n}:new byte[]{(byte)(128|(n&127)),(byte)(n>>>7)};
        byte[] frame=ContinuityText.frame(concat(new byte[]{0,-1,0,(byte)(3+NAME.length),
            0,2,(byte)NAME.length},NAME,new byte[]{-2,0x13,0},length,json));
        state=Status.WAITING;since=now;
        try{out.send(frame);}
        catch(java.io.IOException e){finish(Status.NOT_SENT);}
        finally{Arrays.fill(frame,(byte)0);Arrays.fill(json,(byte)0);}
    }
    private void callback(Post result,long now){
        expire(now);
        if(app==null||state!=Status.WAITING||pending!=result.action||result.code==null||
            result.pkg!=null&&!app.equals(result.pkg))return;
        // OS4 can return overall success with an individual app failure.
        // A generic success or a missing item is not evidence of enrollment.
        if(result.code==-1)finish(Status.SWITCH_OFF);
        else if(result.code==-2)finish(Status.PERMISSION);
        else if(result.code!=1)finish(Status.DECLINED);
        else if(result.pkg!=null&&result.item!=null){
            if(result.item==1)finish(pending==Action.SUBSCRIBE?Status.SUBSCRIBED:Status.UNSUBSCRIBED);
            else finish(result.item==-20001?Status.MISSING:Status.DECLINED);
        }
    }

    private static MessageDigest sha(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    private static boolean local(String target,String installation){
        if(target==null||target.length()!=64||installation==null||installation.isEmpty())return false;
        byte[] expected=sha().digest(installation.getBytes(StandardCharsets.UTF_8));
        for(int i=0;i<32;i++){
            int a=Character.digit(target.charAt(2*i),16),b=Character.digit(target.charAt(2*i+1),16);
            if(a<0||b<0||(a<<4|b)!=(expected[i]&255))return false;
        }
        return true;
    }
    public synchronized void receive(Object parent,String verified,String installation,byte[] data,long now){
        if(!live(parent,verified,now))return;
        try{
            ByteBuffer raw=ContinuityText.publication(data);
            if(raw==null||raw.get()!=0)return;
            boolean named=false;
            Post result=null;
            while(raw.hasRemaining()){
                int id=raw.get()&255,size=(raw.get()&255)>>>4;
                require(size<=(raw.remaining()-1));
                boolean zero=size==0||size==1&&raw.get(raw.position())==0;
                raw.position(raw.position()+size);
                int len=raw.get()&255;
                if(len>=128)len=(len&127)|((raw.get()&255)<<7);
                require(len<=raw.remaining());
                ByteBuffer part=raw.slice();part.limit(len);raw.position(raw.position()+len);
                if(id==255){
                    named=len==3+NAME.length&&part.get()==0&&part.get()==2&&part.get()==NAME.length;
                    if(named)for(byte v:NAME)if(part.get()!=v){named=false;break;}
                }else if(id==254&&named){
                    require(result==null&&zero&&len>0&&len<=16384);
                    result=new Post(part);
                    named=false;
                }else named=false;
            }
            if(result!=null&&result.action!=null){callback(result,now);return;}
            if(result==null||result.sensitive||result.id==null||!apps.containsKey(result.pkg)||
               !peer.equalsIgnoreCase(result.sender)||!local(result.target,installation)||
               result.time<wall-5000L||result.time>wall+(now-opened)+5000L)return;
            // Never refresh a grant or displace another app's counter.
            Bucket bucket=apps.get(result.pkg);
            Map<ByteBuffer,Long> seen=bucket.seen;
            Long previous=seen.get(result.id);
            if(previous==null){
                if(seen.size()<MAX_KEYS)seen.put(result.id,result.time);
            }else if(result.time>previous){
                // A later OS post time for the same key is an update, not a
                // second notification. Retries and reordering are ignored.
                seen.put(result.id,result.time);
                if(bucket.updates<999)bucket.updates++;
                if(updates<999)updates++;
            }
        }catch(IllegalArgumentException|java.nio.BufferUnderflowException ignored){
            // No payload, identity, field value or exception text in logs.
        }
    }
    private static void require(boolean ok){if(!ok)throw new IllegalArgumentException();}

    // Restricted Gson MessageEntity shape, not a general JSON deserializer.
    // Scan title/content in place. They are never turned into Java Strings.
    private static final class Post {
        final ByteBuffer in;
        String sender,target,pkg,kind,method;
        Action action;
        Long code,item;
        boolean message;
        ByteBuffer id;
        long time;
        boolean sensitive;
        Post(ByteBuffer in){
            this.in=in;
            object(0);
            ws();require(!in.hasRemaining());
            if(message)require("noti_post".equals(kind)&&"trans".equals(method));
            else{
                require("result".equals(method)&&code!=null);
                if("sub_callback".equals(kind))action=Action.SUBSCRIBE;
                else if("un_sub_callback".equals(kind))action=Action.UNSUBSCRIBE;
                else throw new IllegalArgumentException();
            }
        }
        void ws(){
            while(in.hasRemaining()){
                int c=in.get(in.position());
                if(c!=' '&&c!='\r'&&c!='\n'&&c!='\t')return;
                in.get();
            }
        }
        boolean eat(int c){
            ws();
            if(!in.hasRemaining()||in.get(in.position())!=c)return false;
            in.get();return true;
        }
        ByteBuffer string(boolean ascii){
            require(eat('"'));
            int start=in.position();
            while(true){
                int c=in.get()&255;
                if(c=='"'){
                    ByteBuffer b=in.duplicate();b.limit(in.position()-1);b.position(start);
                    return b.slice();
                }
                require(c>=32);
                if(ascii)require(c<127&&c!='\\');
                else if(c=='\\'){
                    int esc=in.get()&255;
                    if(esc=='u'){
                        for(int i=0;i<4;i++)require(Character.digit(in.get()&255,16)>=0);
                    }else require("\"\\/bfnrt".indexOf(esc)>=0);
                }else if(c>=128){
                    require(c>=0xc2&&c<=0xf4);
                    int next=in.get()&255;
                    require(next>=0x80&&next<=0xbf&&(c!=0xe0||next>=0xa0)&&(c!=0xed||next<0xa0)
                         &&(c!=0xf0||next>=0x90)&&(c!=0xf4||next<0x90));
                    if(c>=0xe0)require((in.get()&0xc0)==0x80);
                    if(c>=0xf0)require((in.get()&0xc0)==0x80);
                }
            }
        }
        String ascii(){
            ByteBuffer b=string(true);
            require(b.remaining()<=160);
            return StandardCharsets.US_ASCII.decode(b).toString();
        }
        long number(){
            ws();int at=in.position();
            if(eat('-'))require(in.hasRemaining()&&in.get(in.position())>='0'&&in.get(in.position())<='9');
            int start=in.position();
            while(in.hasRemaining()&&in.get(in.position())>='0'&&in.get(in.position())<='9')in.get();
            int digits=in.position()-start;
            require(digits>0&&digits<=19&&(digits==1||in.get(start)!='0'));
            ByteBuffer b=in.duplicate();b.limit(in.position());b.position(at);
            return Long.parseLong(StandardCharsets.US_ASCII.decode(b).toString());
        }
        boolean nil(){
            if(!eat('n'))return false;
            require(in.get()=='u'&&in.get()=='l'&&in.get()=='l');return true;
        }
        void object(int level){
            require(eat('{'));
            Set<String> keys=new HashSet<>();
            do{
                String key=ascii();require(keys.add(key)&&keys.size()<=16&&eat(':'));
                if(level==0){
                    switch(key){
                        case "className":kind=ascii();break;
                        case "methodName":method=ascii();break;
                        case "data":object(1);break;
                        default:throw new IllegalArgumentException();
                    }
                }else if(level==1){
                    if("message".equals(key)){require(keys.size()==1);message=true;object(2);}
                    else if("code".equals(key)){require(!message);code=number();}
                    else if("result".equals(key)){
                        require(!message);
                        if(!nil()){
                            require(eat('['));
                            if(!eat(']')){object(3);require(eat(']'));}
                        }
                    }else throw new IllegalArgumentException();
                }else if(level==3){
                    switch(key){
                        case "appInfo":object(4);break;
                        case "resultCode":item=number();break;
                        case "reason":if(!nil())string(false);break;
                        default:throw new IllegalArgumentException();
                    }
                }else if(level==4){
                    if("packageName".equals(key))pkg=ascii();
                    else if("firstInstallTime".equals(key))number();
                    else throw new IllegalArgumentException();
                }else switch(key){
                    case "packageName":pkg=ascii();break;
                    case "senderDeviceId":sender=ascii();break;
                    case "targetDeviceId":target=ascii();break;
                    case "notificationKey":{
                        ByteBuffer token=string(false);
                        require(token.hasRemaining()&&token.remaining()<=1024);
                        MessageDigest md=sha();md.update(token);id=ByteBuffer.wrap(md.digest());break;
                    }
                    case "timestamp":time=number();break;
                    case "notificationId":case "messageNumber":number();break;
                    case "verifyCode":if(!nil()&&string(false).hasRemaining())sensitive=true;break;
                    case "title":case "content":case "deviceName":case "category":case "focusParam":
                        if(!nil())string(false);break;
                    default:throw new IllegalArgumentException();
                }
            }while(eat(','));
            require(eat('}')&&(level!=0||keys.size()==3));
        }
    }
}
