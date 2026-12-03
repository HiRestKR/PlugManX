package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Keeps the store inside its limits: older jars beyond {@code keepPrevious} go first, then the oldest of what is left
 * until the total fits {@code maxTotalMb}. A running or pinned jar is never deleted. Callers hold the file lock.
 */
final class StorePruner {
    private final StoreIndex index;
    private final Path jars;
    private final Supplier<ConfigValues.JarStore> limits;
    private final Predicate<String> pinned;
    private final Consumer<Reason> console;

    StorePruner(StoreIndex index, Path jars, Supplier<ConfigValues.JarStore> limits, Predicate<String> pinned,
                Consumer<Reason> console) {
        this.index = index;
        this.jars = jars;
        this.limits = limits;
        this.pinned = pinned;
        this.console = console;
    }

    /**
     * @param reserve   bytes that are still to be added; they must fit too
     * @param evictable running jars that may go too, because a newer one takes their place
     * @return whether the total plus the reserve fits the limit now
     */
    boolean prune(long reserve, Set<String> evictable) throws IOException {
        var limit = limits.get();
        var max = Math.max(0, limit.maxTotalMb()) * StoreIndex.MB;
        var keep = Math.max(0, limit.keepPrevious());
        var snapshot = index.snapshot();
        var plugins = new LinkedHashMap<String, StoreIndex.Entry>();
        var drop = new LinkedHashSet<String>();
        for (var e : snapshot.plugins().entrySet()) {
            var entry = e.getValue();
            var history = new ArrayList<String>();
            var counted = 0;
            for (var sha : entry.history()) {
                if (pinned.test(sha)) history.add(sha);
                else if (counted++ < keep) history.add(sha);
                else drop.add(sha);
            }
            plugins.put(e.getKey(), new StoreIndex.Entry(entry.name(), entry.running(), entry.origin(), entry.stamp(), history));
        }
        var trimmed = new StoreIndex.Snapshot(plugins, snapshot.jars());
        drop.removeAll(trimmed.referenced());
        var left = new LinkedHashMap<>(snapshot.jars());
        drop.forEach(left::remove);
        var total = left.values().stream().mapToLong(StoreIndex.Meta::size).sum();
        if (total + reserve > max) {
            var running = new HashSet<>(trimmed.running());
            running.removeAll(evictable);
            List<String> oldestFirst = left.entrySet().stream()
                .filter(e -> !running.contains(e.getKey()) && !pinned.test(e.getKey()))
                .sorted(Comparator.comparing((Map.Entry<String, StoreIndex.Meta> e) -> e.getValue().capturedAt()))
                .map(Map.Entry::getKey).toList();
            for (var sha : oldestFirst) {
                if (total + reserve <= max) break;
                total -= left.remove(sha).size();
                drop.add(sha);
            }
        }
        var result = trimmed.without(drop);
        index.update(current -> result);
        for (var sha : drop) delete(sha);
        return total + reserve <= max;
    }

    private void delete(String sha) {
        try {
            Files.deleteIfExists(jars.resolve(sha + ".jar"));
        } catch (IOException e) {
            console.accept(new Reason(MessageKey.STORE_FAILED, List.of(e.toString())));
        }
    }
}
