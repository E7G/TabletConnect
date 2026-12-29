// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketTimeoutException;

/**
 * Receive-only PC display path. The negotiated MPT stream consists of
 * ordered KCP segments containing length-prefixed interleaved media.
 * No RTSP text or remote input can arrive over this socket.
 */
final class MptVideo implements AutoCloseable {
    // A source may stamp RTP in nonstandard units. Use only equality
    // to distinguish pictures. Time spent in our queue is monotonic.
    static final class Backlog {
        private int endings,latest;
        void add(boolean end,int stamp){
            if(end){latest=stamp;endings++;}
        }
        boolean take(boolean end,int stamp,long waitNs){
            if(end)endings--;
            return endings>0&&latest!=stamp&&(endings>=2||waitNs>=24_000_000L);
        }
        void reset(){endings=0;}
    }
    // Keep the ACK path independent of MediaCodec. A full queue applies
    // backpressure without throwing away compressed reference pictures.
    static final class Reader implements Runnable,AutoCloseable {
        private final ArrayDeque<byte[]> pending=new ArrayDeque<>();
        private final long[] times=new long[1024];
        private final Backlog backlog=new Backlog();
        private boolean behind;
        private int behindPackets;
        private int head,maxQueueMs;
        private volatile int depth;
        private final DatagramSocket socket;
        private final Thread worker;
        private final int session;
        private volatile boolean stopping;
        private volatile Exception failed;
        private int bytes,peak,full;
        private String report;
        Reader(DatagramSocket socket,int session)throws IOException{
            if(!socket.isConnected()||socket.getSoTimeout()<=0||socket.getSoTimeout()>100||
               session<=0||session>65535)throw new IOException("无效的 MPT 连接");
            this.socket=socket;this.session=session;
            worker=new Thread(this,"TabletConnect-MPT");
            worker.start();
        }
        private synchronized boolean enqueue(byte[] data,int n)throws InterruptedException{
            while(!stopping&&(pending.size()>=1024||bytes>2*1024*1024-n)){
                full++;wait();
            }
            if(stopping)return false;
            times[(head+pending.size())&1023]=System.nanoTime();
            backlog.add((data[1]&128)!=0,stamp(data));
            pending.addLast(Arrays.copyOf(data,n));
            depth=pending.size();
            peak=Math.max(peak,pending.size());
            bytes+=n;
            notifyAll();
            return true;
        }
        synchronized byte[] poll(boolean block)throws Exception{
            if(block&&pending.isEmpty()&&failed==null&&!stopping)wait(3);
            if(failed!=null)throw failed;
            byte[] data=pending.pollFirst();
            if(data!=null){
                long now=System.nanoTime();
                maxQueueMs=Math.max(maxQueueMs,(int)((now-times[head])/1_000_000L));
                behind=backlog.take((data[1]&128)!=0,stamp(data),now-times[head]);
                if(behind)behindPackets++;
                head=(head+1)&1023;
                bytes-=data.length;depth=pending.size();notifyAll();
            }
            return data;
        }
        private static int stamp(byte[] rtp){
            return (rtp[4]<<24)|((rtp[5]&255)<<16)|((rtp[6]&255)<<8)|(rtp[7]&255);
        }
        boolean catchingUp(){return behind;}
        synchronized void discard(){
            while(!pending.isEmpty())Arrays.fill(pending.removeFirst(),(byte)0);
            bytes=depth=head=0;backlog.reset();behind=false;notifyAll();
        }
        synchronized String takeStats(){
            String s=report;report=null;return s;
        }
        @Override public void run(){
            byte[] buf=new byte[65536];
            DatagramPacket packet=new DatagramPacket(buf,buf.length);
            long next=System.nanoTime()+2_000_000_000L;
            try(MptVideo video=new MptVideo(session,(b,n)->socket.send(new DatagramPacket(b,n)),this::enqueue)){
                video.batchAcks=true;
                while(!stopping){
                    packet.setLength(buf.length);
                    try{
                        socket.receive(packet);
                        video.downstream=depth;
                        if(!stopping)video.receive(buf,packet.getLength());
                    }
                    catch(SocketTimeoutException tick){
                        if(!stopping)video.idle(System.nanoTime());
                    }
                    long now=System.nanoTime();
                    video.flushDue(now);
                    if(now>=next){
                        synchronized(this){
                            report=video.takeStats()+"_H"+peak+"_Z"+full+"_E"+maxQueueMs+"_I"+behindPackets;
                            behindPackets=0;
                            peak=pending.size();full=maxQueueMs=0;
                        }
                        next=now+2_000_000_000L;
                    }
                }
            }catch(Exception e){
                if(!stopping)failed=e;
            }finally{
                Arrays.fill(buf,(byte)0);
                synchronized(this){notifyAll();}
            }
        }
        @Override public void close(){
            stopping=true;discard();
            worker.interrupt();
            try{worker.join(300);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        }
    }
    interface Ack {void send(byte[] bytes,int length)throws IOException;}
    interface Media {boolean packet(byte[] bytes,int length)throws Exception;}
    private static final int WINDOW=512, HEADER=24, MAX_SEGMENT=4096;
    private final int conv;
    private final Ack ack;
    private final Media media;
    private final byte[][] ring=new byte[WINDOW][];
    private final byte[] header=new byte[4],payload=new byte[65535];
    private final ByteBuffer replies=ByteBuffer.allocate(HEADER*48).order(ByteOrder.LITTLE_ENDIAN);
    boolean batchAcks;
    private boolean gapReported;
    private int lastUna,partialRepairs,maxSilentMs,silentGaps;
    private long previousArrival;
    private int highSn,highTs,reminders;
    private boolean haveHigh,reminded;
    private long lastReminder;
    private long flushAt;
    private int reports;
    private int next,queued,used,size,channel;
    private int seen,other,invalid,pushed,acked,reordered,replayed,outside,largest;
    private int downstream,maxGapMs,repairBursts,maxRepairReservation;
    private long gapStart;
    // Receive capacity and advertised credit serve different purposes.
    // Keep room for late repairs. Limit new bursts at the source even
    // when the decoder has not yet started consuming the previous burst.
    static int credit(int holesPending,int decoderDepth){
        int free=WINDOW-holesPending;
        int pressure=(holesPending+decoderDepth)/2;
        return Math.min(free,Math.max(32,80-pressure));
    }
    // Only aggregate transport counters; no data, identifiers or input.
    String takeStats(){
        String s="MPT_D"+seen+"_C"+other+"_X"+invalid+"_P"+pushed+"_A"+acked+
            "_R"+reordered+"_B"+replayed+"_W"+outside+"_Q"+queued+"_G"+largest+
            "_T"+maxGapMs+"_F"+reports;
        if(batchAcks)s+="_L"+partialRepairs+"_S"+maxSilentMs+"_J"+silentGaps+
            "_V"+repairBursts+"_K"+maxRepairReservation+"_N"+reminders;
        repairBursts=maxRepairReservation=0;
        reminders=0;
        partialRepairs=maxSilentMs=silentGaps=0;
        maxGapMs=reports=0;
        seen=other=invalid=pushed=acked=reordered=replayed=outside=largest=0;
        return s;
    }
    private boolean closed;

    MptVideo(int conv,Ack ack,Media media){
        if(conv<=0||conv>65535||ack==null||media==null)throw new IllegalArgumentException();
        this.conv=conv;this.ack=ack;this.media=media;
    }

    // Validate the entire datagram before changing the receive window.
    // Unknown control types or sessions cannot induce outgoing traffic.
    private boolean valid(ByteBuffer in){
        if(!in.hasRemaining())return false;
        while(in.hasRemaining()){
            if(in.remaining()<HEADER||in.getInt()!=conv)return false;
            int cmd=in.get()&255;
            in.position(in.position()+15);
            int len=in.getInt();
            if(len<0||len>MAX_SEGMENT||len>in.remaining())return false;
            if(cmd==81){if(len==0)return false;}
            else if(cmd<82||cmd>84||len!=0)return false;
            in.position(in.position()+len);
        }
        in.rewind();
        return true;
    }

    int receive(byte[] datagram,int length)throws Exception{
        if(closed)return 0;
        seen++;
        if(length<HEADER||length>65507||length>datagram.length){invalid++;return 0;}
        ByteBuffer in=ByteBuffer.wrap(datagram,0,length).order(ByteOrder.LITTLE_ENDIAN);
        if(in.getInt(0)!=conv){other++;return 0;}
        if(!valid(in)){invalid++;return 0;}
        if(batchAcks){
            // While a gap is pending, distinguish a completely silent
            // socket from packets arriving without the missing segment.
            // Includes local thread scheduling; not a measure of RF loss.
            long now=System.nanoTime();
            if(gapReported&&previousArrival!=0){
                int elapsed=(int)Math.min(60000L,(now-previousArrival)/1_000_000L);
                maxSilentMs=Math.max(maxSilentMs,elapsed);
                if(elapsed>=40)silentGaps++;
            }
            previousArrival=now;
        }
        while(in.hasRemaining()){
            in.getInt();
            int cmd=in.get()&255;
            in.get();in.getShort();
            int ts=in.getInt(),sn=in.getInt();
            in.getInt();
            int len=in.getInt();
            int delta=sn-next; // modular signed difference, bounded window
            if(cmd==81&&delta>=-WINDOW&&delta<WINDOW){
                pushed++;
                int slot=sn&(WINDOW-1);
                if(delta>=0&&ring[slot]==null){
                    if(delta!=0){reordered++;largest=Math.max(largest,delta);}
                    ring[slot]=Arrays.copyOfRange(datagram,in.position(),in.position()+len);
                    queued++;
                }else replayed++;
                respond(82,ts,sn);
            }else if(cmd==81)outside++;
            else if(cmd==83)respond(84,0,0);
            in.position(in.position()+len);
        }
        if(!batchAcks||downstream>=900)flush();
        else flushDue(System.nanoTime());
        int delivered=0;
        while(queued!=0){
            int slot=next&(WINDOW-1);
            byte[] bytes=ring[slot];
            if(bytes==null)break;
            ring[slot]=null;queued--;next++;
            try{delivered+=consume(bytes);}finally{Arrays.fill(bytes,(byte)0);}
        }
        if(queued==0)gapStart=0;
        else if(gapStart==0)gapStart=System.nanoTime();
        return delivered;
    }

    private void respond(int cmd,int ts,int sn)throws IOException{
        // The desktop runs fast retransmit once per received datagram.
        // Group a few ACKs so a reordered burst doesn't trigger one
        // retransmit pass per segment. Keep every timestamp and sequence.
        if(replies.remaining()<HEADER)flush();
        // UNA is the first not-yet-received segment. ACK contiguous
        // segments now, without waiting for the hardware decoder.
        int contiguous=0;
        while(contiguous<queued&&ring[(next+contiguous)&(WINDOW-1)]!=null)contiguous++;
        if(gapStart!=0){
            maxGapMs=Math.max(maxGapMs,(int)((System.nanoTime()-gapStart)/1_000_000L));
            if(contiguous!=0)gapStart=0;
        }
        int una=next+contiguous;
        boolean hole=contiguous<queued;
        // Advancing UNA reopens the desktop's send window. Do not hold
        // these updates until the last packet in a missing run arrives.
        boolean edge=hole!=gapReported||(hole&&una!=lastUna);
        if(edge)reminded=false;
        if(!hole)haveHigh=false;
        else if(cmd==82&&sn-una>0&&(!haveHigh||sn-highSn>=0)){
            highSn=sn;highTs=ts;haveHigh=true;
        }
        if(hole&&gapReported&&una!=lastUna)partialRepairs++;
        lastUna=una;
        gapReported=hole;
        if(replies.position()==0)flushAt=System.nanoTime()+(hole?4_000_000L:1_500_000L);
        // A repair can advance UNA by an entire window. Those buffered
        // segments are about to enter Reader.pending, but downstream was
        // sampled before this datagram and doesn't include them yet. Carry
        // their pressure through this ACK; don't delay UNA or the ACK.
        int holes=queued-contiguous;
        int released=Math.max(0,contiguous-1);
        int advertised=credit(holes,downstream+released);
        if(edge&&released>0){
            int reserved=credit(holes,downstream)-advertised;
            if(reserved>0){
                repairBursts++;
                maxRepairReservation=Math.max(maxRepairReservation,reserved);
            }
        }
        replies.putInt(conv).put((byte)cmd).put((byte)0).putShort((short)advertised)
            .putInt(ts).putInt(sn).putInt(una).putInt(0);
        if(cmd==82)acked++;
        if(batchAcks&&(edge||cmd==84||replies.position()>=batchBytes()))flush();
    }
    private int batchBytes(){return (gapReported?32:8)*HEADER;}
    // A lost feedback datagram can leave both ends waiting for the
    // sender's retransmit timeout. Repeat one real selective ACK, only
    // while that exact segment is still buffered above a missing prefix.
    // No synthetic timestamp, no extra credit and no idle keepalives.
    void idle(long now)throws IOException{
        if(closed)return;
        flush();
        int delta=highSn-next;
        if(!batchAcks||!gapReported||!haveHigh||reminded||queued==0||
           previousArrival==0||now-previousArrival<32_000_000L||
           (lastReminder!=0&&now-lastReminder<100_000_000L)||
           delta<=0||delta>=WINDOW||ring[highSn&(WINDOW-1)]==null||lastUna!=next)return;
        reminded=true;lastReminder=now;reminders++;
        replies.putInt(conv).put((byte)82).put((byte)0).putShort((short)credit(queued,downstream))
            .putInt(highTs).putInt(highSn).putInt(next).putInt(0);
        flush();
    }
    void flushDue(long now)throws IOException{
        if(replies.position()!=0&&(replies.position()>=batchBytes()||now>=flushAt))flush();
    }
    private void flush()throws IOException{
        if(replies.position()>0){ack.send(replies.array(),replies.position());reports++;}
        replies.clear();
    }
    private int consume(byte[] b)throws Exception{
        int pos=0,delivered=0;
        while(pos<b.length){
            if(used<4){
                header[used++]=b[pos++];
                if(used<4)continue;
                channel=header[1]&255;
                size=((header[2]&255)<<8)|(header[3]&255);
                if(header[0]!=36||channel>1||size<(channel==0?12:4))
                    throw new IOException("不支持的 MPT 媒体格式");
            }
            int n=Math.min(size+4-used,b.length-pos);
            System.arraycopy(b,pos,payload,used-4,n);
            used+=n;pos+=n;
            if(used==size+4){
                try{if(channel==0&&media.packet(payload,size))delivered++;}
                finally{Arrays.fill(payload,0,size,(byte)0);used=size=0;}
            }
        }
        return delivered;
    }
    @Override public void close(){
        closed=true;
        Arrays.fill(payload,(byte)0);
        Arrays.fill(header,(byte)0);
        Arrays.fill(replies.array(),(byte)0);
        for(byte[] bytes:ring)if(bytes!=null)Arrays.fill(bytes,(byte)0);
        Arrays.fill(ring,null);
    }
}
