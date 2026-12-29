// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package android.content;

/** JVM-only system service injection for the NSD lifecycle checks. */
public final class Context {
    private final Object service;
    public Context(Object service){this.service=service;}
    public <T> T getSystemService(Class<T> type){return type.cast(service);}
}
