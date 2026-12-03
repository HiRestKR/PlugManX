package kr.hirest.plugman.paper.registry;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Lets logins wait while a registry is written (06 A12). Registered as a listener once, for as long as the plugin is
 * enabled; it does nothing while no hold is open. A login waits on its own login thread, at most for the limit, and then
 * goes on. Only the main thread opens and closes holds.
 */
public final class LoginHold implements Listener {
    private static final Duration LIMIT = Duration.ofSeconds(2);

    private final Duration limit;
    private volatile CountDownLatch open;

    public LoginHold() {
        this(LIMIT);
    }

    LoginHold(Duration limit) {
        this.limit = Objects.requireNonNull(limit, "limit");
    }

    /** Closing lets the waiting logins go on. */
    interface Held extends AutoCloseable {
        @Override
        void close();
    }

    Held hold() {
        if (open != null) throw new IllegalStateException("logins are held already");
        var latch = new CountDownLatch(1);
        open = latch;
        return () -> {
            open = null;
            latch.countDown();
        };
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        await();
    }

    /** Any thread but the main one. */
    void await() {
        var latch = open;
        if (latch == null) return;
        try {
            latch.await(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
