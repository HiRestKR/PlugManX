package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.velocity.clean.Cleaners;
import kr.hirest.plugman.velocity.probe.HolderText;
import kr.hirest.plugman.velocity.probe.Masking;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;

/**
 * Looks for what keeps an unloaded class loader alive. The cheap look counts the proxy's registries again and asks the
 * threads, engine thread; it changes nothing. The deep look is a part of its own.
 */
public final class VelocityLeakProbe implements LeakProbe {
    /** The deep look; async, low priority. */
    @FunctionalInterface
    public interface Deep {
        CompletableFuture<List<Holder>> look(UnloadTicket ticket, Duration limit);
    }

    private final Cleaners cleaners;
    private final Deep deep;

    public VelocityLeakProbe(Cleaners cleaners, Deep deep) {
        this.cleaners = Objects.requireNonNull(cleaners, "cleaners");
        this.deep = Objects.requireNonNull(deep, "deep");
    }

    /** A probe whose deep look finds nothing. */
    public static VelocityLeakProbe cheapOnly(Cleaners cleaners) {
        return new VelocityLeakProbe(cleaners, (ticket, limit) -> CompletableFuture.completedFuture(List.of()));
    }

    @Override
    public List<Holder> cheap(UnloadTicket t) {
        var holders = new ArrayList<Holder>();
        for (var reference : t.loaders()) {
            var loader = reference.get();
            if (loader != null) look(loader, holders);
        }
        return holders;
    }

    @Override
    public CompletableFuture<List<Holder>> deep(UnloadTicket t, Duration limit) {
        return deep.look(t, limit);
    }

    private void look(ClassLoader loader, List<Holder> holders) {
        count(HolderText.GROUP_LOADER_LIST, () -> cleaners.internals().plugins().loaders().contains(loader) ? 1 : 0, holders);
        count(HolderText.GROUP_EVENT_CACHES, () -> cleaners.caches().remaining(loader, null), holders);
        count(HolderText.GROUP_PERMISSION_FUNCTIONS, () -> cleaners.permissions().remaining(loader), holders);
        count(HolderText.GROUP_STATICS, () -> cleaners.statics().remaining(loader), holders);
        for (var thread : ThreadSample.all()) {
            try {
                if (thread.getClass().getClassLoader() == loader) {
                    holders.add(HolderText.THREAD_CLASS.holder(true, Masking.safe(thread.getName()), thread.getClass().getName()));
                } else if (thread.getContextClassLoader() == loader) {
                    holders.add(HolderText.THREAD_CONTEXT.holder(true, Masking.safe(thread.getName())));
                }
            } catch (RuntimeException refused) {
                holders.add(HolderText.NOT_CHECKED_FAILED.holder(false, HolderText.GROUP_THREADS, refused.getClass().getName()));
            }
        }
    }

    private static void count(HolderText group, IntSupplier remaining, List<Holder> holders) {
        try {
            var left = remaining.getAsInt();
            if (left > 0) holders.add(HolderText.REGISTRY.holder(true, group, left));
        } catch (RuntimeException changing) {
            holders.add(HolderText.NOT_CHECKED_FAILED.holder(false, group, PlainCause.text(changing)));
        }
    }
}
