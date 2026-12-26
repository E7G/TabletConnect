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

    private void start() throws IOException {
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height);
        format.setByteBuffer("csd-0",ByteBuffer.wrap(sps));
        format.setByteBuffer("csd-1",ByteBuffer.wrap(pps));
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4*1024*1024);
        codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format,surface,null,0);
        if (callbacks==null) {
            callbacks = new HandlerThread("TabletConnect-frame");
            callbacks.start();
        }
        final Runnable notify=firstFrame;
        codec.setOnFrameRenderedListener((source,pts,nanos) -> {
            synchronized(SurfaceAvc.this) {
                if (closed || codec!=source || !surface.isValid() || !rendered.compareAndSet(false,true)) return;
            }
            notify.run();
        },new Handler(callbacks.getLooper()));
        codec.start();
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
        if (!vcl || (waiting && !idr) || sps==null || pps==null) return;
        if (codec==null) start();
        drain(0);
        int i=codec.dequeueInputBuffer(12000);
        if (i<0) { waiting=true; return; }
        ByteBuffer input=codec.getInputBuffer(i);
        if (input==null || input.capacity()<data.length) throw new IOException("解码器帧缓冲不足");
        input.clear();
        input.put(data);
        codec.queueInputBuffer(i,0,data.length,System.nanoTime()/1000,0);
        waiting=false;
        drain(rendered.get()?0:10000);
    }

    synchronized void drain(long waitUs) {
        if (closed || codec==null) return;
        for (int n=0;n<24;n++) {
            int i=codec.dequeueOutputBuffer(info,waitUs);
            if (i==MediaCodec.INFO_TRY_AGAIN_LATER) return;
            if (i>=0) {
                codec.releaseOutputBuffer(i,info.size>0 && surface.isValid());
                waitUs=0;
            }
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
