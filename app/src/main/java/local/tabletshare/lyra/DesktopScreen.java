// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.Map;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Immutable input and geometry binding for one screen on the shared CAST channel.
 * Never keep the video key or any other part of a ScreenUpdate here. */
final class DesktopScreen {
 final int id,width,height;
 final long session;
 final String app; // null only for the desktop

 private DesktopScreen(int id,long session,String app,int width,int height){
  this.id=id;this.session=session;this.app=app;this.width=width;this.height=height;
 }

 static final class Update {
  final int id,kind,port,width,height;
  final long session;
  final String app;
  private Update(Map<Integer,Object> f){
   id=bounded(f,2,Integer.MAX_VALUE);
   kind=bounded(f,3,Integer.MAX_VALUE);
   port=bounded(f,5,65535);
   width=bounded(f,6,16384);
   height=bounded(f,7,16384);
   session=(Long)f.getOrDefault(1,0L);
   app=DesktopApps.string(f,11);
  }
  private static int bounded(Map<Integer,Object> f,int tag,int limit){
   Object v=f.getOrDefault(tag,0L);
   return v instanceof Long && (Long)v>=0 && (Long)v<=limit ? ((Long)v).intValue() : -1;
  }
  static Update read(Map<Integer,Object> f){
   // Echoes of our ACK must never create, resize or hide a screen.
   if(bounded(f,4,0)!=0 || !(f.getOrDefault(1,0L) instanceof Long)
       || (f.containsKey(11)&&!(f.get(11) instanceof byte[])))return null;
   Update u=new Update(f);
   return u.id<0 || u.kind<0 || u.port<0 || u.width<0 || u.height<0 ? null : u;
  }
  boolean matches(String requested){
   if(!DesktopApps.validId(requested)||!DesktopApps.validId(app))return false;
   // A launcher may identify a component while the reply names its package.
   return app.equals(requested) || requested.startsWith(app+"/") || app.startsWith(requested+"/");
  }
  DesktopScreen assign(String pending){
   if(kind!=0||port==0||width==0||height==0)return null;
   if(id!=0&&!matches(pending))return null;
   return new DesktopScreen(id,session,id==0?null:pending,width,height);
  }
  boolean forScreen(DesktopScreen s){
   return s!=null && s.id==id && (id==0 || app.isEmpty() || matches(s.app));
  }
  boolean hides(DesktopScreen s){
   return kind==3 && forScreen(s) && (session==0 || s.session==0 || session==s.session);
  }
  DesktopScreen merge(DesktopScreen s){
   if(!forScreen(s) || (kind!=0 && kind!=1))return null;
   // Do not let a delayed assignment replace an already playing session.
   if(kind==0 && session!=0 && s.session!=0 && session!=s.session)return null;
   return new DesktopScreen(id,session==0?s.session:session,s.app,
     width==0?s.width:width,height==0?s.height:height);
  }
 }
 boolean sameSize(DesktopScreen other){return width==other.width&&height==other.height;}
 byte[] ack(){return LyraDesktopProtocol.frame(5,concat(LyraDesktopProtocol.screenAddress(session,id),number(4,1)));}
 byte[] closeFrame(){return LyraDesktopProtocol.destroyDesktop(session,id);}
 byte[] key(int code,int meta,boolean down){return LyraDesktopProtocol.keyboard(session,id,code,meta,down);}
 byte[] fingers(int action,int[] ids,int[] x,int[] y,float px,float py){
  return LyraDesktopProtocol.fingers(session,id,action,ids,x,y,px,py);
 }
}

