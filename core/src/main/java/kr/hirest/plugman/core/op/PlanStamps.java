package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.store.JarStamp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What the chosen jar of every member looked like when the whole plan was checked at the very start of the operation
 * (contract K22): size, modification time and file key. Every GATE compares its members with it, at the place the jar
 * has after the moves of the update folder, so that a jar that was replaced while an earlier bundle ran is never loaded
 * uninspected, whatever the re-measured fingerprint says. The change time is left out: a move changes it. Main thread,
 * one stat call per jar.
 */
final class PlanStamps {
    private final Map<PluginId, Optional<JarStamp>> taken = new HashMap<>();

    private PlanStamps() {
    }

    static PlanStamps take(Plan plan) {
        var stamps = new PlanStamps();
        for (var id : plan.loadOrder()) {
            var jar = plan.jars().get(id);
            if (jar != null) stamps.taken.put(id, read(jar));
        }
        return stamps;
    }

    /**
     * @param current where the chosen jars lie now
     * @return whether the jars of these members are still the files that were planned
     */
    boolean same(Collection<PluginId> members, Map<PluginId, Path> current) {
        for (var id : members) {
            var was = taken.get(id);
            var path = current.get(id);
            if (was == null || path == null) continue;
            var now = read(path);
            if (was.isEmpty() != now.isEmpty()) return false;
            if (was.isPresent() && !(was.get().size() == now.get().size() && Objects.equals(was.get().modified(), now.get().modified())
                && Objects.equals(was.get().fileKey(), now.get().fileKey()))) return false;
        }
        return true;
    }

    private static Optional<JarStamp> read(Path jar) {
        try {
            return Optional.of(JarStamp.read(jar));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }
}
