// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.IOException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypted WFD transport subset. Interop reference: HyperClix wfd/handlers.rs
 * and camera_ts.rs (MIT). The latter describes protected video, not proof that
 * any given desktop source offers this format. No unprotected fallback.
 * The factory PC direct-display uses a separate standard MPEG-TS profile
 * selected before negotiation, never inferred from a failed protected frame.
 * One video PID, one Annex B access unit per PES, private IV and CBC blocks.
 */
final class ProtectedAvc implements AutoCloseable {
    interface Output {
        void accessUnit(byte[] data) throws Exception;
        void needIdr() throws Exception;
    }

    private final Output sink;
    private final byte[] key;
    private final boolean pcDirect;
    static ProtectedAvc pcDirect(Output sink) { return new ProtectedAvc(sink); }
    private ProtectedAvc(Output sink) {
        this.sink=sink;
        this.key=new byte[0];
        this.pcDirect=true;
        ahead=new byte[128][];
        arrived=new long[ahead.length];
    }
    private byte[] pending = new byte[65536];
    private int size, expected, pid = -1, continuity = -1, sequence = -1;
    private boolean closed;
    private long ssrc = -1;
    private static final int LIMIT = 4 * 1024 * 1024;
    // An in-order stream goes straight into the PES assembler. Buffer only
    // TS payloads that have jumped over a packet, per screen.
    static final long HOLD_NS=20_000_000L;
    private byte[][] ahead;
    private long[] arrived;
    private boolean[] pictureEnds;
    private int markedLarge,unmarkedLarge;
    // Only the desktop's negotiated MPT packetizer puts M on the
    // last RTP fragment of a TS access unit. Plain MP2T does not.
    void mptBoundaries(){
        if(!pcDirect||closed||feedback!=null||sequence>=0||pictureEnds!=null)throw new IllegalStateException();
        pictureEnds=new boolean[ahead.length];
    }
    private void endPicture(boolean marked)throws Exception{
        // A zero PES length is emitted on 16-bit length overflow.
        // Never override an explicit length or commit a short fragment.
        if(marked&&expected==0&&size>=65536+6){
            markedLarge++;
            finish();
        }
    }
    private int bufferedBytes;
    private long burstSince;
    private boolean burst;
    private int cursor=-1;
    private int rtpGaps,tsGaps;
    private int missing,maxRun,malformed,foreign,late;
    String takePacketStats(){
        String s="_D"+missing+"_G"+maxRun+"_X"+malformed+"_V"+foreign+"_A"+late;
        if(pictureEnds!=null)s+="_M"+markedLarge+"_W"+unmarkedLarge;
        markedLarge=unmarkedLarge=0;
        missing=maxRun=malformed=foreign=late=0;
        return s;
    }
    private void gap(int delta)throws Exception{
        rtpGaps++;
        missing+=delta-1;
        maxRun=Math.max(maxRun,delta-1);
        loss();
    }
    private boolean malformed(){malformed++;return false;}
    interface Feedback {void send(byte[] report);}
    private Feedback feedback;
    private int localSource;
    private long requestAt;
    private int requested=-1, sentReports, recovered;
    void feedback(int receiver, Feedback handler){
        if(!pcDirect||closed||sequence>=0||feedback!=null||pictureEnds!=null||handler==null)throw new IllegalStateException();
        localSource=receiver;feedback=handler;
        // PC IDR loss can span 149-212 packets. Only widen the ring if
        // this session actually negotiated a feedback endpoint.
        ahead=new byte[512][];
        arrived=new long[ahead.length];
    }
    private void ask(int distance,long now){
        if(feedback==null||distance<2||now<requestAt)return;
        // Sweep the contiguous hole with paced PID/BLP groups. Retrying
        // the same first 17 forever starves the tail of a large IDR.
        int offset=cursor<0?1:(cursor-sequence)&65535;
        if(offset==0||offset>=distance)offset=1;
        int count=Math.min(distance-offset,17);
        int first=(sequence+offset)&65535;
        byte[] report=java.nio.ByteBuffer.allocate(16).putShort((short)0x81cd)
            .putShort((short)3).putInt(localSource).putInt((int)ssrc)
            .putShort((short)first).putShort((short)((1<<(count-1))-1)).array();
        feedback.send(report);
        requested=first;
        cursor=(first+count)&65535;
        requestAt=now+(distance>18?6_000_000L:12_000_000L);
        sentReports++;
    }
    String takeGaps(){
        String counts="_R"+rtpGaps+"_T"+tsGaps+"_N"+sentReports+"_F"+recovered;
        rtpGaps=tsGaps=sentReports=recovered=0;
        return counts;
    }
    private int queued;

    ProtectedAvc(byte[] material, Output sink) {
        if (material.length < 32) throw new IllegalArgumentException();
        this.pcDirect=false;
        ahead=new byte[16][];
        arrived=new long[ahead.length];
        this.key = Arrays.copyOf(material, 16);
        this.sink = sink;
    }

    private static int word(byte[] b, int i) {
        return (b[i] & 255) << 8 | (b[i+1] & 255);
    }

    private void reset() {
        if(pcDirect)Arrays.fill(pending,0,size,(byte)0);
        size = expected = 0;
        continuity = -1;
    }

    void pcFormatChanged() throws IOException {
        if(!pcDirect||closed)throw new IOException("显示连接不支持切换");
        // Never finish a PES or release a reordered packet from the old
        // resolution into the replacement codec. Retain the pinned SSRC.
        reset();
        if(pictureEnds!=null)Arrays.fill(pictureEnds,false);
        for(int i=0;i<ahead.length;i++){
            if(ahead[i]!=null)Arrays.fill(ahead[i],(byte)0);
            ahead[i]=null;arrived[i]=0;
        }
        queued=bufferedBytes=0;sequence=-1;pid=-1;requested=cursor=-1;requestAt=0;burst=false;
    }

    private void loss() throws Exception {
        reset();
        sink.needIdr();
    }

    boolean packet(byte[] b,int length)throws Exception{
        return packet(b,length,System.nanoTime());
    }

    boolean packet(byte[] b, int length,long now) throws Exception {
        if (closed || length < 12 || length > 65507 || length > b.length || (b[0] & 192) != 128) return malformed();
        int p = 12 + 4 * (b[0] & 15);
        if ((b[0] & 16) != 0) {
            if (p + 4 > length) return malformed();
            p += 4 + 4 * word(b,p+2);
        }
        if ((b[0] & 32) != 0) {
            int n = b[length-1] & 255;
            if (n == 0) return malformed();
            length -= n;
        }
        if (p >= length || (length-p)%188 != 0 || b[p] != 0x47) return malformed();
        long stream = ((long)word(b,8) << 16) | word(b,10);
        if (ssrc != -1 && stream != ssrc) {foreign++;return false;}
        ssrc = stream;
        boolean marked=pictureEnds!=null&&(b[1]&255)==(128|33);
        int seq = word(b,2);
        if(seq==requested){recovered++;requested=-1;}
        if (sequence >= 0) {
            int delta = (seq-sequence) & 65535;
            if (delta == 0 || delta >= 32768) {late++;return false;}
            while(delta>ahead.length && queued>0){
                drainAhead(now,true);
                delta=(seq-sequence)&65535;
            }
            if(delta>ahead.length)gap(delta);
            else if(delta>1){
                int slot=seq&(ahead.length-1);
                if(ahead[slot]!=null){late++;return false;}
                if(bufferedBytes>LIMIT-(length-p))throw new IOException("视频重排缓冲已满");
                ahead[slot]=Arrays.copyOfRange(b,p,length);
                if(pictureEnds!=null)pictureEnds[slot]=marked;
                bufferedBytes+=length-p;
                arrived[slot]=now;
                queued++;
                if(queued==1){
                    cursor=-1;
                    if(feedback!=null&&delta>18){burst=true;burstSince=now;}
                    ask(delta,now);
                }
                return true;
            }
        }
        sequence=seq;
        for(;p<length;p+=188)transport(b,p);
        endPicture(marked);
        drainAhead(now,false);
        return true;
    }

    // Advance even if the delayed packet and all subsequent datagrams vanish.
    // Deadlines are based on arrival time, not extended by repeated packets.
    void expire(long now)throws Exception{drainAhead(now,false);}

    private void drainAhead(long now,boolean force)throws Exception{
        while(queued!=0){
            int delta=1;
            while(delta<=ahead.length && ahead[(sequence+delta)&(ahead.length-1)]==null)delta++;
            if(delta>ahead.length)throw new IOException("视频排序状态不一致");
            if(delta>1){
                // Absolute deadline: partial repairs cannot extend the hold.
                if(feedback!=null&&delta>18&&!burst){
                    burst=true;
                    burstSince=arrived[(sequence+delta)&(ahead.length-1)];
                }
                boolean expired=force;
                long hold=feedback==null?HOLD_NS:(burst?160_000_000L:50_000_000L);
                if(burst&&now-burstSince>=hold)expired=true;
                for(int i=0;!expired&&i<ahead.length;i++)
                    expired=ahead[i]!=null && now-arrived[i]>=hold;
                if(!expired){ask(delta,now);return;}
                gap(delta);
            }
            force=false;
            sequence=(sequence+delta)&65535;
            int slot=sequence&(ahead.length-1);
            byte[] payload=ahead[slot];
            ahead[slot]=null;queued--;
            bufferedBytes-=payload.length;
            if(queued==0||delta>1)burst=false;
            try{
                for(int i=0;i<payload.length;i+=188)transport(payload,i);
                if(pictureEnds!=null){
                    endPicture(pictureEnds[slot]);
                    pictureEnds[slot]=false;
                }
            }finally{Arrays.fill(payload,(byte)0);}
        }
    }

    private void transport(byte[] b, int p) throws Exception {
        if (b[p] != 0x47) { loss(); return; }
        int id = word(b,p+1) & 8191;
        if (id == 0 || id == 8191 || (pid >= 0 && id != pid)) return;
        int f = b[p+3] & 255, end = p+188;
        if ((b[p+1]&128)!=0 || (f&192)!=0 || (f&48)==0) { loss(); return; }
        if ((f&16)==0) return;
        boolean start = (b[p+1]&64)!=0;
        int i = p + 4;
        if ((f&32)!=0) i += 1 + (b[i]&255);
        if (i >= end) { loss(); return; }
        int counter = f&15;
        if (continuity >= 0) {
            if (counter == continuity) return;
            if (counter != ((continuity+1)&15)) {tsGaps++;loss();}
        }
        if (start) {
            if (size != 0) {
                if (expected == 0) {
                    if(pictureEnds!=null&&size>=65536+6)unmarkedLarge++;
                    finish();
                }
                else loss();
            }
            if (end-i < 6 || b[i]!=0 || b[i+1]!=0 || b[i+2]!=1 || (b[i+3]&240)!=224) return;
            pid = id;
            int length = word(b,i+4);
            expected = length == 0 ? 0 : length+6;
        } else if (size == 0) return;
        continuity = counter;
        int n = end-i;
        if (expected != 0) n = Math.min(n,expected-size);
        if (size+n > LIMIT) throw new IOException("视频帧过大");
        if (size+n > pending.length) pending = Arrays.copyOf(pending,pending.length*2);
        System.arraycopy(b,i,pending,size,n);
        size += n;
        if (size == expected) finish();
    }

    private void finish() throws Exception {
        int length = size;
        size = expected = 0;
        if (length < 9) { loss(); return; }
        int end = 9 + (pending[8]&255);
        int flags = pending[7]&255;
        if(pcDirect){
            // Standard PES only. Refuse scrambled data and private extensions.
            if((pending[6]&0xf0)!=0x80 || (flags&1)!=0 || end+4>=length ||
               pending[end]!=0 || pending[end+1]!=0 ||
               !(pending[end+2]==1 || (pending[end+2]==0 && pending[end+3]==1)))
                throw new IOException("电脑未提供标准 AVC 视频");
            byte[] unit=Arrays.copyOfRange(pending,end,length);
            try{sink.accessUnit(unit);}
            finally{Arrays.fill(unit,(byte)0);Arrays.fill(pending,0,length,(byte)0);}
            return;
        }
        int iv = 9 + ((flags>>6)==3 ? 10 : (flags>>6)==2 ? 5 : 0);
        if ((flags&32)!=0) iv += 6;
        if ((flags&16)!=0) iv += 3;
        if ((flags&8)!=0) iv++;
        if ((flags&4)!=0) iv++;
        if ((flags&2)!=0) iv+=2;
        if (end > length || (flags&1)==0 || iv+17>end || (pending[iv]&128)==0)
            throw new IOException("未收到支持的加密视频格式");
        int blockBytes = (length-end)&~15;
        if (blockBytes == 0) return;
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new IvParameterSpec(pending,iv+1,16));
        byte[] clear = new byte[length-end];
        try {
            cipher.doFinal(pending,end,blockBytes,clear,0);
            System.arraycopy(pending,end+blockBytes,clear,blockBytes,clear.length-blockBytes);
            if (clear[0]!=0 || clear[1]!=0 || !(clear[2]==1 || (clear[2]==0 && clear[3]==1)))
                throw new IOException("加密视频不是支持的 AVC 码流");
            sink.accessUnit(clear);
        } finally { Arrays.fill(clear,(byte)0); }
    }

    @Override public void close() {
        closed = true;
        Arrays.fill(key,(byte)0);
        Arrays.fill(pending,(byte)0);
        for(byte[] b:ahead)if(b!=null)Arrays.fill(b,(byte)0);
        Arrays.fill(ahead,null);queued=bufferedBytes=0;
        reset();
    }
}
