// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Map;
import static local.tabletshare.lyra.LyraProtocol.*;

/** ScreenCastPc shares a transport with PadShare. It does not grant HID access. */
public final class PcProjection {
    // The PC uses the same service for projection and HID. A new automatic
    // request has no reliable kind until after P2P admission. During teardown
    // decline it before reserving a radio or starting an input session.
    public static final class ExitGuard {
        public static final class Exit {
            private final long until;
            private Exit(long now){until=now+45000L;}
        }
        private final Map<String,Exit> pending=new java.util.HashMap<>();
        public synchronized Exit ended(String pc,long now){
            pending.values().removeIf(exit->exit.until<=now);
            if(pc==null)return null;
            Exit exit=new Exit(now);
            pending.put(pc,exit);
            return exit;
        }
        // A stale ACK must never clear another session's teardown guard.
        public synchronized boolean confirmed(String pc,Exit exit){
            return exit!=null&&pending.remove(pc,exit);
        }
        public synchronized boolean quiet(String pc,long now){
            pending.values().removeIf(exit->exit.until<=now);
            return pc!=null&&pending.containsKey(pc);
        }
    }
    public static final ExitGuard exits=new ExitGuard();
    // MessageConvert uses 0x25 on the wire in both directions. The Android
    // class ID 53 is not a wire type for projection (0x35 is CtrlMessage).
    static final int WIRE_TYPE=0x25;
    // Windows SinkReply describes the physical workspace, not the video
    // encoder target. The PC supplies the video dimensions separately.
    static final class Panel {
        final int width,height,dock;
        Panel(int x,int y,float density){
            width=Math.max(x,y);
            height=Math.min(x,y);
            dock=Math.round(60*density);
        }
    }
    // Return the decoder rotation and centered view extent, in window pixels.
    // Some tablets ignore sensorLandscape. Never change global auto-rotation.
    static int[] viewport(int vw,int vh,int w,int h,boolean fill,boolean reverse){
        if(Math.min(Math.min(vw,vh),Math.min(w,h))<=0)throw new IllegalArgumentException();
        // A PC geometry update must not turn the decoder. Only compensate
        // for tablets whose window stayed portrait despite sensorLandscape.
        boolean turn=vw<vh;
        int x=turn?h:w, y=turn?w:h;
        int rotation=(turn?90:0)+(reverse?180:0);
        if(!fill){
            // SinkPCView.W uses centered FrameLayout bounds, truncated
            // to whole pixels. Equal aspect means match the entire view.
            float aspect=(float)x/y, available=(float)vw/vh;
            return new int[]{rotation,aspect<available?Math.max(1,(int)(vh*aspect)):vw,
                aspect>available?Math.max(1,(int)(vw/aspect)):vh};
        }
        double sx=(double)vw/x, sy=(double)vh/y;
        double scale=Math.max(sx,sy);
        return new int[]{rotation,Math.max(1,(int)Math.round(x*scale)),Math.max(1,(int)Math.round(y*scale))};
    }
    public interface Display extends SynergyProtocol.DirectGate {
        int width();
        int height();
        int dockWidth();
        void mode(boolean extended);
        void play(InetAddress local, InetAddress pc, int port, int width, int height);
        void resize(int width, int height);
        default boolean videoOpen(){return false;}
        default void releaseConfirmed(){}
        void stopped(String reason);
    }
    private final Display screen;
    private final InetAddress local, peer;
    private final SynergyProtocol.Sender send;
    private int mode=-1, port, width, height;
    private boolean stopped;
    private long quietFailureUntil=Long.MIN_VALUE;
    boolean ended(){return stopped;}
    boolean negotiated(){return mode>=0&&reply!=null;}
    private byte[] reply;
    PcProjection(Display display, InetAddress local, InetAddress peer, SynergyProtocol.Sender send) {
        screen=display;this.local=local;this.peer=peer;this.send=send;
    }
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("电脑显示协商失败");
    }
    private static int n(Map<Integer,Object> values,int field,int max)throws IOException{
        Object v=values.getOrDefault(field,0L);
        require(v instanceof Long && (Long)v>=0 && (Long)v<=max);
        return ((Long)v).intValue();
    }
    private static Map<Integer,Object> sub(Map<Integer,Object> f,int tag)throws IOException{
        require(f.get(tag) instanceof byte[]);
        return fields((byte[])f.get(tag));
    }
    private static void dimensions(int w,int h)throws IOException {
        require(w>=160&&h>=160&&(long)w*h<=4096L*2160);
    }
    private void stop(String reason){
        stopped=true;
        android.util.Log.i("TabletDisplay","REMOTE_END");
        screen.stopped(reason);
    }
    void message(byte[] body)throws Exception{
        message(body,System.nanoTime()/1_000_000L);
    }
    void message(byte[] body,long nowMs)throws Exception{
        if(stopped||!screen.active())return;
        require(body.length<=4096);
        Map<Integer,Object> outer=fields(body);
        require(outer.size()==1);
        int command=outer.keySet().iterator().next();
        Map<Integer,Object> data=sub(outer,command);
        require(Arrays.equals(body,bytes(command,(byte[])outer.get(command))));
        switch(command){
            case 1: {
                Map<Integer,Object> settings=sub(data,1);
                int next=n(settings,2,1), dock=n(settings,1,2);
                require(port==0&&(mode<0||mode==next));
                if(reply==null){
                    mode=next;
                    int w=screen.width(),h=screen.height(),d=screen.dockWidth();
                    dimensions(w,h);
                    require(w>=h&&w<=4096&&d>=0&&d<w);
                    reply=LyraDesktopProtocol.frame(WIRE_TYPE,bytes(2,concat(number(1,w),number(2,h),
                        number(3,d),number(4,h),dock==0?new byte[0]:number(5,dock))));
                    screen.mode(mode==1);
                }
                if(screen.active()){
                    send.send(reply.clone());
                    android.util.Log.i("TabletDisplay","SINK_REPLY_SENT");
                }
                break;
            }
            case 3: {
                require(reply!=null);
                int p=n(data,3,65535), w=n(data,1,4096), h=n(data,2,4096);
                // SourceConfirm may update the picture size separately from
                // the RTSP port. A size alone cannot open or reopen a socket.
                boolean endpoint=data.containsKey(3);
                if(endpoint)require(p>=1024&&(port==0||p==port));
                if(w!=0||h!=0){
                    dimensions(w,h);
                    changeSize(w,h);
                }
                if(!endpoint||port!=0)break;
                if(width==0)changeSize(screen.width(),screen.height());
                port=p;
                if(screen.active())screen.play(local,peer,p,width,height);
                break;
            }
            case 4: {
                int state=n(data,1,7);
                if(state==2){stop("电脑已结束投屏");break;}
                if(state==0){stop("电脑已锁屏，投屏已停止");break;}
                // OS 4 SinkPCView.a returns for TIME_OUT / P2P_NOT_AVAILABLE.
                // A status alone isn't a transport failure or a CAST_EXIT.
                // Don't restart the stream or extend the local deadlines.
                if(state==6||state==7){
                    android.util.Log.i("TabletDisplay",state==6?"SOURCE_TIMEOUT":"SOURCE_NO_P2P");
                    break;
                }
                if(state==5){
                    android.util.Log.i("TabletDisplay","SOURCE_FAILED");
                    // SinkPCView suppresses the abort prompt, not the close.
                    stop(nowMs<quietFailureUntil?"电脑已结束投屏":"电脑未能建立显示连接");break;
                }
                require(mode>=0);
                if(state==3){
                    mode=n(sub(data,2),2,1);
                    screen.mode(mode==1);
                }else if(state==4){
                    int w=n(data,3,4096),h=n(data,4,4096);
                    if(h==0)break; // OS 4 ignores layout updates without a height.
                    dimensions(w,h);
                    changeSize(w,h);
                }
                break;
            }
            case 5:
                // OS 4 CastPause renews a five-second UI grace period.
                // It neither invalidates the current picture nor asks for
                // a fresh decoder, a second PLAY or an outbound reconnect.
                if(mode>=0)quietFailureUntil=nowMs+5000L;
                break;
            default: throw new IOException("不支持的投屏消息");
        }
    }
    private void changeSize(int w,int h){
        if(w==width&&h==height)return;
        width=w;height=h;
        if(port!=0)screen.resize(w,h);
    }
    static byte[] exit(){return LyraDesktopProtocol.frame(WIRE_TYPE,bytes(4,number(1,2)));}
}
