# TabletConnect contributors, 2026. See NOTICE.md.
"""Offline PcDirect callback replay. Run after assembleRelease and test.ps1.
Uses actual Kotlin release classes with deterministic JVM-only Android stubs.
"""
import os
from pathlib import Path
import re
import subprocess
import tempfile

project = Path(__file__).resolve().parents[2]
kotlin = project / "app/build/tmp/kotlin-classes/release"
java = project / "checks/build/jvm-tests/classes"
sdk = Path(os.environ["ANDROID_HOME"]) / "platforms/android-37.0/android.jar"
gradle = Path(os.getenv("GRADLE_USER_HOME", Path.home() / ".gradle"))
plugins = (project / "build.gradle.kts").read_text(encoding="utf-8")
version = re.search(r'org\.jetbrains\.kotlin\.android"\) version "([^"]+)"', plugins)[1]
stdlib = next((gradle / "caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib" / version)
              .glob(f"*/kotlin-stdlib-{version}.jar"), None)
if not stdlib or not sdk.is_file():
    raise SystemExit("Check ANDROID_HOME, GRADLE_USER_HOME and build :app:assembleRelease first")
for source, binary in [
    ("PcDirect.kt", kotlin / "local/tabletshare/PcDirect.class"),
    ("lyra/DirectUpgrade.java", java / "local/tabletshare/lyra/DirectUpgrade.class")
]:
    if not binary.is_file() or binary.stat().st_mtime < (project / "app/src/main/java/local/tabletshare" / source).stat().st_mtime:
        raise SystemExit("Rebuild first: " + source)

sources = {
"android.os.Handler": """
import java.util.*;
public class Handler {
 public static long now;
 private static final TreeMap<Long,ArrayDeque<Runnable>> q=new TreeMap<>();
 public Handler(Looper l){}
 public Looper getLooper(){return Looper.getMainLooper();}
 public boolean post(Runnable r){return postDelayed(r,0);}
 public boolean postDelayed(Runnable r,long ms){
  q.computeIfAbsent(now+ms,k->new ArrayDeque<>()).add(r);return true;
 }
 public static void advance(long ms){
  long end=now+ms;
  for(int i=0;!q.isEmpty()&&q.firstKey()<=end;i++){
   if(i>2000)throw new AssertionError("runaway callbacks");
   now=q.firstKey();ArrayDeque<Runnable> list=q.get(now);
   Runnable next=list.remove();if(list.isEmpty())q.remove(now);next.run();
  }
  now=end;
 }
}
""",
"android.os.Looper": """
public class Looper { public static Looper getMainLooper(){return new Looper();} }
""",
"android.os.SystemClock": """
public class SystemClock {public static long elapsedRealtime(){return Handler.now;}}
""",
"android.os.Build": """
public class Build {public static class VERSION {public static int SDK_INT=37;}}
""",
"android.content.Context": """
import android.net.wifi.p2p.WifiP2pManager;
public class Context {
 public WifiP2pManager manager=new WifiP2pManager();
 public boolean grant=true;
 public int checkSelfPermission(String permission){return grant?0:-1;}
 public <T>T getSystemService(Class<T> type){return type.cast(manager);}
 public java.util.concurrent.Executor getMainExecutor(){return Runnable::run;}
}
""",
"android.net.wifi.p2p.WifiP2pGroup": """
public class WifiP2pGroup {
 private final String name;
 public WifiP2pGroup(String name){this.name=name;}
 public String getNetworkName(){return name;}
 public boolean isGroupOwner(){return false;}
}
""",
"android.net.wifi.p2p.WifiP2pInfo": """
public class WifiP2pInfo {
 public boolean groupFormed,isGroupOwner;
 public java.net.InetAddress groupOwnerAddress;
}
""",
"android.net.wifi.p2p.WifiP2pConfig": """
public class WifiP2pConfig {
 public static class Builder {
  public Builder setNetworkName(String s){return this;}
  public Builder setPassphrase(String s){return this;}
  public Builder enablePersistentMode(boolean on){if(on)throw new AssertionError();return this;}
  public WifiP2pConfig build(){return new WifiP2pConfig();}
 }
}
""",
"android.net.wifi.p2p.WifiP2pManager": """
import android.content.Context;
import android.os.Looper;
public class WifiP2pManager {
 public int connects,removals,cancels,closes,listeners;
 public WifiP2pGroup group;
 public ActionListener pending,removal,cancellation;
 public boolean deferCancel;
 public final WifiP2pInfo info=new WifiP2pInfo();
 public interface WifiP2pListener {}
 public interface ChannelListener {void onChannelDisconnected();}
 public interface ActionListener {void onSuccess();void onFailure(int r);}
 public interface GroupInfoListener {void onGroupInfoAvailable(WifiP2pGroup group);}
 public interface ConnectionInfoListener {void onConnectionInfoAvailable(WifiP2pInfo info);}
 public class Channel {public void close(){closes++;}}
 public Channel initialize(Context app,Looper loop,ChannelListener cb){return new Channel();}
 public void registerWifiP2pListener(java.util.concurrent.Executor e,WifiP2pListener cb){listeners++;}
 public void unregisterWifiP2pListener(WifiP2pListener cb){listeners--;}
 public void requestGroupInfo(Channel c,GroupInfoListener cb){cb.onGroupInfoAvailable(group);}
 public void requestConnectionInfo(Channel c,ConnectionInfoListener cb){cb.onConnectionInfoAvailable(info);}
 public void connect(Channel c,WifiP2pConfig config,ActionListener cb){connects++;pending=cb;}
 public void removeGroup(Channel c,ActionListener cb){removals++;removal=cb;}
 public void cancelConnect(Channel c,ActionListener cb){
  cancels++;cancellation=cb;if(!deferCancel)cb.onSuccess();
 }
}
""",
"local.tabletshare.lyra.DirectReplay": """
import android.content.Context;
import android.net.wifi.p2p.*;
import static android.os.Handler.advance;
import local.tabletshare.PcDirect;
import kotlin.Unit;
public class DirectReplay {
 static Context c=new Context();
 static WifiP2pManager m=c.manager;
 static final String name="DIRECT-xyFixture";
 static java.net.Inet4Address owner;
 static PcDirect join(){
  PcDirect link=new PcDirect(c,null,s->Unit.INSTANCE,()->true);
  link.begin(new DirectUpgrade.Offer(name,"fixture-only",owner,0,new byte[0]));
  advance(0);return link;
 }
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 static void cancelRace(int scenario)throws Exception{
  int before=m.removals,started=m.connects,cancelled=m.cancels,closed=m.closes;
  m.deferCancel=true;
  PcDirect joining=join();check(m.connects==started+1);
  joining.close();m.pending.onSuccess();advance(0);
  check(m.cancels==cancelled+1&&m.closes==closed);
  WifiP2pManager.ActionListener reply=m.cancellation;
  // The first group query saw nothing, then a group formed before CANCEL_CONNECT.
  m.group=new WifiP2pGroup(scenario==1?"DIRECT-xyUnrelated":name);
  m.info.groupFormed=scenario!=2;
  m.info.isGroupOwner=scenario==3;
  m.info.groupOwnerAddress=scenario==4?java.net.InetAddress.getByName("127.0.0.2"):owner;
  if(scenario==5)c.grant=false;
  if(scenario==6)advance(3100);
  if(scenario==7)reply.onSuccess();else reply.onFailure(2);
  reply.onFailure(2);advance(0);
  if(scenario==0){
   if(m.removals!=before+1||m.closes!=closed)
    throw new AssertionError("cancel lost race: matching group not released exactly once");
   PcDirect next=join();advance(100);check(m.connects==started+1);
   m.removal.onSuccess();advance(150);check(m.connects==started+1);
   m.group=null;m.info.groupFormed=false;advance(160);
   check(m.connects==started+2&&m.closes==closed+1&&next.failure()==null);
   reply.onFailure(2);next.close();m.pending.onFailure(2);advance(0);
   check(m.removals==before+1&&m.closes==closed+2);
  }else{
   advance(3200);check(m.removals==before&&m.closes==closed+1);
  }
  c.grant=true;m.group=null;m.info.groupFormed=m.info.isGroupOwner=false;
  check(m.listeners==0&&m.cancels==cancelled+1);
 }
 public static void main(String[] args)throws Exception{
  owner=(java.net.Inet4Address)java.net.InetAddress.getByAddress(new byte[]{127,0,0,1});
  int api=android.os.Build.VERSION.SDK_INT=Integer.parseInt(args[0]);
  PcDirect a=join();check(m.connects==1&&m.listeners==(api>=36?1:0));
  PcDirect busy=join();check(busy.failure()!=null&&m.connects==1);
  busy.close();advance(0);check(m.closes==0);
  // Android accepts the request after close() but before its posted cleanup.
  a.close();m.group=new WifiP2pGroup(name);m.pending.onSuccess();advance(0);
  check(m.removals==1&&m.listeners==0);
  PcDirect b=join();advance(100);check(m.connects==1&&b.failure()==null);
  WifiP2pManager.ActionListener old=m.removal;
  old.onSuccess();advance(400);check(m.connects==1&&m.removals==1);
  m.group=null;advance(160);check(m.connects==2&&m.closes==1);
  old.onSuccess();advance(3100);check(m.closes==1&&m.cancels==0);
  b.close();m.group=new WifiP2pGroup("DIRECT-xyForeign");
  m.pending.onSuccess();advance(0);
  check(m.removals==1&&m.cancels==0&&m.closes==2);
  PcDirect foreign=join();check(foreign.failure()!=null&&m.connects==2);
  foreign.close();advance(0);m.group=null;
  PcDirect stalled=join();stalled.close();advance(0);
  WifiP2pManager.ActionListener late=m.pending;
  PcDirect revoked=join();c.grant=false;advance(100);revoked.close();advance(0);
  c.grant=true;
  PcDirect expired=join();advance(3600);check(expired.failure()!=null);
  expired.close();advance(7000);check(m.connects==3&&m.closes==4);
  PcDirect last=join();check(m.connects==4);
  late.onSuccess();advance(0);check(m.cancels==0&&m.removals==1);
  last.close();m.pending.onSuccess();advance(12000);
  check(m.closes==5&&m.listeners==0&&m.cancels==1&&m.removals==1);
  // A lost removal callback must not issue another remove or take over
  // the group which is still present after our cleanup deadline.
  PcDirect overdue=join();overdue.close();m.group=new WifiP2pGroup(name);
  m.pending.onSuccess();advance(0);
  check(m.removals==2);WifiP2pManager.ActionListener missing=m.removal;
  PcDirect waiting=join();advance(2900);check(m.connects==5&&waiting.failure()==null);
  advance(200);check(m.connects==5&&waiting.failure()!=null);
  waiting.close();advance(0);m.group=null;
  PcDirect recovered=join();missing.onSuccess();advance(0);
  check(m.connects==6&&m.removals==2&&m.closes==7);
  recovered.close();m.pending.onFailure(2);advance(12000);
  check(m.closes==8&&m.listeners==0&&m.removals==2&&m.cancels==1);
  for(int scenario=0;scenario<8;scenario++)cancelRace(scenario);
  System.out.println("PASS PcDirect simulated API "+api+": busy, late success, single removal, "+
    "delayed disappearance, foreign group, revocation, timeout, stale callbacks, cancel race, clean handoff");
 }
}
"""
}

with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    files = []
    for key, body in sources.items():
        package, name = key.rsplit(".", 1)
        file = root / (name + ".java")
        file.write_text("package " + package + ";\n" + body, encoding="utf-8")
        files.append(file)
    cp = os.pathsep.join(str(p) for p in (root, kotlin, java, stdlib, sdk))
    jdk = Path(os.environ["JAVA_HOME"]) / "bin"
    subprocess.run([jdk/"javac", "-proc:none", "-cp", cp, "-d", root, *files],check=True)
    for api in ("34", "36", "37"):
        subprocess.run([jdk/"java", "-cp", cp, "local.tabletshare.lyra.DirectReplay",api],check=True)
