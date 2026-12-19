// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package com.xiaomi.mirrorcontrol;
/** Exact callback ABI looked up by the device's original native sink. */
public abstract class MirrorControlSink {
 public abstract void onSinkConnected();
 public abstract void onSinkDisconnected();
 public abstract void onSinkError(int code,int extra);
 public abstract void onSinkInfo(int code,long value);
 public abstract void onSinkInfo(int code,long value,long extra);
 public abstract void onSinkTsStreamData(byte[] data);
}
