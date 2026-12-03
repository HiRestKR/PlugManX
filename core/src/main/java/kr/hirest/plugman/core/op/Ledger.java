package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

/**
 * What one bundle collected on its way: failures, tickets, counts, residues. Main thread; only the residues may also
 * be added off it (a hook that failed in PREPARE or TRACK).
 */
final class Ledger {
    final List<Failure> failures = new ArrayList<>();
    final List<UnloadTicket> tickets = new ArrayList<>();
    final List<CleanCount> counts = new ArrayList<>();
    final List<String> residues = new java.util.concurrent.CopyOnWriteArrayList<>();
    final List<FeatureFinding> notApplied = new ArrayList<>();
    final List<Skip> skipped = new ArrayList<>();
    int resent;
    int resendSkipped;

    void ticket(UnloadTicket ticket) {
        tickets.add(ticket);
        counts.addAll(ticket.cleaned());
        residues.addAll(ticket.residues());
    }

    void loaded(LoadedPlugin loaded) {
        notApplied.addAll(loaded.notApplied());
        counts.addAll(loaded.displaced());
    }

    void failure(Step step, PluginId id, String message, List<String> residues) {
        failures.add(new Failure(step, id, message, residues, Optional.empty()));
        this.residues.addAll(residues);
    }

    void fault(Fault fault) {
        failure(fault.step(), fault.id(), fault.message(), fault.residues());
        fault.ticket().ifPresent(this::ticket);
    }

    static List<CleanCount> sum(List<CleanCount> counts) {
        var sums = new LinkedHashMap<String, Integer>();
        counts.forEach(count -> sums.merge(count.what(), count.count(), Integer::sum));
        var all = new ArrayList<CleanCount>();
        sums.forEach((what, count) -> all.add(new CleanCount(what, count)));
        return all;
    }
}
