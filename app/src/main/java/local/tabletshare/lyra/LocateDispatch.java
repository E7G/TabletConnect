// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import android.os.Handler;
import android.os.SystemClock;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One worker request. Only the handler thread may inspect or stop a player. */
public final class LocateDispatch {
    public interface Operation { int run(BooleanSupplier timely); }
    private static final int START_BY = 1800, REPLY_BY = 2200;
    private final long arrival;
    private volatile boolean cancelled;
    private LocateTone.Playback created;

    private LocateDispatch(long arrival) { this.arrival = arrival; }
    private boolean timely() {
        return !cancelled && SystemClock.elapsedRealtime() - arrival < REPLY_BY;
    }
    private void rollback(Supplier<LocateTone.Playback> current, Runnable stop) {
        LocateTone.Playback owned = created;
        created = null;
        if (owned != null && current.get() == owned) stop.run();
    }

    public static int run(Handler main, int method, long arrival, BooleanSupplier allowed,
                          Supplier<LocateTone.Playback> current, Operation op,
                          Consumer<LocateTone.Playback> accepted, Runnable stop) {
        LocateDispatch req = new LocateDispatch(arrival);
        boolean start = method == CenterChannel.START;
        FutureTask<Integer> task = new FutureTask<>(() -> {
            if (!allowed.getAsBoolean() || req.cancelled ||
                    SystemClock.elapsedRealtime() - arrival > START_BY) return CenterChannel.DENIED;
            if (!start) return op.run(req::timely);
            LocateTone.Playback previous = current.get();
            int result;
            try {
                result = op.run(req::timely);
            } finally {
                LocateTone.Playback after = current.get();
                // A duplicate reuses the original player. It never owns cleanup.
                if (after != previous) req.created = after;
            }
            LocateTone.Playback playing = current.get();
            if (result != 0 || playing == null || !req.timely() || !allowed.getAsBoolean()) {
                req.rollback(current, stop);
                return result == 0 ? CenterChannel.DENIED : result;
            }
            accepted.accept(playing);
            return 0;
        });
        if (!main.post(task)) return CenterChannel.DENIED;
        try {
            long left = REPLY_BY - (SystemClock.elapsedRealtime() - arrival);
            return task.get(Math.max(0L, left), TimeUnit.MILLISECONDS);
        } catch (Exception failure) {
            req.cancelled = true;
            task.cancel(false);
            // A running FutureTask can finish even after cancel(false).
            // Queue cleanup behind it and compare exact playback identities.
            if (start) main.post(() -> req.rollback(current, stop));
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            android.util.Log.i("TabletCenter", "LOCATE_DISPATCH_END");
            return CenterChannel.DENIED;
        }
    }

    public static boolean timeout(Handler timers, long started, LocateTone.Playback player,
                                  Supplier<LocateTone.Playback> current, Runnable stop) {
        long age = SystemClock.elapsedRealtime() - started;
        return timers.postDelayed(() -> {
            if (current.get() == player) stop.run();
        }, Math.max(0L, LocateTone.LIMIT - age));
    }
}
