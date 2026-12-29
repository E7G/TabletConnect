// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import android.view.Surface;
import java.io.*;
import java.net.*;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/** One bounded, LAN-only WFD session per verified screen. No discovery,
 * media recording, microphone, additional authentication or P2P negotiation. */
final class WfdReceiver implements Runnable, AutoCloseable {
    private static void mark(String stage){android.util.Log.i("TabletWfd",stage);}
    interface Events {
        void connected();
        void firstFrame();
        void ended(String status);
    }
    private final InetAddress local,peer;
    private final int port;
    private final byte[] key;
    private final boolean pcDirect;
    private final Events events;
    private final SurfaceAvc decoder;
    private final Socket control=new Socket();
    static final class Output {
        final Surface surface;
        final Runnable rendered;
        final int width,height;
        int rotation;
        private Output(Surface surface,Runnable rendered){
            this.surface=surface;this.rendered=rendered;width=height=0;
        }
        Output(int w,int h,Runnable rendered){
            surface=null;this.rendered=rendered;width=w;height=h;
        }
    }
    private final AtomicReference<Output> pending=new AtomicReference<>();
    private final Thread worker=new Thread(this,"TabletConnect-WFD");
    private volatile boolean closed;
    private volatile WfdControl runningControl;
    boolean videoOpen(){return pcDirect&&control.isConnected()&&!control.isClosed();}
    private volatile DatagramSocket rtp,rtcp;

    WfdReceiver(InetAddress local,InetAddress peer,int port,int w,int h,byte[] material,
                Surface surface,Events events)throws IOException{
        this(local,peer,port,w,h,material,surface,events,false);
    }
    private WfdReceiver(InetAddress local,InetAddress peer,int port,int w,int h,byte[] material,
                Surface surface,Events events,boolean pcDirect)throws IOException{
        this.pcDirect=pcDirect;
        if (!(local instanceof Inet4Address) || !(peer instanceof Inet4Address) ||
                !local.isSiteLocalAddress() || !peer.isSiteLocalAddress() || peer.equals(local) ||
                port<1024 || port>65535 || w<1 || h<1 || w>4096 || h>4096 ||
                (long)w*h>4096L*2160 || (pcDirect?material!=null:material==null||material.length<32))
            throw new IOException("需要已验证的局域网视频连接");
        this.local=local;
        this.peer=peer;
        this.port=port;
        this.events=events;
        this.key=pcDirect?new byte[0]:Arrays.copyOf(material,32);
        decoder=new SurfaceAvc(surface,w,h,()->{if(!closed){mark("RENDERED");events.firstFrame();}});
    }

    static WfdReceiver display(InetAddress local,InetAddress verifiedPeer,int port,int w,int h,
                               Surface surface,Events events)throws IOException{
        return new WfdReceiver(local,verifiedPeer,port,w,h,null,surface,events,true);
    }
    void start(){worker.start();}
    void pcFormat(int w,int h,int rotation,Runnable rendered){
        if(!closed&&pcDirect){
            Output output=new Output(w,h,rendered);
            output.rotation=rotation;
            pending.set(output);
        }
    }
    void displayRotation(int rotation){
        if(!pcDirect||worker.getState()!=Thread.State.NEW)throw new IllegalStateException();
        decoder.rotation(rotation);
    }
    void surface(Surface next){surface(next,null);}
    void surface(Surface next,Runnable rendered){
        if(!closed && next!=null && next.isValid())pending.set(new Output(next,rendered));
    }

    private void bindPair()throws IOException{
        for(int i=0;i<32&&!closed;i++){
            DatagramSocket s=new DatagramSocket(new InetSocketAddress(local,0));
            int p=s.getLocalPort();
            if ((p&1)==0 && p<65535){
                try{
                    rtcp=new DatagramSocket(new InetSocketAddress(local,p+1));
                    rtp=s;
                    s.setReceiveBufferSize(1024*1024);
                    return;
                }catch(BindException occupied){ /* try a different adjacent pair */ }
            }
            s.close();
        }
        throw new IOException("无法分配视频接收端口");
    }

    @Override public void run(){
        String status="视频连接已结束";
        try{
            control.bind(new InetSocketAddress(local,0));
            control.connect(new InetSocketAddress(peer,port),6000);
            bindPair();
            // Only the test harness supplies forced transport / video profiles.
            pump(control,rtp,key,decoder,pending,()->{if(!closed)events.connected();},pcDirect,false,rtcp,null,this);
        }catch(SocketTimeoutException e){ if(!closed)mark("TIMEOUT");status="未收到可用视频，请重新连接"; }
        catch(SocketException e){ if(!closed)mark("SOCKET");status=pcDirect?"电脑视频连接中断":"局域网视频连接中断"; }
        catch(IOException e){ if(!closed)mark("FORMAT");status="视频协商或加密格式不兼容，未显示画面"; }
        catch(Exception e){ if(!closed)mark("CODEC");status="系统视频解码失败"; }
        finally{
            Arrays.fill(key,(byte)0);
            releaseSockets();
            try{decoder.close();}finally{if(!closed)events.ended(status);}
        }
    }

    // Pump only the existing pair of sockets. RTSP and RTP always use
    // the same peer. The owner retains route checks and socket lifetimes.
    static void pump(Socket control,DatagramSocket rtp,byte[] key,SurfaceAvc decoder,
                     AtomicReference<Output> pending,Runnable connected)throws Exception{
        pump(control,rtp,key,decoder,pending,connected,false);
    }
    static void pump(Socket control,DatagramSocket rtp,byte[] key,SurfaceAvc decoder,
                     AtomicReference<Output> pending,Runnable connected,boolean pcDirect)throws Exception{
        pump(control,rtp,key,decoder,pending,connected,pcDirect,false);
    }
    static void pump(Socket control,DatagramSocket rtp,byte[] key,SurfaceAvc decoder,
                     AtomicReference<Output> pending,Runnable connected,boolean pcDirect,boolean reliable)throws Exception{
        pump(control,rtp,key,decoder,pending,connected,pcDirect,reliable,null,null);
    }
    static void pump(Socket control,DatagramSocket rtp,byte[] key,SurfaceAvc decoder,
                     AtomicReference<Output> pending,Runnable connected,boolean pcDirect,boolean reliable,
                     DatagramSocket rtcp,WfdControl.VideoProfile profile)throws Exception{
        pump(control,rtp,key,decoder,pending,connected,pcDirect,reliable,rtcp,profile,null);
    }
    private static void pump(Socket control,DatagramSocket rtp,byte[] key,SurfaceAvc decoder,
                     AtomicReference<Output> pending,Runnable connected,boolean pcDirect,boolean reliable,
                     DatagramSocket rtcp,WfdControl.VideoProfile profile,WfdReceiver owner)throws Exception{
        if(pcDirect)decoder.pcMode();
        control.setSoTimeout(4);
        control.setTcpNoDelay(true);
        rtp.setSoTimeout(3);
        InetAddress peer=control.getInetAddress();
        WfdControl rtsp=new WfdControl(peer.getHostAddress(),control.getPort(),rtp.getLocalPort(),control.getOutputStream(),pcDirect);
        if(profile!=null)rtsp.offer(profile);
        if(reliable)rtsp.preferTcp();
        mark("TCP_READY");
        rtsp.trace(stage->mark(stage.name()));
        if(owner!=null)owner.runningControl=rtsp;
        PcStats stats=pcDirect?new PcStats():null;
        ProtectedAvc.Output output=new ProtectedAvc.Output(){
            private boolean seen;
            public void accessUnit(byte[] clear)throws Exception{
                if(!seen){seen=true;mark("AVC_UNIT");}
                if(stats!=null){stats.units++;stats.videoBytes+=clear.length;}
                decoder.decode(clear);
            }
            public void needIdr(){if(stats!=null)stats.loss++;decoder.loss();}
        };
        try(ProtectedAvc mux=pcDirect?ProtectedAvc.pcDirect(output):new ProtectedAvc(key,output)){
            Arrays.fill(key,(byte)0);
            receive(control,rtp,peer,rtsp,mux,decoder,pending,connected,stats,rtcp);
        }finally{rtsp.discard();}
    }

    private static final class PcStats {
        int units,loss,packets;
        long next,videoBytes,started;
        void report(long now,SurfaceAvc decoder,ProtectedAvc mux,MptVideo.Reader mpt){
            if(mpt!=null){
                String counters=mpt.takeStats();
                if(counters!=null)mark(counters);
            }
            if(next==0){started=now;next=now+2000000000L;}
            if(now<next)return;
            if(mpt!=null&&units>0){
                long ms=Math.max(1,(now-started)/1_000_000L);
                mark("VIDEO_KBPS_"+(videoBytes*8/ms)+"_AUHZ_"+(units*1000L/ms));
            }
            videoBytes=0;started=now;
            mark("PC_P"+packets+"_U"+units+"_L"+loss+mux.takeGaps()+decoder.pcTotals()+mux.takePacketStats());
            packets=units=loss=0;
            next=now+2000000000L;
        }
    }

    private static void receive(Socket control,DatagramSocket rtp,InetAddress peer,WfdControl rtsp,
                                ProtectedAvc mux,SurfaceAvc decoder,AtomicReference<Output> pending,
                                Runnable connected,PcStats stats,DatagramSocket rtcp)throws Exception{
        InputStream in=control.getInputStream();
        byte[] tcp=new byte[4096], datagram=new byte[65536];
        DatagramPacket packet=new DatagramPacket(datagram,datagram.length);
        long start=System.nanoTime(),last=start;
        boolean opened=false,received=false;
        long checkControl=start;
        MptVideo.Reader mpt=null;
        try{
        while(!control.isClosed()&&!rtp.isClosed()&&!rtsp.done()){
            if(rtsp.ending()){
                rtsp.finishPc(in,tcp);
                break;
            }
            long now=System.nanoTime();
            if (!opened && now-start>15000000000L)throw new SocketTimeoutException();
            if (opened && now-last>20000000000L)throw new SocketTimeoutException();
            // During UDP bursts don't sleep for the RTSP timeout after
            // every 64 packets. Still probe for EOF if control is silent.
            if(stats==null||!opened||rtsp.interleaved()||now>=checkControl||in.available()>0)try{
                checkControl=now+200_000_000L;
                int n=in.read(tcp);
                if(n<0){mark("EOF");break;}
                rtsp.feed(tcp,n);
            }catch(SocketTimeoutException tick){ /* drain RTP */ }
            if(!rtsp.playing())continue;
            if(!opened){
                if(!rtsp.interleaved()&&rtsp.sourcePort()!=0)rtp.connect(peer,rtsp.sourcePort());
                if(rtsp.mptSession()!=0){
                    if(stats==null||!rtp.isConnected())throw new IOException("未协商 MPT 视频端口");
                    rtp.setSoTimeout(2);
                    mux.mptBoundaries();
                    mpt=new MptVideo.Reader(rtp,rtsp.mptSession());
                    decoder.reliablePc();
                }else if(stats!=null&&!rtsp.interleaved()){
                    if(rtcp!=null&&rtsp.feedbackPort()!=0&&rtp.isConnected()){
                        int destination=rtsp.feedbackPort();
                        // Same WFD receiver report identifier as the desktop
                        // implementation. The media SSRC comes from the pinned stream.
                        mux.feedback(0xdeadbeef,report->{
                            try{rtcp.send(new DatagramPacket(report,report.length,peer,destination));}
                            catch(IOException ignored){ /* refresh IDR if the gap expires */ }
                        });
                        mark("RTP_FEEDBACK");
                    }else mark("NO_FEEDBACK_PORT");
                }
                opened=true;
                last=now;
                connected.run();
            }
            Output next=pending.getAndSet(null);
            if(next!=null){
                if(next.surface!=null)decoder.surface(next.surface,next.rendered);
                else{
                    if(mpt!=null)mpt.discard();
                    mux.pcFormatChanged();
                    decoder.rotation(next.rotation);
                    decoder.reconfigure(next.width,next.height,next.rendered);
                    rtsp.idr();
                    mark("DISPLAY_RECONFIGURED");
                }
            }
            if(mpt!=null){
                for(int i=0;i<64&&!rtsp.ending();i++){
                    byte[] media=mpt.poll(i==0);
                    if(media==null){decoder.catchUp(false);break;}
                    try{
                        decoder.catchUp(mpt.catchingUp());
                        if(mux.packet(media,media.length)){
                            if(!received){received=true;mark("MPT_MEDIA");}
                            last=System.nanoTime();
                            stats.packets++;
                        }
                    }finally{Arrays.fill(media,(byte)0);}
                }
            }else if(rtsp.interleaved()){
                byte[] media;
                while(!rtsp.ending()&&(media=rtsp.takeRtp())!=null){
                    try{
                        if(!received){received=true;mark("RTP_PACKET");}
                        if(mux.packet(media,media.length)){
                            last=System.nanoTime();
                            stats.packets++;
                        }
                    }finally{Arrays.fill(media,(byte)0);}
                }
            }else for(int i=0;i<64&&!rtp.isClosed()&&!rtsp.ending();i++){
                packet.setLength(datagram.length);
                try{rtp.receive(packet);}catch(SocketTimeoutException tick){break;}
                if(!peer.equals(packet.getAddress()))continue;
                if(!received){received=true;mark("RTP_PACKET");}
                if(mux.packet(datagram,packet.getLength())){
                    last=System.nanoTime();
                    if(stats!=null)stats.packets++;
                }
            }
            if(rtsp.ending())continue;
            mux.expire(System.nanoTime());
            decoder.drain(0);
            if(mpt!=null)decoder.reportRenderedSize(rtsp,System.nanoTime());
            if(stats!=null)stats.report(System.nanoTime(),decoder,mux,mpt);
            // WfdControl rate-limits requests. Keep retrying until an IDR
            // was queued, including after codec backpressure or a new Surface.
            if(decoder.waitingForKeyframe())rtsp.idr();
        }
        }finally{
            if(mpt!=null)mpt.close();
            Arrays.fill(datagram,(byte)0);
            Arrays.fill(tcp,(byte)0);
        }
    }
    private void releaseSockets(){
        try{control.close();}catch(IOException ignored){}
        if(rtp!=null)rtp.close();
        if(rtcp!=null)rtcp.close();
    }
    @Override public void close(){
        if(closed)return;
        closed=true;
        pending.set(null);
        WfdControl rtsp=runningControl;
        if(rtsp!=null&&rtsp.requestStop()){
            // Do not block the UI or interrupt an in-flight trigger. Bound
            // a stuck read/write separately from the worker's own deadline.
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(()->{
                if(!control.isClosed())releaseSockets();
            },1000);
            return;
        }
        releaseSockets();
        worker.interrupt();
    }
}
