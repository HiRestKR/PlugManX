package kr.hirest.plugman.paper;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.minecraft.server.MinecraftServer;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * The real server behind {@link PaperTasks}: the global region scheduler runs main tasks one tick later, the async
 * scheduler runs the rest. Schedulers throw when the plugin is disabled; that reaches the caller.
 */
final class ServerHost implements PaperTasks.Host {
    private final Plugin plugin;

    ServerHost(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public ScheduledTask globalTick(Runnable r) {
        return plugin.getServer().getGlobalRegionScheduler().run(plugin, task -> r.run());
    }

    @Override
    public void async(Runnable r) {
        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> r.run());
    }

    @Override
    public void asyncLater(Duration delay, Runnable r) {
        plugin.getServer().getAsyncScheduler().runDelayed(plugin, task -> r.run(), delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** A stopping server does not pause, and would run the task on the calling thread. */
    @Override
    public void onServerThread(Runnable r) {
        if (plugin.getServer().isPrimaryThread()) r.run();
        else if (!plugin.getServer().isStopping()) MinecraftServer.getServer().execute(r);
    }

    @Override
    public void allowPausing(boolean allowed) {
        plugin.getServer().allowPausing(plugin, allowed);
    }
}
