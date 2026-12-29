// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package android.os;

import java.util.*;

/** Deterministic single-thread clock. Never sleeps or posts to a real device. */
public final class Handler {
    private static final TreeMap<Long,ArrayDeque<Runnable>> tasks=new TreeMap<>();
    private static long now;
    public Handler(Looper loop){}
    public boolean postDelayed(Runnable task,long delay){
        tasks.computeIfAbsent(now+delay,t->new ArrayDeque<>()).add(task);
        return true;
    }
    public boolean post(Runnable task){return postDelayed(task,0);}
    public void removeCallbacks(Runnable task){
        for(ArrayDeque<Runnable> q:tasks.values())q.removeIf(r->r==task);
        tasks.values().removeIf(ArrayDeque::isEmpty);
    }
    public static void advance(long ms){
        long end=now+ms;
        for(int count=0;!tasks.isEmpty()&&tasks.firstKey()<=end;count++){
            if(count>10000)throw new AssertionError("callback loop");
            now=tasks.firstKey();
            Runnable r=tasks.get(now).remove();
            if(tasks.get(now).isEmpty())tasks.remove(now);
            r.run();
        }
        now=end;
    }
    public static boolean idle(){return tasks.isEmpty();}
}
