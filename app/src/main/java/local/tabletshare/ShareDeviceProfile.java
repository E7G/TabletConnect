// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Display metadata for the legacy Mi Share BLE discovery protocol. */
public final class ShareDeviceProfile {
 public static final String[] LABELS={"Xiaomi Pad（通用平板）","Xiaomi Pad 6","Xiaomi Pad 6 Pro","Xiaomi Pad 6S Pro 12.4","通用设备"};
 private static final int[] MODELS={0x4000,0x4004,0x4005,0x4006,0xffff};
 public final String name;public final int preset,brand,model;
 public ShareDeviceProfile(String name,int preset){if(name==null||name.trim().isEmpty()||name.getBytes(StandardCharsets.UTF_8).length>16||name.matches("(?s).*\\p{Cntrl}.*"))throw new IllegalArgumentException("设备名称需为 1–16 字节，中文通常最多 5 个字");if(preset<0||preset>=MODELS.length)throw new IllegalArgumentException("无效设备型号");this.name=name.trim();this.preset=preset;brand=preset==4?0xff:30;model=MODELS[preset];}
 public String brandService(){return uuid(brand);}
 public String modelService(){return uuid(((model&255)<<8)|((model>>>8)&255));}
 private static String uuid(int value){return String.format(Locale.ROOT,"%08x-0000-1000-8000-00805f9b34fb",value);}
 public byte[] details(int id){if(id<0||id>65535)throw new IllegalArgumentException("Invalid BLE id");byte[] result=new byte[27];result[8]=(byte)(id>>>8);result[9]=(byte)id;byte[] text=name.getBytes(StandardCharsets.UTF_8);System.arraycopy(text,0,result,10,text.length);result[26]=1;return result;}
}
