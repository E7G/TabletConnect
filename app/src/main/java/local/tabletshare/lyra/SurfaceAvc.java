// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import android.media.MediaCodec;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Per-window AVC decoder. Only the renderer's callback can unlock input. */
public final class SurfaceAvc implements AutoCloseable {
    private int width,height;
    private int decodedWidth,decodedHeight;
    void reportRenderedSize(WfdControl control,long now)throws IOException{
        int w=0,h=0;
        synchronized(this){
            if(rendered.get()&&!closed&&!waiting&&surface.isValid()){
                w=decodedWidth;h=decodedHeight;
            }
        }
        control.renderedSize(w,h,now);
    }
    private boolean pcMode;
    private boolean reliable;
    private boolean catchingUp;
    private long lastShown;
    private int shed;
    synchronized void catchUp(boolean value){catchingUp=value;}
    private int deferred,peakWaitUs,coalesced;
    private int decodeSamples,slowDecodes,maxDecodeMs;
    synchronized void reliablePc(){
        if(!pcMode)throw new IllegalStateException();
        reliable=true;
    }
    private int rotation;
    synchronized void rotation(int value){
        if(value<0||value>270||value%90!=0)throw new IllegalArgumentException();
        rotation=value;
    }
    private int queuedFrames, lostInput, skipped, outputFrames;
    synchronized void pcMode(){pcMode=true;}
    // Counts only. No codec buffers, timestamps or device identifiers.
    synchronized String pcTotals(){
        String result="_Q"+queuedFrames+"_B"+lostInput+"_S"+skipped+"_O"+outputFrames;
        if(reliable)result+="_J"+deferred+"_Y"+peakWaitUs+"_K"+coalesced+"_C"+shed;
        if(reliable)result+="_H"+decodeSamples+"_E"+slowDecodes+"_Z"+maxDecodeMs;
        decodeSamples=slowDecodes=maxDecodeMs=0;
        shed=0;
        deferred=peakWaitUs=coalesced=0;
        queuedFrames=lostInput=skipped=outputFrames=0;
        return result;
    }
    private Runnable firstFrame;
    private final AtomicBoolean rendered = new AtomicBoolean();
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private HandlerThread callbacks;
    private volatile MediaCodec codec;
    private Surface surface;
    private byte[] sps,pps;
    private boolean waiting = true;
    private volatile boolean closed;

    public static boolean supported() {
        try {
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,1280,720);
            return new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f) != null;
        } catch (RuntimeException e) { return false; }
    }

    SurfaceAvc(Surface surface,int width,int height,Runnable firstFrame) {
        this.surface = surface;
        this.width = width;
        this.height = height;
        this.firstFrame = firstFrame;
    }

    private boolean supportsBurst() {
        try {
            return codec.getCodecInfo().getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                .getVideoCapabilities().areSizeAndRateSupported(width,height,60);
        } catch (RuntimeException unavailable) { return false; }
    }
    private boolean rateRejected;
    private void start() throws IOException {
        codec=MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        // Reserve throughput for a catch-up burst, not a different source
        // frame rate. Require an advertised 60 fps operating point.
        boolean boost=reliable&&!rateRejected&&supportsBurst()
            &&"OMX.qcom.video.decoder.avc".equals(codec.getName())
            &&Math.max(width,height)<=1920&&Math.min(width,height)<=1200;
        try{
            configureAndStart(boost);
        }catch(IllegalArgumentException|IllegalStateException rejected){
            if(!boost)throw rejected;
            rateRejected=true;
            android.util.Log.i("TabletWfd","PC_RATE_FALLBACK");
            MediaCodec previous=codec;
            codec=null;
            previous.release();
            codec=MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            configureAndStart(false);
        }
    }
    private void configureAndStart(boolean boost) {
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height);
        format.setByteBuffer("csd-0",ByteBuffer.wrap(sps));
        format.setByteBuffer("csd-1",ByteBuffer.wrap(pps));
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4*1024*1024);
        if(pcMode&&rotation!=0)format.setInteger(MediaFormat.KEY_ROTATION,rotation);
        if(boost)format.setInteger(MediaFormat.KEY_OPERATING_RATE,60);
        if(reliable){
            boolean supported=false;
            try{
                supported=codec.getCodecInfo().getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    .isFeatureSupported(android.media.MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);
            }catch(IllegalArgumentException ignored){}
            if(supported)format.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
            android.util.Log.i("TabletWfd",supported?"LOW_LATENCY_CODEC":"NORMAL_CODEC");
        }
        codec.configure(format,surface,null,0);
        if (callbacks==null) {
            callbacks = new HandlerThread("TabletConnect-frame");
            callbacks.start();
        }
        final Runnable notify=firstFrame;
        codec.setOnFrameRenderedListener((source,pts,nanos) -> {
            boolean first;
            synchronized(SurfaceAvc.this) {
                if (closed || codec!=source || !surface.isValid()) return;
                first=rendered.compareAndSet(false,true);
            }
            if(first)notify.run();
        },new Handler(callbacks.getLooper()));
        codec.start();
        if(boost)android.util.Log.i("TabletWfd","PC_RATE_60");
    }

    private static int prefix(byte[] data,int from) {
        for (int i=from;i+3<data.length;i++) {
            if (data[i]==0 && data[i+1]==0) {
                if (data[i+2]==1 || (data[i+2]==0 && data[i+3]==1)) return i;
            }
        }
        return data.length;
    }

    synchronized boolean waitingForKeyframe() { return !closed && waiting && surface.isValid(); }

    // A later P picture may still reference a lost picture. Never display it
    // as recovery: this caused persistent trails on the tablet's AVC decoder.
    synchronized void loss() { waiting=true; }

    synchronized void decode(byte[] data) throws IOException {
        if (closed || !surface.isValid()) { waiting=true; return; }
        boolean idr=false, vcl=false;
        for (int p=prefix(data,0);p<data.length;) {
            int off=p+(data[p+2]==1?3:4);
            if (off>=data.length) break;
            int type=data[off]&31;
            int next=prefix(data,off+1);
            if (type==5) idr=true;
            if (type==1||type==5) vcl=true;
            if (type==7 || type==8) {
                if (next-off>65536) throw new IOException("非法 AVC 参数");
                byte[] config=new byte[4+next-off];
                config[3]=1;
                System.arraycopy(data,off,config,4,next-off);
                if (type==7) sps=config; else pps=config;
            }
            p=next;
        }
        if(!vcl)return;
        if((waiting&&!idr)||sps==null||pps==null){if(pcMode)skipped++;return;}
        if (codec==null) start();
        drain(0);
        int i=codec.dequeueInputBuffer(pcMode?0:12000);
        if(pcMode&&i<0){
            long begin=System.nanoTime();
            long deadline=begin+(reliable?64_000_000L:12_000_000L);
            // We own both ends: release completed output while waiting for
            // input, instead of blocking the only thread that can release it.
            do{
                drain(0);
                i=codec.dequeueInputBuffer(1200);
            }while(i<0&&System.nanoTime()<deadline);
            if(reliable){
                long elapsed=System.nanoTime()-begin;
                if(elapsed>12_000_000L)deferred++;
                peakWaitUs=Math.max(peakWaitUs,(int)(elapsed/1000));
            }
        }
        if (i<0) { if(pcMode)lostInput++; loss(); return; }
        ByteBuffer input=codec.getInputBuffer(i);
        if (input==null || input.capacity()<data.length) throw new IOException("解码器帧缓冲不足");
        input.clear();
        input.put(data);
        codec.queueInputBuffer(i,0,data.length,System.nanoTime()/1000,0);
        if(pcMode)queuedFrames++;
        waiting=false;
        drain(rendered.get()?0:10000);
    }

    synchronized void drain(long waitUs) {
        if (closed || codec==null) return;
        int newest=-1;
        for (int n=0;n<24;n++) {
            int i=codec.dequeueOutputBuffer(info,waitUs);
            if(pcMode&&i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                MediaFormat f=codec.getOutputFormat();
                if(f.containsKey(MediaFormat.KEY_WIDTH)&&f.containsKey(MediaFormat.KEY_HEIGHT)){
                    decodedWidth=f.getInteger(MediaFormat.KEY_WIDTH);
                    decodedHeight=f.getInteger(MediaFormat.KEY_HEIGHT);
                    android.util.Log.i("TabletWfd","PC_DECODE_"+decodedWidth+"x"+decodedHeight);
                }
            }
            if (i==MediaCodec.INFO_TRY_AGAIN_LATER) break;
            if (i>=0) {
                boolean display=info.size>0 && surface.isValid();
                if(reliable&&display){
                    // Use our own queueInputBuffer PTS. Some sinks mirror it
                    // as render time, which would incorrectly report 0 ms.
                    long elapsedUs=System.nanoTime()/1000-info.presentationTimeUs;
                    if(info.presentationTimeUs>0&&elapsedUs>=0&&elapsedUs<=20_000_000L){
                        decodeSamples++;
                        if(elapsedUs>=50_000L)slowDecodes++;
                        maxDecodeMs=Math.max(maxDecodeMs,(int)(elapsedUs/1000));
                    }
                }
                // Only coalesce already decoded output. Never skip input
                // references or the initial surface barrier.
                if(reliable&&rendered.get()&&display){
                    if(newest>=0){codec.releaseOutputBuffer(newest,false);coalesced++;}
                    newest=i;
                }else{
                    codec.releaseOutputBuffer(i,display);
                    if(display&&pcMode)outputFrames++;
                }
                waitUs=0;
            }
        }
        if(newest>=0){
            boolean display=surface.isValid();
            long now=System.nanoTime();
            // When a newer picture is already queued, avoid filling the
            // compositor with multiple stale pictures during a single vsync.
            // Do not drop compressed references or the first/final picture.
            if(display&&catchingUp&&lastShown!=0&&now-lastShown<16_000_000L){
                display=false;
                shed++;
            }
            codec.releaseOutputBuffer(newest,display);
            if(display){outputFrames++;lastShown=now;}
        }
    }

    // Called only on the WFD worker, before consuming more of the stream.
    // An old decoder callback cannot satisfy the next display's barrier.
    synchronized void reconfigure(int w,int h,Runnable renderedAgain)throws IOException{
        if(closed)return;
        if(w<160||h<160||w>4096||h>4096||(long)w*h>4096L*2160||renderedAgain==null)
            throw new IOException("不支持的显示尺寸");
        if(w!=width||h!=height){
            if(sps!=null)Arrays.fill(sps,(byte)0);
            if(pps!=null)Arrays.fill(pps,(byte)0);
            sps=pps=null;
            width=w;height=h;
        }
        if(!surface.isValid())throw new IOException("显示区域已关闭");
        surface(surface,renderedAgain);
    }

    synchronized void surface(Surface next) throws IOException {
        surface(next,null);
    }

    // A SurfaceView may reuse its Java Surface for a new native producer.
    // Only explicit relay reattachments need their own first-frame signal.
    synchronized void surface(Surface next,Runnable onRendered) throws IOException {
        if (closed || next==null || !next.isValid() || (surface==next && onRendered==null)) return;
        try {
            if (codec!=null) {
                // Some OMX codecs may leave the new surface attached after a
                // failed hot swap. Release first and recreate on the next IDR.
                MediaCodec previous=codec;
                codec=null;
                previous.release();
            }
            surface=next;
            decodedWidth=decodedHeight=0;
            lastShown=0;catchingUp=false;
            if(onRendered!=null){
                firstFrame=onRendered;
                rendered.set(false);
            }
            waiting=true;
        } catch (RuntimeException e) { throw new IOException("视频显示区域切换失败",e); }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed=true;
        try { if (codec!=null) codec.release(); }
        finally {
            if (callbacks!=null) callbacks.quitSafely();
            if (sps!=null) Arrays.fill(sps,(byte)0);
            if (pps!=null) Arrays.fill(pps,(byte)0);
        }
    }
}
