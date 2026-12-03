package kr.hirest.plugman.paper;

import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.state.MemoryStateVault;
import kr.hirest.plugman.core.state.StateCodec;
import kr.hirest.plugman.paper.api.ApiLink;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Real hooks, real vault and the real API link, driven in the order core drives them for one bundle (Gate: before, open,
 * collectState per member, seal; Finishing: after, close). Core itself is not in the loop: this is a replay of its calls, not
 * a run of its state machine. Installing the link makes the API answer; closing the rig takes it away.
 */
final class PaperHooksRig implements AutoCloseable {
    static final OpOptions OPTIONS = new OpOptions(false, true, DependentsMode.LINKED);

    final List<Reason> rejected = new ArrayList<>();
    final MemoryStateVault vault = new MemoryStateVault(new StateCodec(new PaperStateTypes()), rejected::add);
    final List<Event> events = new ArrayList<>();
    final List<Plugin> listed = new ArrayList<>();
    final List<Throwable> keeperFailures = new ArrayList<>();
    final AtomicBoolean main = new AtomicBoolean(true);
    final AtomicBoolean busy = new AtomicBoolean();
    /** Off: the end of an operation does not cut the registrations down to the listed plugins, so only the disable event removes them. */
    final AtomicBoolean prune = new AtomicBoolean(true);
    final ApiLink link = new ApiLink(vault, busy::get, main::get);
    final PaperHooks hooks = new PaperHooks(PlugManAPI::getGentleUnloads, PlugManBridge::stateKeepers, events::add,
        () -> {
            if (prune.get()) PlugManBridge.retainOnly(listed);
        });
    private int counter;

    PaperHooksRig() {
        PlugManBridge.install(link);
    }

    /** Everything up to SAVE for one bundle; the returned id is the operation id. A keeper that throws is dropped like core does. */
    String start(Op op, Map<PluginId, String> members) {
        var id = op.name() + ++counter;
        hooks.before(op, List.copyOf(members.keySet()), OPTIONS);
        vault.open(id, members);
        for (var member : members.keySet()) {
            try {
                hooks.collectState(member, vault.writer(member));
            } catch (Throwable t) {
                vault.drop(member);
                keeperFailures.add(t);
            }
        }
        vault.seal();
        return id;
    }

    /** FINISH: the post event, then the vault closes. */
    List<Reason> end(String id, Result result) {
        hooks.after(result);
        return vault.close(id);
    }

    static Map<PluginId, String> members(String... namesAndVersions) {
        var map = new LinkedHashMap<PluginId, String>();
        for (var i = 0; i < namesAndVersions.length; i += 2) map.put(new PluginId(namesAndVersions[i]), namesAndVersions[i + 1]);
        return map;
    }

    static Result done(Op op, Map<PluginId, String> members) {
        return result(op, true, false, members, List.of());
    }

    static Result result(Op op, boolean ok, boolean rolledBack, Map<PluginId, String> members, List<Failure> failures) {
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        members.keySet().forEach(id -> outcomes.put(id, ok ? Outcome.DONE : Outcome.RESTORED));
        return new Result(op, ok, outcomes, List.of(), rolledBack, failures, List.of(), List.of(), List.of(), List.of(), 0, 0, Instant.EPOCH);
    }

    static Failure failure(kr.hirest.plugman.core.model.Step step, PluginId id) {
        return new Failure(step, id, "boom", List.of(), Optional.empty());
    }

    @Override
    public void close() {
        PlugManBridge.uninstall(link);
    }
}
