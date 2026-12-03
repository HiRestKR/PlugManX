package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.store.JarStore;
import kr.hirest.plugman.core.store.StoredJar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * What a crash in the middle of an update install leaves ({@link UpdateMarker}), settled at the next start, before the
 * first operation: an update that was moved in while the jar it displaces is still there loses that jar (completed, as the
 * server would at its next start); an update that was moved back while the old jar is gone gets the old jar back from the
 * store (taken back). One console line per plugin says what was done. Off the main thread; never throws.
 */
final class UpdateRecovery {
    private UpdateRecovery() {
    }

    static void run(JarStore store, Path data, Consumer<Reason> console) {
        try {
            var done = new ArrayList<Reason>();
            for (var entry : UpdateMarker.read(data)) {
                try {
                    settle(store, entry).ifPresent(done::add);
                } catch (IOException | RuntimeException e) {
                    done.add(Reason.of(MessageKey.STORE_UPDATE_UNSETTLED, entry.id(), e.toString()));
                }
            }
            done.forEach(console);
            UpdateMarker.delete(data);
        } catch (IOException | RuntimeException e) {
            console.accept(Reason.of(MessageKey.STORE_UPDATE_MARKER_UNREADABLE, e.toString()));
        }
    }

    private static Optional<Reason> settle(JarStore store, UpdateMarker.Entry entry) throws IOException {
        var from = Path.of(entry.from());
        var to = Path.of(entry.to());
        var origin = entry.origin() == null ? null : Path.of(entry.origin());
        if (origin == null || origin.equals(to)) return Optional.empty();
        var id = new PluginId(entry.id());
        if (exists(to) && exists(origin)) {
            Files.delete(origin);
            return Optional.of(Reason.of(MessageKey.STORE_UPDATE_COMPLETED, id.name(), origin.getFileName().toString()));
        }
        if (!exists(to) && exists(from) && !exists(origin) && entry.sha() != null) {
            Optional<StoredJar> stored = Stream.concat(store.running(id).stream(), store.history(id).stream())
                .filter(jar -> jar.sha256().equals(entry.sha())).findFirst();
            if (stored.isPresent()) {
                store.restore(stored.get(), origin);
                return Optional.of(Reason.of(MessageKey.STORE_UPDATE_RESTORED, id.name(), origin.getFileName().toString()));
            }
        }
        return Optional.empty();
    }

    private static boolean exists(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
    }
}
