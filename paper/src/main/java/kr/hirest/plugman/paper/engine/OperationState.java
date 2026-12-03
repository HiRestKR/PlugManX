package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.clean.QuietCheck;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What the engine remembers between the first change of an operation and its finish: the old instances (hidden entities
 * can only be undone with them), what is deferred to the end, and the quiet snapshots, which hold their plugin weakly.
 * Begins by itself at the first change; {@link #close()} empties it, whatever happened in between, so nothing of one
 * operation reaches the next. Main thread.
 */
final class OperationState {
    /** One instance that was taken down. */
    record Taken(TargetRef target, CleanSteps.Work work) {
    }

    private static final Set<String> PERMISSIONS = Set.of(what(MessageKey.CLEAN_PERMISSIONS), what(MessageKey.CLEAN_DEFAULT_PERMISSIONS));

    private final Runnable begin;
    private final Predicate<QuietCheck.Snapshot> quiet;
    private final Map<PluginId, List<QuietCheck.Snapshot>> snapshots = new HashMap<>();
    private final List<Taken> taken = new ArrayList<>();
    private final Set<Path> ranFrom = new LinkedHashSet<>();
    private boolean active;
    private boolean permissionsChanged;
    private boolean commandsSent;

    /**
     * @param begin runs before the first change of an operation
     * @param quiet whether nothing of a snapshot executes any more
     */
    OperationState(Runnable begin, Predicate<QuietCheck.Snapshot> quiet) {
        this.begin = Objects.requireNonNull(begin, "begin");
        this.quiet = Objects.requireNonNull(quiet, "quiet");
    }

    /** Before anything is changed. Does nothing inside an operation; what ended late in an earlier one is forgotten. */
    void begin() {
        if (active) return;
        close();
        begin.run();
        active = true;
    }

    /** True from the first change to the finish. */
    boolean active() {
        return active;
    }

    /** An instance is being taken down; called before its first step. */
    void down(PluginId id, TargetRef target, CleanSteps.Work work) {
        taken.add(new Taken(target, work));
        snapshots.computeIfAbsent(id, key -> new ArrayList<>()).add(new QuietCheck.Snapshot(target));
    }

    /** The jar an instance ran from that was taken down. */
    void ranFrom(Path jar) {
        ranFrom.add(jar);
    }

    /** The jars that instances of this operation ran from. */
    Set<Path> ranFrom() {
        return Set.copyOf(ranFrom);
    }

    void cleaned(List<CleanCount> counts) {
        for (var count : counts) permissionsChanged |= PERMISSIONS.contains(count.what());
    }

    /** True when no instance of this name that was taken down in the operation executes any more. */
    boolean quiet(PluginId id) {
        var held = snapshots.get(id);
        if (held == null) return true;
        held.removeIf(quiet);
        return held.isEmpty();
    }

    boolean permissionsChanged() {
        return permissionsChanged;
    }

    /** A data reload sent every player the commands already. */
    void commandsSent() {
        commandsSent = true;
    }

    boolean resendNeeded() {
        return active && !commandsSent;
    }

    /** In the order they were taken down. */
    List<Taken> taken() {
        return List.copyOf(taken);
    }

    /** Forgets everything. */
    void close() {
        active = false;
        permissionsChanged = false;
        commandsSent = false;
        taken.clear();
        ranFrom.clear();
        snapshots.clear();
    }

    private static String what(MessageKey key) {
        return key.path().substring("clean.".length());
    }
}
