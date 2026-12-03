package kr.hirest.plugman.core.platform;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Looks for what keeps an unloaded class loader alive. Only reports, never removes.
 */
public interface LeakProbe {
    /**
     * Main thread, at most 2 ms.
     */
    List<Holder> cheap(UnloadTicket t);

    /**
     * Async, low priority. Stops at the limit with what it has found.
     */
    CompletableFuture<List<Holder>> deep(UnloadTicket t, Duration limit);
}
