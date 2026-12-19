// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/** UniversalClipboard single-image publication. Match the actual decoder
 * format, not the file name, and never treat a preview as the image. */
public final class ClipImage {
    private ClipImage(){}
    public static final long MAX_INPUT=32L<<20, MAX_PIXELS=8L*1024*1024;
    public static final long LIFETIME_MS=300_000L;
    public static boolean advertised(int code){
        switch(code){
            case 151:case 155:case 157:case 170:case 238:case 240:case 241:case 242:return true;
            default:return false;
        }
    }
    public static boolean eligible(int code,long size){
        return advertised(code)&&size>0&&size<=MAX_INPUT;
    }
    public static boolean accepts(int code,String mime,int width,int height,boolean animated){
        if(animated||width<=0||height<=0||width>8192||height>8192||(long)width*height>MAX_PIXELS)return false;
        boolean any=code==240;
        if("image/bmp".equals(mime)||"image/x-ms-bmp".equals(mime))return any||code==151||code==170||code==238;
        if("image/jpeg".equals(mime))return any||code==155;
        if("image/png".equals(mime))return any||code==157;
        if("image/heic".equals(mime)||"image/heif".equals(mime))return any||code==241||code==242;
        return any&&"image/webp".equals(mime);
    }
    public static boolean available(long start,long now,boolean unlocked){
        return unlocked&&start>=0&&now>=start&&now-start<LIFETIME_MS;
    }
}
