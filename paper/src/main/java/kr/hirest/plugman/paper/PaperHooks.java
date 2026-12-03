package kr.hirest.plugman.paper;

import bukkit.com.rylinaux.plugman.api.GentleUnload;
import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import bukkit.com.rylinaux.plugman.api.PlugManPostOperationEvent;
import bukkit.com.rylinaux.plugman.api.PlugManPreOperationEvent;
import bukkit.com.rylinaux.plugman.api.StateKeeper;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.platform.Hooks;
import kr.hirest.plugman.core.state.StateVault;
import kr.hirest.plugman.paper.api.StateOut;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Calls into the public API of PlugManX: the gentle unload table (a plugin in it is asked and may say no), the
 * state keepers (called when state is collected) and the two operation events. Main thread. A keeper's exception leaves
 * {@link #collectState} on purpose: core logs it with the plugin name and drops what that keeper wrote. A listener that
 * throws is logged by the server and goes no further. Nothing is kept between calls.
 */
final class PaperHooks implements Hooks {
    private final Supplier<Map<Plugin, GentleUnload>> table;
    private final Supplier<Map<Plugin, StateKeeper>> keepers;
    private final Consumer<Event> events;
    private final Runnable settled;

    PaperHooks() {
        this(PlugManAPI::getGentleUnloads, PlugManBridge::stateKeepers, event -> Bukkit.getPluginManager().callEvent(event), () -> {
        });
    }

    PaperHooks(Supplier<Map<Plugin, GentleUnload>> table) {
        this(table, Map::of, event -> {
        }, () -> {
        });
    }

    PaperHooks(Supplier<Map<Plugin, GentleUnload>> table, Supplier<Map<Plugin, StateKeeper>> keepers, Consumer<Event> events,
              Runnable settled) {
        this.table = Objects.requireNonNull(table, "table");
        this.keepers = Objects.requireNonNull(keepers, "keepers");
        this.events = Objects.requireNonNull(events, "events");
        this.settled = Objects.requireNonNull(settled, "settled");
    }

    /**
     * The hooks of a running PlugManX. When an operation is over, what plugins left at the API is cut down to the plugins
     * the server still lists, which catches a plugin whose disable event never came.
     */
    static PaperHooks running(Supplier<? extends Collection<Plugin>> listed) {
        return new PaperHooks(PlugManAPI::getGentleUnloads, PlugManBridge::stateKeepers, event -> Bukkit.getPluginManager().callEvent(event),
            () -> PlugManBridge.retainOnly(listed.get()));
    }

    @Override
    public Optional<Reason> askUnload(PluginId id) {
        for (var entry : table.get().entrySet()) {
            if (!new PluginId(entry.getKey().getName()).equals(id) || entry.getValue() == null) continue;
            if (!entry.getValue().askingForGentleUnload()) return Optional.of(Reason.of(MessageKey.UNLOAD_GENTLE_FAILED, id.name()));
        }
        return Optional.empty();
    }

    @Override
    public void before(Op op, List<PluginId> ids, OpOptions o) {
        events.accept(new PlugManPreOperationEvent(name(op), names(ids), o.data(), o.force()));
    }

    @Override
    public void collectState(PluginId id, StateVault.Writer w) {
        for (var entry : keepers.get().entrySet()) {
            if (!new PluginId(entry.getKey().getName()).equals(id)) continue;
            entry.getValue().saveState(new StateOut(w));
            return;
        }
    }

    @Override
    public void after(Result r) {
        try {
            var failure = r.failures().isEmpty() ? null : r.failures().getFirst();
            var plugin = failure == null || failure.id().equals(PluginId.OPERATION) ? null : failure.id().name();
            var step = failure == null ? null : failure.step().name().toLowerCase(Locale.ROOT);
            events.accept(new PlugManPostOperationEvent(name(r.op()), names(List.copyOf(r.outcomes().keySet())), r.success(), r.rolledBack(),
                plugin, step));
        } finally {
            settled.run();
        }
    }

    private static String name(Op op) {
        return op.name().toLowerCase(Locale.ROOT);
    }

    private static List<String> names(List<PluginId> ids) {
        return ids.stream().map(PluginId::name).toList();
    }
}
