// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Map;
import static local.tabletshare.lyra.LyraProtocol.*;

/** ScreenCastPc shares a transport with PadShare. It does not grant HID access. */
public final class PcProjection {
    public interface Display extends SynergyProtocol.DirectGate {
        int width();
        int height();
        int dockWidth();
        void mode(boolean extended);
        void play(InetAddress local, InetAddress pc, int port, int width, int height);
        void resize(int width, int height);
        void pause();
        void resumeDisplay();
        void stopped(String reason);
    }
    private final Display screen;
    private final InetAddress local, peer;
    private final SynergyProtocol.Sender send;
    private int mode=-1, port, width, height;
    private boolean stopped;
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
        screen.stopped(reason);
    }
    void message(byte[] body)throws Exception{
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
                    reply=LyraDesktopProtocol.frame(53,bytes(2,concat(number(1,w),number(2,h),
                        number(3,d),number(4,h),dock==0?new byte[0]:number(5,dock))));
                    screen.mode(mode==1);
                }
                if(screen.active())send.send(reply.clone());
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
                if(!endpoint)break;
                if(port!=0){
                    screen.resumeDisplay();
                    break;
                }
                if(width==0)changeSize(screen.width(),screen.height());
                port=p;
                if(screen.active())screen.play(local,peer,p,width,height);
                break;
            }
            case 4: {
                int state=n(data,1,7);
                if(state==2){stop("电脑已结束投屏");break;}
                if(state==0){stop("电脑已锁屏，投屏已停止");break;}
                if(state>=5){stop(state==7?"电脑暂时无法建立直连":"电脑未能建立显示连接");break;}
                require(mode>=0);
                if(state==3){
                    mode=n(sub(data,2),2,1);
                    screen.mode(mode==1);
                }else if(state==4){
                    int w=n(data,3,4096),h=n(data,4,4096);
                    dimensions(w,h);
                    changeSize(w,h);
                }
                break;
            }
            case 5:
                // CastPause only suppresses a transient interruption; the
                // authenticated control stream still owns this display.
                if(port!=0)screen.pause();
                break;
            default: throw new IOException("不支持的投屏消息");
        }
    }
    private void changeSize(int w,int h){
        if(w==width&&h==height)return;
        width=w;height=h;
        if(port!=0)screen.resize(w,h);
    }
    static byte[] exit(){return LyraDesktopProtocol.frame(53,bytes(4,number(1,2)));}
}
