// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package android.util;

/** JVM-only adapter for transport warning logs; never included in the Android app. */
public final class Log {
    private Log() {}
    public static int i(String tag,String message){return w(tag,message);}
    public static int w(String tag, String message) {
        System.err.println(tag + ": " + message);
        return 0;
    }
}
