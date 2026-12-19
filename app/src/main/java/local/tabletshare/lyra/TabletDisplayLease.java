// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.function.BooleanSupplier;

/** A display is bound to one verified tablet session, never just its IP.
 * A probe cannot be promoted to a display, even after successful association. */
public final class TabletDisplayLease {
 private final PcSendRoute ticket;
 private final String token;
 final String pin;
 final boolean probe;
 final boolean phone;
 private final BooleanSupplier current;

 public TabletDisplayLease(PcSendRoute ticket,String token,String pin,boolean probe,BooleanSupplier current){
  this(ticket,token,pin,probe,false,current);
 }
 public static TabletDisplayLease phone(PcSendRoute ticket,String token,String pin,BooleanSupplier current){
  return new TabletDisplayLease(ticket,token,pin,false,true,current);
 }
 /** One explicit foreground wait for an already remembered phone. The
  * discovery ID alone is not proof, even during automatic reconnection. */
 public static boolean matchesSavedPhone(String saved,String automatic,String pin,PcSendRoute route,long elapsed){
  return elapsed>=0 && elapsed<60000 && saved!=null && saved.equals(automatic) &&
   pin!=null && saved.equals("1:"+pin) && route!=null && route.matches(route.token(),1,pin);
 }
 private TabletDisplayLease(PcSendRoute ticket,String token,String pin,boolean probe,boolean phone,BooleanSupplier current){
  this.phone=phone;
  this.ticket=ticket;
  this.token=token;
  this.pin=pin;
  this.probe=probe;
  this.current=current;
 }
 boolean live(String id,int type){
  return type==(phone?1:2) && id!=null && id.length()==8 && ticket!=null &&
   ticket.matches(token,type,pin) && pin.startsWith(id) && current.getAsBoolean();
 }
 byte[] request(String id,int type){
  if(phone||!live(id,type))throw new IllegalStateException("Expired tablet session");
  return probe ? null : LyraDesktopProtocol.openTablet();
 }
}
