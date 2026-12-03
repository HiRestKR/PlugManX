package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.PreparedJar;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Loads the old jars of a bundle again for {@link Rollback}, in two phases where the engine can (K30), else one after the
 * other. Main thread.
 */
final class RestoreLoad {
    private final BundleState s;
    private final Rollback rollback;
    /** Who was taken back because of another member. */
    private final Set<PluginId> takenBack = new LinkedHashSet<>();

    RestoreLoad(BundleState s, Rollback rollback) {
        this.s = s;
        this.rollback = rollback;
    }

    /**
     * @return the members that were taken back only because they use one that failed: they can come back without it
     */
    List<PluginId> run(List<PluginId> members) {
        if (s.begun.applies(members)) twoPhases(members);
        else oneByOne(members);
        var again = new ArrayList<PluginId>();
        for (var id : members) {
            if (!takenBack.contains(id) || rollback.stuck.contains(id)) continue;
            var dependency = downRequired(id);
            if (dependency == null) again.add(id);
            else dependencyDown(id, dependency);
        }
        return again;
    }

    private void oneByOne(List<PluginId> restoreSet) {
        var engine = s.env.platform().engine();
        for (var id : restoreSet) {
            var old = oldJar(id);
            if (old == null) continue;
            var done = s.attempt(Step.ROLLBACK, id, () -> engine.load(old, s.plainOptions(), s.clock));
            if (done.ok()) back(id, done.value());
            else lost(id, done.fault());
        }
    }

    /**
     * As {@link Changes} does it with the new jars. A begun member whose dependency goes down is undone, and so is every
     * begun member that uses one that could not be completed (D4), because it was begun with its classes; the others go on.
     */
    private void twoPhases(List<PluginId> restoreSet) {
        for (var id : restoreSet) {
            var old = oldJar(id);
            if (old != null) s.begun.begin(Step.ROLLBACK, id, old, s.plainOptions()).ifPresent(fault -> lost(id, fault));
        }
        for (var id : restoreSet) {
            if (!s.begun.contains(id)) continue;
            var dependency = downRequired(id);
            if (dependency != null) {
                s.begun.withdraw(id);
                dependencyDown(id, dependency);
                takeBackUsers(id);
                continue;
            }
            var done = s.begun.complete(Step.ROLLBACK, id);
            if (done.ok()) {
                back(id, done.value());
                continue;
            }
            lost(id, done.fault());
            takeBackUsers(id);
        }
    }

    private void takeBackUsers(PluginId gone) {
        for (var user : s.begun.users(gone).keySet()) {
            s.begun.withdraw(user);
            takenBack.add(user);
        }
    }

    /**
     * The prepared old jar of a member that may load; null after its failure was noted.
     */
    private PreparedJar oldJar(PluginId id) {
        if (rollback.stuck.contains(id)) return null;
        var dependency = downRequired(id);
        if (dependency != null) {
            dependencyDown(id, dependency);
            return null;
        }
        var old = s.book.take(new PreparedBook.Key(PreparedBook.Role.OLD, id));
        if (old == null) {
            rollback.fail(id, s.sources.get(id) != null ? s.text(MessageKey.FAILURE_PREPARE, id.name(), "old jar")
                : s.damaged.contains(id) ? s.text(MessageKey.FAILURE_STORED_DAMAGED, id.name()) : s.text(MessageKey.FAILURE_NOT_STORED, id.name()));
            return null;
        }
        // before the load: the old version asks in its onLoad and onEnable
        s.guard("state", () -> s.env.state().rolledBack(id));
        return old;
    }

    /**
     * A member that is down and whose name, or a name it provides, this one requires; null when none is, or when another
     * plugin answers to that name.
     */
    private PluginId downRequired(PluginId id) {
        for (var needed : info(id).map(PluginInfo::required).orElse(Set.of())) {
            PluginId gone = null;
            var there = false;
            for (var member : s.members()) {
                if (!answers(member, needed)) continue;
                if (rollback.down.contains(member) || rollback.stuck.contains(member)) gone = member;
                else there = true;
            }
            var other = s.listed(needed).filter(found -> found.state() == PluginState.ENABLED && !s.members().contains(found.id()));
            if (gone != null && !there && other.isEmpty()) return gone;
        }
        return null;
    }

    private boolean answers(PluginId member, PluginId name) {
        return member.equals(name) || info(member).filter(found -> found.provides().stream().anyMatch(name.name()::equalsIgnoreCase)).isPresent();
    }

    private Optional<PluginInfo> info(PluginId id) {
        return s.before.getOrDefault(id, Optional.empty());
    }

    private void back(PluginId id, LoadedPlugin loaded) {
        s.ledger.loaded(loaded);
        rollback.restored.add(id);
        s.guard("store", () -> s.env.store().recordEnabled(id, loaded.jar()));
    }

    private void lost(PluginId id, Fault fault) {
        s.ledger.fault(fault);
        // a next round waits for what its old version left running
        s.dirty.add(id);
        rollback.down.add(id);
    }

    private void dependencyDown(PluginId id, PluginId dependency) {
        rollback.fail(id, s.text(MessageKey.FAILURE_DEPENDENCY_DOWN, id.name(), dependency.name()));
    }
}
