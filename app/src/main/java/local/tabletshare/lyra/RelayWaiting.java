// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.UUID;

/** One ongoing authenticated phone monitor, never transferable to a new session.
 * Called under DesktopSession's lock. No state survives a process restart. */
final class RelayWaiting {
 static final long PAGE=120000L, BACKGROUND=300000L;
 private long start=-1;
 private String ticket;
 private boolean notices;
 final PhoneNotices inbox=new PhoneNotices();
 void begin(long now){
  if(start!=-1||now<0)throw new IllegalStateException();
  start=now;
 }
 private long remaining(long now){
  if(start<0||now<start)return 0;
  return Math.max(0,(ticket==null?PAGE:BACKGROUND)-(now-start));
 }
 boolean expired(long now){return start!=-1&&remaining(now)==0;}
 boolean foreground(long now){return ticket==null&&remaining(now)>0;}
 String park(long now,boolean allowNotices){
  if(!foreground(now))return null;
  ticket=UUID.randomUUID().toString();
  // A new scope rejects fragments started on the preview-enabled page.
  inbox.configure(allowNotices,false);
  notices=allowNotices;start=now;
  return ticket;
 }
 long left(String id,long now){return id!=null&&id.equals(ticket)?remaining(now):0;}
 boolean resume(String id,long now){
  if(left(id,now)==0)return false;
  start=now;ticket=null;notices=false;
  return true;
 }
 boolean acceptsNotices(long now){
  return remaining(now)>0&&(ticket==null||notices);
 }
 void close(){start=-2;ticket=null;notices=false;inbox.configure(false,false);}
}
