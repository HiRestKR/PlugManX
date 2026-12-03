package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.util.Files2;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * {@code jars/index.json}: which jar is the running one of a plugin, where it came from and which older ones are kept.
 * Readers see an immutable snapshot and never wait; writers are serialised (the monitor of this object guards the file
 * and the published snapshot) and write the file in one atomic move. A damaged file is moved aside and the store starts
 * empty (when it cannot be moved aside, the store stays read-only and replaces nothing); a stored file that is gone or has the wrong size is dropped. Nothing is written before {@link #load} succeeded
 * or after {@link #close}, so a store that could not read its index never replaces it.
 */
final class StoreIndex {
    static final long MB = 1024L * 1024L;
    private static final String FILE = "index.json";

    /**
     * @param version empty for a jar that was kept without ever being a running one
     */
    record Meta(String version, long size, Instant capturedAt) {
    }

    /**
     * @param running the sha of the running jar, or null
     * @param origin  where that jar lay in plugins/, or null
     * @param stamp   what the file looked like that the running jar was copied from ({@link RunningLinks#text}), or null
     * @param history older jars, newest first
     */
    record Entry(String name, String running, String origin, String stamp, List<String> history) {
        Entry {
            history = List.copyOf(history);
        }
    }

    record Snapshot(Map<String, Entry> plugins, Map<String, Meta> jars) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of());

        Snapshot {
            plugins = Collections.unmodifiableMap(new LinkedHashMap<>(plugins));
            jars = Collections.unmodifiableMap(new LinkedHashMap<>(jars));
        }

        Snapshot withJar(String sha, Meta meta) {
            var all = new LinkedHashMap<>(jars);
            var old = all.get(sha);
            if (old == null) all.put(sha, meta);
            else if (old.version().isEmpty() && !meta.version().isEmpty()) all.put(sha, new Meta(meta.version(), old.size(), old.capturedAt()));
            return new Snapshot(plugins, all);
        }

        /**
         * @param origin null keeps the recorded one
         */
        /**
         * The plugin's jar lies at another place in plugins/ now.
         */
        Snapshot rebased(PluginId id, String origin) {
            var old = plugins.get(key(id));
            if (old == null) return this;
            var all = new LinkedHashMap<>(plugins);
            all.put(key(id), new Entry(old.name(), old.running(), origin, old.stamp(), old.history()));
            return new Snapshot(all, jars);
        }

        Snapshot running(PluginId id, String sha, String origin) {
            return running(id, sha, origin, null);
        }

        Snapshot running(PluginId id, String sha, String origin, String stamp) {
            var old = plugins.get(key(id));
            var history = new ArrayList<String>();
            if (old != null && old.running() != null && !old.running().equals(sha) && jars.containsKey(old.running())) history.add(old.running());
            if (old != null) for (var older : old.history()) if (!older.equals(sha) && !history.contains(older)) history.add(older);
            var all = new LinkedHashMap<>(plugins);
            all.put(key(id), new Entry(id.name(), sha, origin != null ? origin : old == null ? null : old.origin(), stamp, history));
            return new Snapshot(all, jars);
        }

        /**
         * The stored running jar is not what runs any more: it becomes the newest of the older jars.
         */
        Snapshot unlinked(PluginId id) {
            var old = plugins.get(key(id));
            if (old == null || old.running() == null) return this;
            var history = new ArrayList<String>();
            history.add(old.running());
            for (var older : old.history()) if (!older.equals(old.running())) history.add(older);
            var all = new LinkedHashMap<>(plugins);
            all.put(key(id), new Entry(old.name(), null, old.origin(), null, history));
            return new Snapshot(all, jars);
        }

        /**
         * The file the running jar was copied from was restored byte for byte and looks different now.
         */
        Snapshot restamped(PluginId id, String was, String now) {
            var old = plugins.get(key(id));
            if (old == null || old.stamp() == null || !old.stamp().equals(was)) return this;
            var all = new LinkedHashMap<>(plugins);
            all.put(key(id), new Entry(old.name(), old.running(), old.origin(), now, old.history()));
            return new Snapshot(all, jars);
        }

        Snapshot kept(PluginId id, String sha) {
            var old = plugins.get(key(id));
            if (old != null && sha.equals(old.running())) return this;
            var history = new ArrayList<String>();
            history.add(sha);
            if (old != null) for (var older : old.history()) if (!older.equals(sha)) history.add(older);
            var all = new LinkedHashMap<>(plugins);
            all.put(key(id), new Entry(id.name(), old == null ? null : old.running(), old == null ? null : old.origin(),
                old == null ? null : old.stamp(), history));
            return new Snapshot(all, jars);
        }

        Snapshot without(Collection<String> shas) {
            var gone = new HashSet<>(shas);
            var left = new LinkedHashMap<>(jars);
            gone.forEach(left::remove);
            var all = new LinkedHashMap<String, Entry>();
            for (var e : plugins.entrySet()) {
                var entry = e.getValue();
                var history = entry.history().stream().filter(sha -> !gone.contains(sha)).toList();
                var running = gone.contains(entry.running()) ? null : entry.running();
                all.put(e.getKey(), new Entry(entry.name(), running, entry.origin(), running == null ? null : entry.stamp(), history));
            }
            return new Snapshot(all, left);
        }

        Set<String> running() {
            var shas = new HashSet<String>();
            for (var entry : plugins.values()) if (entry.running() != null) shas.add(entry.running());
            return shas;
        }

        Set<String> referenced() {
            var shas = running();
            for (var entry : plugins.values()) shas.addAll(entry.history());
            return shas;
        }
    }

    private final Path folder;
    private final Path file;
    private final InstantSource clock;
    private final Consumer<Reason> console;
    private final Mover mover;
    private volatile Snapshot snapshot = Snapshot.EMPTY;
    private volatile boolean writable;

    /**
     * Moves a damaged index aside; tests replace it to make that fail.
     */
    @FunctionalInterface
    interface Mover {
        void move(Path from, Path to) throws IOException;
    }

    StoreIndex(Path folder, InstantSource clock, Consumer<Reason> console) {
        this(folder, clock, console, Files::move);
    }

    StoreIndex(Path folder, InstantSource clock, Consumer<Reason> console, Mover mover) {
        this.mover = mover;
        this.folder = folder;
        file = folder.resolve(FILE);
        this.clock = clock;
        this.console = console;
    }

    static String key(PluginId id) {
        return id.name().toLowerCase(Locale.ROOT);
    }

    Snapshot snapshot() {
        return snapshot;
    }

    /**
     * Writes the changed index, then publishes it. When the write fails the old snapshot stays.
     */
    synchronized void update(UnaryOperator<Snapshot> change) throws IOException {
        if (!writable) throw new IOException("the jar store is read-only");
        var next = change.apply(snapshot);
        if (next.equals(snapshot)) return;
        Files2.write(file, json(next));
        snapshot = next;
    }

    /**
     * Whether the index was loaded by this store and may be written.
     */
    boolean writable() {
        return writable;
    }

    /**
     * Nothing is written from now on. Waits only for an index write that is running.
     */
    synchronized void close() {
        writable = false;
    }

    /**
     * Reads the file and repairs what it finds. Never throws; problems go to the console, and the index then stays
     * read-only with what could be read.
     */
    synchronized void load() {
        try {
            Files.createDirectories(folder);
            snapshot = readFile();
            var repaired = reconcile(snapshot);
            Files2.write(file, json(repaired));
            snapshot = repaired;
            writable = true;
        } catch (IOException | DirectoryIteratorException e) {
            console.accept(new Reason(MessageKey.STORE_FAILED, List.of(e.toString())));
        }
    }

    /**
     * Another store owns the folder: shows what its index says and repairs nothing.
     */
    synchronized void read() {
        try {
            if (Files.exists(file)) snapshot = parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            console.accept(new Reason(MessageKey.STORE_FAILED, List.of(e.toString())));
        }
    }

    private Snapshot readFile() throws IOException {
        if (Files.notExists(file)) return Snapshot.EMPTY;
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            console.accept(new Reason(MessageKey.STORE_INDEX_BROKEN, List.of()));
            mover.move(file, Files2.backupPath(folder, FILE + ".broken", clock.instant()));
            return Snapshot.EMPTY;
        }
    }

    private Snapshot reconcile(Snapshot read) throws IOException {
        var jars = new LinkedHashMap<String, Meta>();
        var bad = new HashSet<String>();
        for (var e : read.jars().entrySet()) {
            try {
                if (Files.size(folder.resolve(e.getKey() + ".jar")) == e.getValue().size()) jars.put(e.getKey(), e.getValue());
                else bad.add(e.getKey());
            } catch (IOException missing) {
                bad.add(e.getKey());
            }
        }
        try (var children = Files.newDirectoryStream(folder)) {
            for (var child : children) {
                var name = child.getFileName().toString();
                if (!Files.isRegularFile(child)) continue;
                if (name.endsWith(".part")) {
                    Files.deleteIfExists(child);
                } else if (name.endsWith(".jar")) {
                    var sha = name.substring(0, name.length() - 4);
                    if (bad.contains(sha)) Files.deleteIfExists(child);
                    else if (IndexJson.SHA.matcher(sha).matches() && !jars.containsKey(sha))
                        jars.put(sha, new Meta("", Files.size(child), Files.getLastModifiedTime(child).toInstant()));
                }
            }
        }
        return new Snapshot(read.plugins(), jars).without(bad);
    }

    static Snapshot parse(String text) {
        return IndexJson.parse(text);
    }

    static String json(Snapshot snapshot) {
        return IndexJson.json(snapshot);
    }
}
