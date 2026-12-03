package kr.hirest.plugman.paper.wire;

import io.papermc.paper.event.server.ServerResourcesReloadedEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * After any data reload the command tree is new: the command package drops what it knew about the old one and gives
 * yielded labels back. When that changed a label, the commands are sent once more, because the server sent them before
 * this event. Main thread.
 */
final class ReloadListener implements Listener {
    private final BooleanSupplier reapply;
    private final Runnable resend;

    /**
     * @param reapply true when clients must get the tree again
     */
    ReloadListener(BooleanSupplier reapply, Runnable resend) {
        this.reapply = Objects.requireNonNull(reapply, "reapply");
        this.resend = Objects.requireNonNull(resend, "resend");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void reloaded(ServerResourcesReloadedEvent event) {
        reloaded();
    }

    void reloaded() {
        if (reapply.getAsBoolean()) resend.run();
    }
}
