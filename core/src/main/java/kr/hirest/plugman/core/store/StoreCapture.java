package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Capture of the jar a plugin runs from (contract rule 7): it is copied only when its stamp now and after the copy equals
 * the stamp taken at enable. A capture that keeps nothing also ends the link to the jar that was stored before, so that a
 * rollback never brings back a version that is not the one that runs. Off the main thread; takes the file lock.
 */
final class StoreCapture {
    private final Path jars;
    private final StoreIndex index;
    private final StoreView view;
    private final StorePlacer placer;
    private final JarCopier copier;
    private final LoadCopies loadCopies;
    private final RunningLinks links;
    private final ReentrantLock files;
    private final Supplier<ConfigValues.JarStore> limits;
    private final Messages messages;
    private final Consumer<Reason> console;
    private final Map<PluginId, MessageKey> lastSkip;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    StoreCapture(Path jars, StoreIndex index, StoreView view, StorePlacer placer, JarCopier copier, LoadCopies loadCopies,
                 RunningLinks links, ReentrantLock files, Supplier<ConfigValues.JarStore> limits, Messages messages,
                 Consumer<Reason> console, Map<PluginId, MessageKey> lastSkip) {
        this.jars = jars;
        this.index = index;
        this.view = view;
        this.placer = placer;
        this.copier = copier;
        this.loadCopies = loadCopies;
        this.links = links;
        this.files = files;
        this.limits = limits;
        this.messages = messages;
        this.console = console;
        this.lastSkip = lastSkip;
    }

    Capture capture(PluginInfo info) {
        if (info.isProtected()) return Capture.skipped(MessageKey.REASON_NOT_CAPTURED);
        var id = info.id();
        if (!index.writable()) {
            lastSkip.put(id, MessageKey.REASON_UNREADABLE);
            return Capture.skipped(MessageKey.REASON_UNREADABLE);
        }
        files.lock();
        try {
            var jar = info.jar().toAbsolutePath().normalize();
            loadCopies.use(id, jar);
            var copyOrigin = loadCopies.origin(jar);
            if (copyOrigin.isEmpty() && jar.startsWith(jars)) return fromStore(info, jar);
            var recorded = links.stamp(id);
            if (recorded == null) return skip(info, MessageKey.REASON_NOT_CAPTURED);
            if (recorded.size() > Math.max(0, limits.get().maxFileMb()) * StoreIndex.MB) return skip(info, MessageKey.REASON_TOO_LARGE);
            var copied = copier.copy(jar, Optional.of(recorded), placer.part());
            var link = links.linkText(id);
            if (link == null) return skip(info, MessageKey.REASON_CHANGED_SINCE_LOAD);
            var stored = placer.place(id, copied, info.version(), copyOrigin.orElse(jar).toString(), true, link);
            lastSkip.remove(id);
            warned.removeIf(key -> key.startsWith(id + "/"));
            return Capture.of(stored);
        } catch (JarCopier.ChangedException e) {
            return skip(info, MessageKey.REASON_CHANGED_SINCE_LOAD);
        } catch (JarStore.StoreFullException e) {
            return skip(info, MessageKey.REASON_STORE_FULL);
        } catch (IOException e) {
            failed(e);
            return skip(info, MessageKey.REASON_UNREADABLE);
        } finally {
            files.unlock();
        }
    }

    private Capture fromStore(PluginInfo info, Path jar) {
        var name = jar.getFileName().toString();
        var sha = name.endsWith(".jar") ? name.substring(0, name.length() - 4) : "";
        if (!jars.equals(jar.getParent()) || !index.snapshot().jars().containsKey(sha)) return skip(info, MessageKey.REASON_NOT_CAPTURED);
        try {
            index.update(s -> s.running(info.id(), sha, null, null));
        } catch (IOException e) {
            failed(e);
            return skip(info, MessageKey.REASON_UNREADABLE);
        }
        links.runsFromStore(info.id(), jar);
        return Capture.of(view.stored(info.id(), sha));
    }

    /**
     * Nothing was kept. The jar that was stored as the running one stays a rollback source only if the plugin was really
     * loaded from the file it was copied from; otherwise it becomes an older jar.
     */
    private Capture skip(PluginInfo info, MessageKey reason) {
        var id = info.id();
        lastSkip.put(id, reason);
        if (!links.linked(id, index.snapshot().plugins().get(StoreIndex.key(id)))) {
            try {
                index.update(s -> s.unlinked(id));
            } catch (IOException e) {
                failed(e);
            }
        }
        if (warned.add(id + "/" + reason)) console.accept(new Reason(MessageKey.STORE_SKIPPED, List.of(id.name(), messages.plain(reason))));
        return Capture.skipped(reason);
    }

    private void failed(IOException e) {
        console.accept(new Reason(MessageKey.STORE_FAILED, List.of(e.toString())));
    }
}
