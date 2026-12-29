// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package android.os;

public final class Looper {
    private static final Looper MAIN=new Looper();
    public static Looper getMainLooper(){return MAIN;}
}
