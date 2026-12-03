package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.PluginId;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which file every running plugin was loaded from, as this run of the server saw it at enable (contract rule 7), and
 * whether the stored "running" jar of a plugin is a copy of exactly that file. A stored jar is a rollback source only
 * while this link holds: another file at enable, a restart with a new jar or a skipped capture ends it. Any thread; the
 * only file access is the one stat call of {@link #record}.
 */
final class RunningLinks {
    /**
     * @param stamp null when the file could not be read at enable
     * @param link  the stamp that the index records for this instance: the one of the jar in plugins/ for a copy of it
     *              (so that the link survives a restart), else the stamp itself
     */
    private record Live(Path jar, JarStamp stamp, JarStamp link) {
    }

    private record Displaced(JarStamp stamp, String sha256) {
    }

    /**
     * A displaced file came back byte for byte: these plugins were loaded from it and keep their link.
     */
    record Renewal(String was, String now, List<PluginId> ids) {
    }

    private final Path jars;
    private final JarStamp.Reader reader;
    private final ConcurrentHashMap<PluginId, Live> live = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Path, Displaced> displaced = new ConcurrentHashMap<>();

    RunningLinks(Path jars, JarStamp.Reader reader) {
        this.jars = jars;
        this.reader = reader;
    }

    /**
     * The plugin was enabled from this file just now. One stat call.
     *
     * @param originStamp for a copy of a jar in plugins/: how that jar looked around the copy, else null
     */
    void record(PluginId id, Path jar, JarStamp originStamp) {
        var path = jar.toAbsolutePath().normalize();
        JarStamp stamp;
        try {
            stamp = reader.read(path);
        } catch (IOException e) {
            stamp = null;
        }
        live.put(id, new Live(path, stamp, stamp == null || originStamp == null ? stamp : originStamp));
    }

    /**
     * The platform says the plugin runs from this file of the store itself (after a rollback). No file access.
     */
    void runsFromStore(PluginId id, Path storeFile) {
        live.compute(id, (key, old) -> old != null && old.jar().equals(storeFile) ? old : new Live(storeFile, null, null));
    }

    /**
     * The stamp taken at enable, or null when there is none.
     */
    JarStamp stamp(PluginId id) {
        var now = live.get(id);
        return now == null ? null : now.stamp();
    }

    /**
     * The stamp of the running instance as the index records it, or null when there is none.
     */
    String linkText(PluginId id) {
        var now = live.get(id);
        return now == null || now.link() == null ? null : text(now.link());
    }

    /**
     * Whether the running jar of this index entry is a copy of the file the plugin was loaded from in this run.
     */
    boolean linked(PluginId id, StoreIndex.Entry entry) {
        if (entry == null || entry.running() == null) return false;
        var now = live.get(id);
        if (now == null) return false;
        if (now.jar().equals(jars.resolve(entry.running() + ".jar"))) return true;
        return now.link() != null && entry.stamp() != null && entry.stamp().equals(text(now.link()));
    }

    /**
     * A file is about to be displaced by an update; its content is in the store under this hash.
     */
    void displaced(Path file, JarStamp stamp, String sha256) {
        displaced.put(file, new Displaced(stamp, sha256));
    }

    /**
     * The stored jar was written back to the file it was displaced from. Plugins that were loaded from exactly the
     * displaced file (same stamp at enable) are loaded from the same bytes, so their stamp follows the new file.
     *
     * @return null when the file was not displaced with this content
     */
    Renewal restored(Path file, String sha256, JarStamp now) {
        var was = displaced.get(file);
        if (was == null || !was.sha256().equals(sha256) || !displaced.remove(file, was)) return null;
        var ids = new ArrayList<PluginId>();
        live.forEach((id, old) -> {
            if (old.jar().equals(file) && was.stamp().equals(old.stamp()) && live.replace(id, old, new Live(file, now, now))) ids.add(id);
        });
        return new Renewal(text(was.stamp()), text(now), ids);
    }

    /**
     * The form of a stamp in the index: stable over a restart of the server for a file that nobody touched.
     */
    static String text(JarStamp stamp) {
        return stamp.size() + "|" + stamp.modified() + "|" + stamp.changed() + "|" + stamp.fileKey();
    }
}
