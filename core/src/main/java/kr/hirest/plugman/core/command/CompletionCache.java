package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.plan.PluginFiles;
import kr.hirest.plugman.core.platform.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What completion knows about the server. {@link #view} and {@link #loadable} answer at once from memory, on any thread;
 * they start a refresh (on main, or for the jar files on an async task) when the last one is a second old.
 */
final class CompletionCache {
    private static final Logger LOG = LoggerFactory.getLogger(CompletionCache.class);
    private static final Duration AGE = Duration.ofSeconds(1);

    record Entry(String name, PluginState state, boolean isProtected) {
    }

    record View(List<Entry> plugins, List<String> labels) {
    }

    private final Platform platform;
    private final PluginFiles files;
    private final InstantSource clock;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final AtomicReference<Instant> scanned = new AtomicReference<>();
    private volatile Instant taken;
    private volatile View view = new View(List.of(), List.of());

    CompletionCache(Platform platform, PluginFiles files, InstantSource clock) {
        this.platform = platform;
        this.files = files;
        this.clock = clock;
    }

    View view() {
        if (old(taken) && refreshing.compareAndSet(false, true)) {
            try {
                platform.tasks().main(this::refresh);
            } catch (Throwable t) {
                refreshing.set(false);
                LOG.debug("The server takes no task any more", t);
            }
        }
        return view;
    }

    /**
     * Names for {@code load}.
     */
    List<String> loadable() {
        var last = scanned.get();
        if (old(last) && scanned.compareAndSet(last, clock.instant())) {
            try {
                files.refresh();
            } catch (Throwable t) {
                LOG.debug("The server takes no task any more", t);
            }
        }
        return files.loadableNames();
    }

    private boolean old(Instant at) {
        return at == null || Duration.between(at, clock.instant()).compareTo(AGE) >= 0;
    }

    private void refresh() {
        try {
            var plugins = List.copyOf(platform.plugins());
            var labels = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            platform.commandOwners().keySet().stream().filter(label -> !label.isEmpty() && !label.contains(":")).forEach(labels::add);
            files.noteLoaded(plugins.stream().map(PluginInfo::id).toList());
            view = new View(plugins.stream().map(info -> new Entry(info.id().name(), info.state(), info.isProtected())).toList(),
                List.copyOf(labels));
        } catch (Throwable t) {
            LOG.warn("Cannot read the plugin list for completion", t);
        } finally {
            taken = clock.instant();
            refreshing.set(false);
        }
    }
}
