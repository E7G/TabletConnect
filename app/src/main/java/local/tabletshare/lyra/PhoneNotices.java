// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import static local.tabletshare.lyra.MirrorRelay.read;

/**
 * Mirror CAST 10: ProtoNotification, 11: ProtoNotificationInteraction.
 * Receive-only. Instantiated per selected phone, never shared with the
 * general device channel. No notification access service or system history.
 */
public final class PhoneNotices {
    static final long TTL=60000L;
    static final int LIMIT=12;
    static final int POST=10, INTERACTION=11;
    private static final Pattern UNSAFE=Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    private static final Pattern SENSITIVE=Pattern.compile(
        "(?iu)验证码|动态码|校验码|口令|密码|passcode|one.time|verification|\\botp\\b|(?:\\p{Nd}[\\s-]?){4}");
    private final LinkedHashMap<ByteBuffer,Notice> active=new LinkedHashMap<>();
    // The phone can re-send a POST after a withdrawal. Keep only hashed
    // identifiers and ordering metadata, never the dismissed preview.
    private final LinkedHashMap<ByteBuffer,Removal> removed=new LinkedHashMap<>();
    private static final class Removal {
        final long when,at;
        Removal(long when,long at){this.when=when;this.at=at;}
    }
    private Object grant;
    private boolean preview;

    public static final class Notice {
        public final String app,title,text;
        private final ByteBuffer group;
        private final long seen,when;
        private Notice(Fields f,long now){
            app=f.app; title=f.title; text=f.text; group=f.group; seen=now;when=f.when;
        }
        private boolean matches(Fields f){
            return when==f.when&&Objects.equals(group,f.group)&&app.equals(f.app)
                    &&title.equals(f.title)&&text.equals(f.text);
        }
    }
    PhoneNotices() {}
    synchronized void configure(boolean enabled,boolean details){
        active.clear();removed.clear();
        grant=enabled?new Object():null;
        preview=enabled&&details;
    }
    synchronized Object scope(){return grant;}
    private void expire(long now){
        active.values().removeIf(n->now<n.seen||now-n.seen>=TTL);
        removed.values().removeIf(r->now<r.at||now-r.at>=TTL);
    }
    private void withdraw(ByteBuffer id,long now){
        Notice old=active.remove(id);
        if(old==null)return;
        removed.put(id,new Removal(old.when,now));
        if(removed.size()>64)removed.remove(removed.keySet().iterator().next());
    }
    // Only the displayed object can be dismissed: an update that raced
    // the tap must not be dismissed instead. No interaction is sent back.
    synchronized boolean dismiss(Notice item,long now){
        if(grant==null||item==null||now<0)return false;
        expire(now);
        ByteBuffer hit=null;
        for(Map.Entry<ByteBuffer,Notice> e:active.entrySet())if(e.getValue()==item){hit=e.getKey();break;}
        if(hit==null)return false;
        withdraw(hit,now);return true;
    }
    synchronized void dismissAll(long now){
        if(grant==null||now<0)return;
        expire(now);
        for(ByteBuffer id:new ArrayList<>(active.keySet()))withdraw(id,now);
        grant=new Object(); // do not admit pre-clear fragments
    }
    synchronized List<Notice> snapshot(long now){
        expire(now);
        List<Notice> items=new ArrayList<>(active.values());
        Collections.reverse(items);
        return items;
    }
    synchronized void accept(Object scope,int type,byte[] body,long now){
        if(grant==null||scope!=grant||now<0||body==null||body.length==0||
           (type!=POST&&type!=INTERACTION)||body.length>(type==POST?1048576:16384))return;
        expire(now);
        Fields f=new Fields();
        try{ f.parse(body,type==POST,preview); }
        catch(IllegalArgumentException malformed){return;}
        if(type==INTERACTION){
            // Never execute clicks, replies, buttons, intents or new-screen requests.
            if(f.action==2&&f.id!=null)withdraw(f.id,now);
            if(f.action==3&&f.group!=null){
                for(ByteBuffer id:new ArrayList<>(active.keySet()))
                    if(f.group.equals(active.get(id).group))withdraw(id,now);
            }
            if(f.action==4&&f.id==null&&f.group==null)
                for(ByteBuffer id:new ArrayList<>(active.keySet()))withdraw(id,now);
            return;
        }
        if(f.id==null)return;
        Removal gone=removed.get(f.id);
        if(gone!=null&&f.when<=gone.when)return;
        Notice old=active.get(f.id);
        if(old!=null&&f.when<old.when)return;
        if(f.hide||f.app.isBlank()||SENSITIVE.matcher(f.app).find()){
            active.remove(f.id);return;
        }
        if(preview&&SENSITIVE.matcher(f.title+" "+f.text).find()){
            f.title="";f.text="";
        }
        if(old!=null&&old.matches(f))return; // duplicate must not renew the 60 s lifetime
        removed.remove(f.id);
        active.remove(f.id);
        active.put(f.id,new Notice(f,now));
        if(active.size()>LIMIT)active.remove(active.keySet().iterator().next());
    }
    private static final class Fields {
        ByteBuffer id,group;
        String app="",title="",text="";
        long action=-1,when;
        boolean hide;
        int seen;
        void unique(int field,boolean ok){
            int mask=1<<field;
            if(!ok||(seen&mask)!=0)throw new IllegalArgumentException();
            seen|=mask;
        }
        void parse(byte[] data,boolean post,boolean preview){
            int[] pos={0};
            int count=0;
            while(pos[0]<data.length){
                long key=read(data,pos);
                if(key<8||key>0xffffffffL||++count>256)throw new IllegalArgumentException();
                int tag=(int)(key>>>3),wire=(int)(key&7);
                if(post){
                    if(tag==1||tag==3||tag==6||tag==7||tag==15||tag==18)unique(tag,wire==2);
                    if(tag==4||tag==17)unique(tag,wire==0);
                }else{
                    if(tag==1)unique(tag,wire==0);
                    if(tag==2||tag==5)unique(tag,wire==2);
                }
                if(wire==0){
                    long n=read(data,pos);
                    if(post&&tag==4){
                        if(n<0)throw new IllegalArgumentException();
                        when=n; // relative ordering only, never sets local expiry
                    }
                    if(post&&tag==17&&n!=0)hide=true; // verification-code or unknown relay style
                    if(!post&&tag==1)action=n;
                    continue;
                }
                if(wire!=1&&wire!=2&&wire!=5)throw new IllegalArgumentException();
                long length=wire==2?read(data,pos):wire==1?8:4;
                int i=pos[0];
                if(length<0||length>data.length-i)throw new IllegalArgumentException();
                int size=(int)length;
                pos[0]+=size;
                if(tag==(post?1:2))id=token(data,i,size);
                else if(tag==(post?15:5))group=token(data,i,size);
                else if(post&&tag==3)app=label(data,i,size,160);
                else if(post&&tag==18&&size!=0)hide=true;
                // Do not decode titles or text before the entire message is checked.
                else if(post&&preview&&tag==6){titleAt=i;titleSize=size;}
                else if(post&&preview&&tag==7){textAt=i;textSize=size;}
            }
            if(post&&preview&&!hide&&id!=null){
                title=label(data,titleAt,titleSize,240);
                text=label(data,textAt,textSize,640);
            }
        }
        int titleAt,titleSize,textAt,textSize;
    }
    private static ByteBuffer token(byte[] data,int i,int size){
        if(size==0)return null;
        if(size>1024)throw new IllegalArgumentException();
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            digest.update(data,i,size);
            return ByteBuffer.wrap(digest.digest()).asReadOnlyBuffer();
        }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    private static String label(byte[] data,int i,int size,int limit){
        if(size==0||size>limit)return "";
        try{
            String s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data,i,size)).toString();
            return UNSAFE.matcher(s).find()?"":s.trim();
        }catch(CharacterCodingException bad){return "";}
    }
}
