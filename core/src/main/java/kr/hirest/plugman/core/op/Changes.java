package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LoadedPlugin;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * DOWN, QUIET and UP of a bundle. A failure of DOWN or UP hands over to {@link Rollback}. QUIET asks every plugin that was
 * unloaded once per tick (K10) and waits at most two seconds; nothing loads before all of them are quiet (K12).
 */
final class Changes {
    private static final long QUIET_LIMIT = Duration.ofSeconds(2).toNanos();
    private final BundleState s;

    Changes(BundleState s) {
        this.s = s;
    }

    BundleState.Next down() {
        var engine = s.env.platform().engine();
        for (var id : s.plan.unloadOrder()) {
            var done = s.attempt(Step.DISABLE, id, () -> s.plan.op() == Op.DISABLE ? engine.disable(id, s.clock) : engine.unload(id, s.clock));
            if (!done.ok()) return downFault(done.fault());
            s.ledger.ticket(done.value());
            s.downed.add(id);
            s.dirty.add(id);
        }
        if (!s.loads()) {
            s.phase = BundleState.Phase.DATA;
            return BundleState.Next.NOW;
        }
        return s.beginQuiet(BundleState.Phase.UP);
    }

    private BundleState.Next downFault(Fault fault) {
        s.ledger.fault(fault);
        s.culprit = fault.id();
        if (fault.left() != Left.INTACT) {
            s.downed.add(fault.id());
            s.dirty.add(fault.id());
            if (fault.left() == Left.DISABLED_LISTED) s.leftover.add(fault.id());
        }
        return s.rollback.begin();
    }

    BundleState.Next quiet() {
        if (s.stopMode && s.serverStopping) {
            s.rollback.abandon();
            return BundleState.Next.NOW;
        }
        var now = s.env.nanos().getAsLong();
        var expired = now - s.quietSince >= QUIET_LIMIT;
        for (var id : List.copyOf(s.quietPending)) {
            if (expired || !s.asked.add(id)) continue;
            s.lastAsk = now;
            boolean isQuiet;
            try {
                isQuiet = s.env.platform().engine().quiet(id);
            } catch (Throwable t) {
                isQuiet = true;
                s.ledger.residues.add(s.plain(Reason.of(MessageKey.RESIDUE_STEP_FAILED, MessageKey.STEP_QUIET, Fault.text(t))));
            }
            if (isQuiet) settle(id, now);
        }
        if (s.quietPending.isEmpty()) {
            s.phase = s.quietNext;
            return BundleState.Next.NOW;
        }
        // only PlugManX is being disabled: nothing can wait for another tick, and a plugin must not stay down for that (K23)
        if (!expired && !s.stopMode) return BundleState.Next.TICK;
        var waited = expired ? "2" : String.format(Locale.ROOT, "%.1f", (now - s.quietSince) / 1e9);
        for (var id : new LinkedHashSet<>(s.quietPending)) {
            s.ledger.residues.add(s.plain(Reason.of(MessageKey.RESIDUE_NOT_QUIET, id.name(), waited)));
            settle(id, now);
        }
        s.phase = s.quietNext;
        return BundleState.Next.NOW;
    }

    private void settle(PluginId id, long now) {
        s.quietPending.remove(id);
        s.dirty.remove(id);
        s.clock.waited(Step.QUIET, id, now - s.quietSince);
    }

    BundleState.Next up() {
        var order = s.plan.loadOrder();
        var fault = s.begun.applies(order) ? twoPhases(order) : oneByOne(order);
        if (fault != null) return upFault(fault);
        s.discardBook();
        s.phase = BundleState.Phase.DATA;
        return BundleState.Next.NOW;
    }

    private Fault oneByOne(List<PluginId> order) {
        var engine = s.env.platform().engine();
        for (var id : order) {
            var jar = s.book.take(new PreparedBook.Key(PreparedBook.Role.NEW, id));
            if (jar == null) return notPrepared(id);
            var done = s.attempt(Step.LOAD, id, () -> engine.load(jar, s.plan.options(), s.clock));
            if (!done.ok()) return ranForAMoment(id, done.fault());
            loaded(id, done.value());
        }
        return null;
    }

    /**
     * As a server start does it: every constructor and onLoad first, then every enable, in this one main task (K30).
     */
    private Fault twoPhases(List<PluginId> order) {
        for (var id : order) {
            var jar = s.book.take(new PreparedBook.Key(PreparedBook.Role.NEW, id));
            if (jar == null) return notPrepared(id);
            var fault = s.begun.begin(Step.LOAD, id, jar, s.plan.options());
            if (fault.isPresent()) return ranForAMoment(id, fault.get());
        }
        for (var id : order) {
            var done = s.begun.complete(Step.ENABLE, id);
            if (!done.ok()) return ranForAMoment(id, done.fault());
            loaded(id, done.value());
        }
        return null;
    }

    private static Fault notPrepared(PluginId id) {
        return Fault.unknown(Step.LOAD, id, new IllegalStateException(id + " was not prepared"));
    }

    /**
     * The new instance ran for a moment: what it left running must end before anything loads again (K12).
     */
    private Fault ranForAMoment(PluginId id, Fault fault) {
        s.dirty.add(id);
        return fault;
    }

    private void loaded(PluginId id, LoadedPlugin loaded) {
        s.ledger.loaded(loaded);
        s.loadedNow.add(id);
        try (var scope = s.clock.enter(Step.LOAD, id)) {
            s.guard("store", () -> s.env.store().recordEnabled(id, loaded.jar()));
        }
    }

    private BundleState.Next upFault(Fault fault) {
        s.ledger.fault(fault);
        s.begun.withdrawAll();
        s.culprit = fault.id();
        s.upFailed = true;
        if (fault.left() == Left.DISABLED_LISTED) s.leftover.add(fault.id());
        s.book.drain(PreparedBook.Role.NEW).forEach(s::discard);
        return s.rollback.begin();
    }
}
