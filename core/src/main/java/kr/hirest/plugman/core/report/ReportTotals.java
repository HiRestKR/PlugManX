package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.model.StepTiming;

import java.util.List;

/**
 * The step timings of one operation added up. The own time of PlugManX is the main-thread time outside plugin code;
 * plugin code is counted apart, because the clock has already taken it out of the step that contains it. Wait, lock
 * and event-loop time (Velocity) never count as own time.
 */
public record ReportTotals(long ownMainNanos, long pluginNanos, long asyncNanos, long waitNanos, long lockNanos,
                           long eventLoopNanos) {
    /**
     * Own main time above this is marked.
     */
    public static final long SLOW_NANOS = 50_000_000L;

    public static ReportTotals of(List<StepTiming> timings) {
        long own = 0, plugin = 0, async = 0, wait = 0, lock = 0, loop = 0;
        for (var timing : timings) {
            if (timing.pluginCode()) plugin += timing.mainNanos();
            else own += timing.mainNanos();
            async += timing.asyncNanos();
            wait += timing.waitNanos();
            lock += timing.lockNanos();
            loop += timing.eventLoopNanos();
        }
        return new ReportTotals(own, plugin, async, wait, lock, loop);
    }

    public boolean slow() {
        return slow(ownMainNanos);
    }

    /**
     * Strictly more than 50 ms.
     */
    public static boolean slow(long mainNanos) {
        return mainNanos > SLOW_NANOS;
    }

    /**
     * Tenths of a millisecond, rounded.
     */
    public static long tenths(long nanos) {
        return Math.round(Math.max(0, nanos) / 100_000.0);
    }

    /**
     * Milliseconds with one decimal, for example {@code 12.3}.
     */
    public static String ms(long nanos) {
        var tenths = tenths(nanos);
        return tenths / 10 + "." + tenths % 10;
    }
}
