// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package com.xiaomi.miplay.report;
/** JNI compatibility only. This application does not submit vendor telemetry. */
public final class CommonReporter {
 public String getInstanceId(android.content.Context context){return "";}
 public int track(android.content.Context context,String event,java.util.Map values){return 0;}
 public void updateMetaInfoField(java.util.Map.Entry entry){}
}
