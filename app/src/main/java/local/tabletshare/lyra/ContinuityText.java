// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static local.tabletshare.lyra.LyraProtocol.*;

/** MessageCenter module 1, universalClipboard topic 2. Plain UTF-8 only.
 * Wire reference: HyperClix (MIT), hyperclix-proto/messages/clipboard.rs.
 * Never interpret file offers or incomplete previews as clipboard text. */
public final class ContinuityText {
    private ContinuityText() {}
    public static final int LIMIT = 2047;
    // The OS clipboard is text/plain, but the Lyra topic uses text/universal.
    private static final int PLAIN = 236;
    private static final byte[] TOPIC = "topic.name:universalClipboard".getBytes(StandardCharsets.US_ASCII);
    static final String NOTIFICATION_TOPIC = "topic.name:notifi_trans";
    private static final byte[] NOTICE = NOTIFICATION_TOPIC.getBytes(StandardCharsets.US_ASCII);

    /** Capability only. A live, verified route and a separate user grant are required. */
    public static boolean supportsPeer(int type){
        return type==1 || type==2 || type==4 || type==14 || type==21;
    }

    /** Caller serializes allocation and send. The preference holds only a number.
     * One local copy is one publication even when several opted-in peers receive it. */
    public static final class Publications {
        private long stamp, allocatedAt;
        private int allocated=-1;
        public int reserve(long sourceStamp,long elapsed,int previous,java.util.function.IntConsumer save) {
            if(sourceStamp<0||elapsed<0)throw new IllegalArgumentException();
            if(sourceStamp>0 && allocated>=0 && elapsed>=allocatedAt &&
                    elapsed-allocatedAt<PcTextWindow.MAX_PENDING_MS){
                if(sourceStamp==stamp)return allocated;
                if(sourceStamp<stamp)return -1; // late callback after a newer local copy
            }
            int next=previous>=0 && previous<126 ? previous+1 : 0;
            save.accept(next);
            if(sourceStamp>0){
                stamp=sourceStamp;
                allocatedAt=elapsed;
                allocated=next;
            }
            return next;
        }
    }

    public static boolean canShare(String value) {
        return value!=null && !value.isEmpty() && value.length()<=LIMIT && value.indexOf('\0')<0 &&
            StandardCharsets.UTF_8.newEncoder().canEncode(value) && value.getBytes(StandardCharsets.UTF_8).length<=LIMIT;
    }
    public static byte[] encode(int seq,String value) {
        if(seq<0 || seq>126 || value==null || value.isEmpty() || value.length()>LIMIT
                || value.indexOf('\0')>=0) throw new IllegalArgumentException("bad clipboard");
        byte[] t=value.getBytes(StandardCharsets.UTF_8);
        if(t.length>LIMIT || !value.equals(new String(t,StandardCharsets.UTF_8)))
            throw new IllegalArgumentException("bad text");
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(0); out.write(2); out.write(0x20|(seq&15));
        out.write(seq<<1); out.write(PLAIN);
        if(t.length<127)out.write(t.length);
        else {out.write(0x80|(t.length&127));out.write(t.length>>>7);}
        out.write(t,0,t.length);
        return frame(out.toByteArray());
    }
    /** Restricted to the generated test vector; never report the payload. */
    public static String testStatus(byte[] data) {
        if(data==null||data.length<4||data.length>32768)return "";
        try {
            Object body=fields(Arrays.copyOfRange(data,1,data.length)).get(8);
            if(!(body instanceof byte[]))return "";
            Object value=fields((byte[])body).get(1);
            if(!(value instanceof byte[]))return "";
            byte[] raw=(byte[])value;
            if(raw.length!=27 || raw[1]!=2 || raw[5]!=21)return "";
            byte[] prefix="TC-OSS-CHECK-".getBytes(StandardCharsets.US_ASCII);
            for(int i=0;i<prefix.length;i++)if(raw[6+i]!=prefix[i])return "";
            return "收到测试帧 · 类型 "+(raw[4]&255)+" · 标记 "+(raw[3]&1);
        } catch(IllegalArgumentException ignored){return "";}
    }
    static byte[] frame(byte[] raw) {
        return concat(new byte[]{1},number(1,4),bytes(8,bytes(1,raw)));
    }
    public static final class Item {
        public final int sequence;
        public final String text;
        public final int files, imageCode;
        Item(int seq,String text){this(seq,text,0,-1);}
        private Item(int seq,String text,int files,int mime){
            this.sequence=seq;this.text=text;this.files=files;
            this.imageCode=files==1&&ClipImage.advertised(mime)?mime:-1;
        }
    }
    public static Item decode(byte[] data) {return decode(data,false);}
    /** In receive-file mode only read the topic header, never decode clipboard text. */
    public static Item fileNotice(byte[] data){return decode(data,true);}
    // A foreground file picker and the reminder must agree about change.
    // Only an unrelated notification preserves a selection. A malformed
    // replacement invalidates it synchronously, before the UI thread runs.
    public static Item fileUpdate(byte[] data){
        Item next=fileNotice(data);
        if(next!=null||notificationOnly(data))return next;
        return new Item(-4,"");
    }
    public static int fileSequence(byte[] data){
        Item marker=decode(data,true);
        return marker==null?-1:marker.sequence;
    }
    // Only slice the envelope. A peer can include a complete text preview in
    // the extension even when we only want a file notice; never copy that
    // payload into an intermediate byte array or convert it to a String.
    private static long varint(ByteBuffer b){
        long n=0;
        for(int i=0;i<64;i+=7){
            int v=b.get()&255;
            if(i==63 && v>1)throw new IllegalArgumentException();
            n|=(long)(v&127)<<i;
            if(v<128)return n;
        }
        throw new IllegalArgumentException();
    }
    private static ByteBuffer field(ByteBuffer b,int target,boolean envelope){
        ByteBuffer result=null;
        boolean kind=false;
        while(b.hasRemaining()){
            long tag=varint(b);
            if(tag<=0||tag>0xffffffffL)throw new IllegalArgumentException();
            int field=(int)(tag>>>3),wire=(int)(tag&7);
            if(field==0||field==target&&wire!=2)throw new IllegalArgumentException();
            if(envelope && field==1){
                if(kind||wire!=0||varint(b)!=4)return null;
                kind=true;
            }else if(wire==0)varint(b);
            else {
                if(wire!=1&&wire!=2&&wire!=5)throw new IllegalArgumentException();
                long len=wire==2?varint(b):wire==1?8:4;
                if(len<0||len>b.remaining())throw new IllegalArgumentException();
                if(field==target){
                    if(result!=null)throw new IllegalArgumentException();
                    result=b.slice();
                    result.limit((int)len);
                }
                b.position(b.position()+(int)len);
            }
        }
        return !envelope||kind?result:null;
    }
    // MessageCenter module, publication kind, then the sole topic payload.
    // Expose a view only: consumers must match their own topic before decoding.
    static ByteBuffer publication(byte[] data) {
        if(data==null||data.length<3||data[0]!=1||data.length>32768)return null;
        ByteBuffer env=field(ByteBuffer.wrap(data,1,data.length-1),8,true);
        return env==null?null:field(env,1,false);
    }
    private static boolean topic(ByteBuffer ext,byte[] name) {
        if(ext.remaining()!=name.length+3 || ext.get()!=0 || ext.get()!=2 || ext.get()!=name.length)return false;
        for(byte v:name)if(ext.get()!=v)return false;
        return true;
    }
    // Phone notices share the MessageCenter connection. Ignore only an
    // unambiguous standalone notification, never an invalid or mixed update.
    // Inspect framing only: do not decode or retain the notification body.
    static boolean notificationOnly(byte[] data){
        try {
            ByteBuffer b=publication(data);
            if(b==null||b.get()!=0||b.get()!=-1||((b.get()&255)>>>4)!=0)return false;
            int label=b.get()&255;
            if(label!=NOTICE.length+3||label>b.remaining())return false;
            ByteBuffer name=b.slice();name.limit(label);
            b.position(b.position()+label);
            if(!topic(name,NOTICE)||b.get()!=-2)return false;
            int base=(b.get()&255)>>>4;
            if(base>1||base==1&&b.get()!=0)return false;
            int length=b.get()&255;
            if(length>=128)length=(length&127)|((b.get()&255)<<7);
            return length>0&&length<=16384&&length==b.remaining();
        }catch(java.nio.BufferUnderflowException|IllegalArgumentException ignored){return false;}
    }
    private static Item decode(byte[] data,boolean fileOnly) {
        try {
            ByteBuffer b=publication(data);
            if(b==null)return null;
            if(b.get()!=0)return null;
            boolean named=false;
            Item result=null;
            while(b.hasRemaining()){
                int id=b.get()&255, flags=b.get()&255;
                byte[] base=new byte[flags>>>4];b.get(base);
                int n=b.get()&255;
                if(n>=128)n=(n&127)|((b.get()&255)<<7);
                if(n>b.remaining())return null;
                ByteBuffer ext=b.slice();ext.limit(n);b.position(b.position()+n);
                if(id==255){
                    named=topic(ext,TOPIC);
                    continue;
                }
                boolean clipboard=id==2 || id==254&&named;
                named=false;
                if(!clipboard)continue;
                if(fileOnly) {
                    // One publication has a sequence byte and up to seven MIME
                    // codes. Never interpret mixed text/file publications as a batch.
                    if(base.length<2||base.length>8||result!=null)return new Item(-3,"");
                    for(int i=1;i<base.length;i++){
                        int mime=base[i]&255;
                        if(mime==PLAIN||mime==237||mime==239)
                            return new Item(base.length==2?-2:-3,"");
                    }
                    result=new Item((base[0]&255)>>>1,"",base.length-1,base[1]&255);continue;
                }
                if(result!=null || base.length!=2 || (base[0]&1)!=0 || (base[1]&255)!=PLAIN || n==0 || n>LIMIT)return null;
                String text=StandardCharsets.UTF_8.newDecoder().decode(ext).toString();
                if(text.indexOf('\0')>=0)return null;
                result=new Item((base[0]&255)>>>1,text);
            }
            return result;
        }catch(java.nio.BufferUnderflowException|IllegalArgumentException|CharacterCodingException ignored){
            return null;
        }
    }
}
