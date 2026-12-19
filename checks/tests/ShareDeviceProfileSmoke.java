// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;
import java.util.Arrays;
public final class ShareDeviceProfileSmoke {
 public static void main(String[] args){
  ShareDeviceProfile pad=new ShareDeviceProfile("TabletConnect",0);
  if(pad.brand!=30||pad.model!=0x4000||!pad.brandService().equals("0000001e-0000-1000-8000-00805f9b34fb")||!pad.modelService().equals("00000040-0000-1000-8000-00805f9b34fb"))throw new AssertionError("Original generic tablet UUID byte order");
  ShareDeviceProfile pad6=new ShareDeviceProfile("测试平板",1);if(!pad6.modelService().startsWith("00000440"))throw new AssertionError("Pad 6 code byte order");byte[] details=pad6.details(0xabcd);byte[] name="测试平板".getBytes(java.nio.charset.StandardCharsets.UTF_8);if(details.length!=27||(details[8]&255)!=0xab||(details[9]&255)!=0xcd||details[26]!=1||!Arrays.equals(name,Arrays.copyOfRange(details,10,10+name.length)))throw new AssertionError("BLE identity and UTF8 name offsets");
  if(new ShareDeviceProfile("Generic",4).brand!=255||!new ShareDeviceProfile("Generic",4).modelService().startsWith("0000ffff"))throw new AssertionError("Generic compatibility preset");
  for(String invalid:new String[]{"","  ","六个中文名字","name\n"})try{new ShareDeviceProfile(invalid,0);throw new AssertionError("Invalid name accepted");}catch(IllegalArgumentException expected){}
  try{new ShareDeviceProfile("Pad",99);throw new AssertionError("Invalid model accepted");}catch(IllegalArgumentException expected){}
  System.out.println("PASS original BLE brand/model byte order, tablet codes, ID offsets, UTF8 name and validation");
 }
}
