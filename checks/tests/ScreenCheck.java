// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;
import local.tabletshare.lyra.DesktopScreen.Update;

/** Synthetic control data; never opens a socket or injects input. */
final class ScreenCheck {
 static void require(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
 static Update read(byte[]... parts){return Update.read(fields(concat(parts)));}
 static Update init(int id,long session,String app){
  return read(number(1,session),number(2,id),number(5,7236),number(6,720),number(7,1280),text(11,app));
 }
 static void run(){
  String app="org.example.first",other="org.example.second";
  DesktopScreen main=init(0,0,"").assign(null);
  require(Arrays.equals(main.ack(),new byte[]{5,2,0,0,0,32,1}),"zero address ACK");
  require(Arrays.equals(main.closeFrame(),new byte[]{12,0,0,0,0}),"desktop is not an app");
  require(Arrays.equals(init(0,4,"").assign(null).closeFrame(),new byte[]{12,2,0,0,0,8,4}),"desktop close");
  Update pending=init(7,11,app);
  require(pending.assign(null)==null && pending.assign(other)==null && pending.assign(app+".evil")==null,"unsolicited or mismatched app");
  require(pending.assign(app+"/.Launcher")!=null && init(7,11,"").assign(app)==null,"package identity");
  require(init(7,11,app+"/.Other").assign(app+"/.Launcher")==null,"different component");
  DesktopScreen a=pending.assign(app), b=init(9,-3,other).assign(other);
  require(Arrays.equals(a.closeFrame(),new byte[]{12,6,0,0,0,8,11,16,7,24,5}),"app close");
  require(a.session==11 && b.session==-3,"unsigned session bits");
  Update size=read(number(2,7),number(3,1),number(6,1280),number(7,720));
  DesktopScreen rotated=size.merge(a);
  require(!a.sameSize(rotated)&&rotated.width==1280&&rotated.height==720,"rotation");
  require(size.merge(main)==null&&size.merge(b)==null&&size.assign(app)==null,"routing");
  require(Arrays.equals(rotated.ack(),new byte[]{5,6,0,0,0,8,11,16,7,32,1}),"ACK wire");
  require(size.merge(rotated).sameSize(rotated),"duplicate resize");
  DesktopScreen partial=read(number(1,123),number(2,7),number(3,1),number(7,800)).merge(rotated);
  require(partial.session==123 && partial.height==800 && partial.width==1280,"partial merge");
  require(read(number(2,7),number(3,1),text(11,other)).merge(a)==null,"foreign package");
  require(read(number(1,12),number(2,7),number(3,3)).hides(a)==false,"stale hide");
  Update hide=read(number(1,11),number(2,7),number(3,3));
  require(hide.hides(a)&&!hide.hides(main)&&!hide.hides(b),"isolated ON_HIDE");
  byte[] echo=concat(number(3,3),number(4,1));
  require(read(echo)==null && DesktopRemoteState.interruption(5,echo,0)==null,"echo must not end desktop");
  for(byte[] bad:new byte[][]{number(2,1L<<32),number(4,1L<<32),number(5,65536),number(6,16385),number(7,-1),bytes(2,new byte[0]),number(11,3)}){
   require(read(bad)==null,"invalid update");
  }
  for(DesktopScreen s:new DesktopScreen[]{partial,b}){
   for(boolean down:new boolean[]{true,false}){
    byte[] frame=s.key(4,0,down);
    Map<Integer,Object> data=fields(Arrays.copyOfRange(frame,5,frame.length));
    require(data.get(1).equals(s.session)&&data.get(2).equals((long)s.id),"key pair binding");
    require(fields((byte[])data.get(3)).get(3).equals(down?1L:0L),"key edge");
   }
   byte[] touch=s.fingers(0,new int[]{0},new int[]{3},new int[]{9},1,1);
   Map<Integer,Object> data=fields(Arrays.copyOfRange(touch,5,touch.length));
   require(data.get(1).equals(s.session)&&data.get(2).equals((long)s.id),"finger binding");
  }
  System.out.println("PASS: screen assignment, isolated rotation, ACK wire, partial updates, echo/stale hide, input binding, desktop vs app close");
 }
}
