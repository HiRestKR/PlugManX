package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Brings a bundle back after DOWN or UP failed (contract C1 ROLLBACK and RESTORE): the new instances that run are
 * unloaded in reverse, then, once every unloaded plugin is quiet (K12), the old jars load again in load order from what
 * was prepared (stored jars, loaded from the store; the new jar stays in plugins/). A member whose old jar is missing or
 * fails, and the members that require it, stay down; all others that come back stay up (R13). A member that only uses the
 * failed one and was taken back with it is prepared and loaded once more, without it, in a further round; each round is
 * smaller than the one before. A failed DISABLE is restored as ENABLE: the dead entry is unloaded, then the old jar loads
 * (contract rule 8). Main thread.
 */
final class Rollback {
    private final BundleState s;
    final Set<PluginId> restored = new LinkedHashSet<>();
    final Set<PluginId> down = new LinkedHashSet<>();
    final Set<PluginId> stuck = new LinkedHashSet<>();
    private final Set<PluginId> reDisabled = new LinkedHashSet<>();
    private List<PluginId> restoreSet = List.of();
    /** The members that this round loads. */
    private List<PluginId> round = List.of();
    private boolean firstRound = true;
    boolean ran;
    boolean rolledBack;

    Rollback(BundleState s) {
        this.s = s;
    }

    BundleState.Next begin() {
        ran = true;
        var order = new ArrayList<>(s.plan.loadOrder());
        s.plan.unloadOrder().reversed().stream().filter(id -> !order.contains(id)).forEach(order::add);
        restoreSet = order.stream().filter(id -> s.downed.contains(id) && enabledBefore(id)).toList();
        if (s.upFailed && !s.downed.contains(s.culprit)) down.add(s.culprit);
        round = restoreSet;
        return prepare();
    }

    /**
     * Asks for the old jars of this round that are not there yet. A later round needs them again: what was begun and taken
     * back used its jar up.
     */
    private BundleState.Next prepare() {
        var prepare = new BundlePrepare(s);
        for (var id : round) {
            var key = new PreparedBook.Key(PreparedBook.Role.OLD, id);
            var source = s.sources.get(id);
            if (source == null || s.book.has(key) || s.book.failed(key)) continue;
            s.book.expect();
            prepare.prepareOld(id, source);
        }
        s.phase = BundleState.Phase.ROLLBACK_PREPARING;
        return BundleState.Next.NOW;
    }

    BundleState.Next waitPrepared() {
        if (!s.book.settled()) {
            if (!s.stopMode) return BundleState.Next.WAIT;
            s.book.giveUpWaiting();
        }
        if (s.stopMode && s.serverStopping) {
            abandon();
            return BundleState.Next.NOW;
        }
        if (!firstRound) return s.beginQuiet(BundleState.Phase.ROLLBACK_LOAD);
        for (var id : List.copyOf(s.loadedNow).reversed()) undo(id);
        for (var id : List.copyOf(s.leftover)) removeDead(id);
        if (s.plan.op() == Op.DISABLE) {
            for (var id : restoreSet) {
                var ready = s.book.has(new PreparedBook.Key(PreparedBook.Role.OLD, id));
                if (ready && !s.leftover.contains(id) && !stuck.contains(id)) removeDead(id);
            }
        }
        return s.beginQuiet(BundleState.Phase.ROLLBACK_LOAD);
    }

    BundleState.Next load() {
        var again = new RestoreLoad(s, this).run(round);
        if (!again.isEmpty()) {
            // a member is taken back only when another one of its round went down or is stuck
            if (again.size() >= round.size()) throw new IllegalStateException("no progress: " + again);
            round = again;
            firstRound = false;
            return prepare();
        }
        for (var id : s.members()) {
            var lost = disabledBefore(id) && s.downed.contains(id) && !reDisabled.contains(id) && !s.loadedNow.contains(id);
            if (!lost || down.contains(id) || stuck.contains(id)) continue;
            if (s.ledger.failures.stream().anyMatch(failure -> failure.id().equals(id))) down.add(id);
            else fail(id, s.text(MessageKey.FAILURE_NOT_STORED, id.name()));
        }
        var outcomes = s.members().stream().map(this::outcome).toList();
        rolledBack = outcomes.contains(Outcome.RESTORED) && outcomes.stream().allMatch(o -> o == Outcome.RESTORED || o == Outcome.UNTOUCHED);
        s.discardBook();
        s.phase = BundleState.Phase.DATA;
        return BundleState.Next.NOW;
    }

    /**
     * Shutdown: nothing more is loaded. What is down stays down and is named; what loaded already keeps running.
     */
    void abandon() {
        ran = true;
        for (var id : s.downed) {
            if (restored.contains(id) || s.loadedNow.contains(id)) continue;
            if (!down.add(id)) continue;
            s.ledger.failure(Step.QUIET, id, s.text(MessageKey.FAILURE_STOPPED, id.name()), List.of());
        }
        s.discardBook();
        s.phase = BundleState.Phase.DATA;
    }

    /**
     * After a crash: whatever was touched is recorded as down.
     */
    void markDown() {
        if (!s.hooked) return;
        ran = true;
        s.guard("withdraw", s.begun::withdrawAll);
        var touched = new LinkedHashSet<>(s.downed);
        touched.addAll(s.loadedNow);
        touched.addAll(s.leftover);
        touched.removeAll(restored);
        down.addAll(touched);
        s.loadedNow.clear();
    }

    boolean somethingLoaded() {
        return ran ? !restored.isEmpty() : !s.loadedNow.isEmpty();
    }

    Outcome outcome(PluginId id) {
        if (stuck.contains(id)) return Outcome.STUCK;
        if (restored.contains(id) || reDisabled.contains(id)) return Outcome.RESTORED;
        if (down.contains(id)) return Outcome.DOWN;
        if (s.loadedNow.contains(id)) return Outcome.DONE;
        return s.downed.contains(id) ? Outcome.DOWN : Outcome.UNTOUCHED;
    }

    // ---- inside ----

    private boolean enabledBefore(PluginId id) {
        return s.before.getOrDefault(id, Optional.empty()).map(info -> info.state() == PluginState.ENABLED).orElse(false);
    }

    /**
     * A member that was disabled before the operation is so again.
     */
    void disabledAgain(PluginId id) {
        reDisabled.add(id);
    }

    boolean disabledBefore(PluginId id) {
        return s.before.getOrDefault(id, Optional.empty()).map(info -> info.state() == PluginState.DISABLED).orElse(false);
    }

    void fail(PluginId id, String message) {
        down.add(id);
        s.ledger.failure(Step.ROLLBACK, id, message, List.of());
    }

    /**
     * Takes a new or restored instance down again. A failure counts by what it left: an entry that is gone is down; a
     * dead entry is removed (or is, for a plugin that was disabled before, exactly what it was); only an instance that
     * stays as it is, or a dead entry that cannot be removed, is stuck.
     *
     * @return whether it is down
     */
    private boolean undo(PluginId id) {
        var engine = s.env.platform().engine();
        var disable = disabledBefore(id);
        var done = s.attempt(Step.ROLLBACK, id, () -> disable ? engine.disable(id, s.clock) : engine.unload(id, s.clock));
        if (done.ok()) {
            s.ledger.ticket(done.value());
            gone(id);
            if (disable) reDisabled.add(id);
            return true;
        }
        s.ledger.fault(done.fault());
        var left = done.fault().left();
        if (left == Left.REMOVED) {
            gone(id);
            return true;
        }
        if (left == Left.DISABLED_LISTED && disable) {
            gone(id);
            reDisabled.add(id);
            return true;
        }
        if (left == Left.DISABLED_LISTED && removeDead(id)) {
            gone(id);
            return true;
        }
        stuck.add(id);
        return false;
    }

    private void gone(PluginId id) {
        s.loadedNow.remove(id);
        s.dirty.add(id);
    }

    /**
     * Makes sure no entry of this name is left, so that the old jar can load.
     *
     * @return false when the entry cannot be removed; the plugin is stuck then, and named
     */
    boolean removeDead(PluginId id) {
        if (s.listed(id).isEmpty()) return true;
        var engine = s.env.platform().engine();
        var done = s.attempt(Step.ROLLBACK, id, () -> engine.unload(id, s.clock));
        if (done.ok()) {
            s.ledger.ticket(done.value());
            s.dirty.add(id);
            return true;
        }
        s.ledger.failure(Step.ROLLBACK, id, s.text(MessageKey.FAILURE_STILL_LISTED, id.name()), List.of());
        stuck.add(id);
        return false;
    }
}
