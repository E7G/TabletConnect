// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package com.xiaomi.mirrorcontrol;
/** JNI ABI adapter for the device-local original media runtime. */
public final class MirrorControl {
 public static volatile String lastFault="none";
 static {System.loadLibrary("HUAWEI".equalsIgnoreCase(android.os.Build.MANUFACTURER)?"mirror-jni-huawei":"mirror-jni");}
 public static void log(int level,String tag,String message){
  if(message==null)return;
  String lower=message.toLowerCase(java.util.Locale.ROOT);
  if(!(lower.contains("error")||lower.contains("fail")||lower.contains("timeout")||lower.contains("refused")))return;
  java.util.regex.Matcher at=java.util.regex.Pattern.compile("\\[([A-Za-z_][A-Za-z_0-9]*):([0-9]+)\\]").matcher(message);
  if(at.find()){lastFault=at.group()+" error="+lower.contains("error")+" fail="+lower.contains("fail")+" timeout="+lower.contains("timeout")+" refused="+lower.contains("refused");android.util.Log.w("TabletMedia",lastFault);}
 }
 public int bindSocketToNetwork(int fd,int network){return -1;}
    public native boolean changeBitrateNativeEncodeCodec(long p0, int p1);
    public native boolean closeMirrorLog();
    public native boolean closeMirrorOption(long p0);
    public native boolean closeSinkMirror(long p0);
    public native boolean closeSourceMirror(long p0);
    public native long createMirrorAudioSink(Object p0, String p1, int p2, long p3);
    public native long createMirrorAudioSource(Object p0, String p1, int p2, int p3, int p4, int p5, int p6, int p7, long p8);
    public native long createMirrorOption();
    public native boolean createNativeEncodeCodec(long p0);
    public native long createSinkMirror(Object p0, String p1, int p2, int p3, android.view.Surface p4, long p5);
    public native long createSourceMirror(Object p0, String p1, int p2, int p3, int p4, int p5, int p6, int p7, long p8);
    public native String getMirrorFace(long p0);
    public native boolean openMirrorLog(long p0);
    public native boolean pauseSourceMirror(long p0, int p1);
    public native void releaseMirrorLogInfo(long p0);
    public native boolean releaseNativeEncodeCodec(long p0);
    public native boolean releaseVideoCodec(long p0);
    public native boolean requestIDRNativeEncodeCodec(long p0);
    public native boolean resumeSourceMirror(long p0, int p1, long p2);
    public native int sendHdrStatus(long p0, int p1);
    public native int setDeviceInfo(long p0, int p1, int p2);
    public native void setMirrorLogInfo(long p0, long p1);
    public native boolean setMirrorOption(long p0, int p1, int p2);
    public native boolean setMirrorOptionByte(long p0, int p1, byte[] p2, int p3);
    public native boolean setMirrorOptionObject(long p0, int p1, Object p2);
    public native boolean setMirrorOptionString(long p0, int p1, String p2);
    public native boolean startSinkMirror(long p0);
    public native boolean startSourceMirror(long p0);
    public native boolean startWithSurfaceNativeEncodeCodec(long p0, int[] p1, Object[] p2);
    public native boolean stopNativeEncodeCodec(long p0);
    public native boolean stopSinkMirror(long p0);
    public native boolean updateOutputSurface(long p0, android.view.Surface p1);
    public native boolean writeData(long p0, boolean p1, byte[] p2, int p3, long p4);
    public native boolean writeDataWithDelayTime(long p0, boolean p1, byte[] p2, int p3, long p4, int p5);
}
