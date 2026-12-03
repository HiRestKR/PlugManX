package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What the command code must remember between steps. Main thread only; every node and meta is compared by identity,
 * because Brigadier nodes compare by content.
 *
 * <ul>
 *   <li>Displacements: a plugin that was loaded at runtime took a label from a vanilla or server node. Unloading it puts
 *       that node back. They belong to one dispatcher; a data reload makes them stale, see {@link #clear()}.</li>
 *   <li>Snapshots: what a plugin owned when it was unloaded, kept by plugin name for the current operation only
 *       ({@link #beginOperation()} to {@link #endOperation()}), so that the load that follows in the same operation (a
 *       reload, or the rollback of one) can give it the same labels. A fresh load has no snapshot.</li>
 *   <li>Bootstrap tags: nodes that PlugManX registered through a bootstrap-owned COMMANDS handler. The tree does not
 *       say which owner registered a node, so restore ranking needs this.</li>
 *   <li>Yields and the plugins of the running operation ({@link YieldTable}), command overrides
 *       ({@link CommandOverrides}), the nodes of the running operation ({@link OperationNodes}) and the commands.yml
 *       aliases that loads registered ({@link AliasNodes}); each has an accessor here.</li>
 * </ul>
 */
public final class CommandLedger {
    /**
     * {@code owner} installed {@code installed} at {@code label} and thereby took out {@code displaced}, which belonged
     * to {@code displacedOwner} (null: the server). Only an original node is recorded, never a copy that an unload had
     * put there: what a plain unload restores is decided when it happens.
     */
    public record Displacement(PluginMeta owner, String label, CommandNode<CommandSourceStack> installed,
                               CommandNode<CommandSourceStack> displaced, PluginMeta displacedOwner, Object dispatcher) {
        Displacement below(Displacement lower) {
            return new Displacement(owner, label, installed, lower.displaced, lower.displacedOwner, dispatcher);
        }
    }

    /**
     * What an unload put on a plain label that the plugin had owned: the original node by identity ({@code original}),
     * or a copy of {@code twin}. {@code owner} owned the original or the twin; null means the server.
     */
    public record Restored(CommandNode<CommandSourceStack> node, boolean original, CommandNode<CommandSourceStack> twin,
                           PluginMeta owner) {
    }

    /**
     * The labels a plugin held when it was unloaded. {@code owned} are all its root labels, {@code shadowed} the plain
     * labels where it has a namespaced twin but another owner holds the label, {@code aliases} the labels of
     * commands.yml aliases that went with it because their targets did, {@code restored} what the unload put on its
     * plain labels.
     */
    public record Snapshot(String name, Set<String> owned, Set<String> shadowed, Set<String> aliases, Map<String, Restored> restored,
                           Object dispatcher) {
        public Snapshot {
            owned = Collections.unmodifiableSet(new LinkedHashSet<>(owned));
            shadowed = Collections.unmodifiableSet(new LinkedHashSet<>(shadowed));
            aliases = Collections.unmodifiableSet(new LinkedHashSet<>(aliases));
            restored = Collections.unmodifiableMap(new LinkedHashMap<>(restored));
        }

        public Snapshot(String name, Set<String> owned, Set<String> shadowed, Map<String, Restored> restored, Object dispatcher) {
            this(name, owned, shadowed, Set.of(), restored, dispatcher);
        }

        public Snapshot withRestored(Map<String, Restored> nodes) {
            return new Snapshot(name, owned, shadowed, aliases, nodes, dispatcher);
        }

        public Snapshot withAliases(Set<String> labels) {
            return new Snapshot(name, owned, shadowed, labels, restored, dispatcher);
        }

        /** True when the plugin had the plain label before the operation, itself or through an alias registered for it. */
        public boolean held(String label) {
            return owned.contains(label) || aliases.contains(label);
        }
    }

    /**
     * {@code plugin} leaves {@code label} to {@code holder}, a plugin name each. Kept while both are loaded, whatever
     * happens to the dispatcher: a data reload registers every plugin again and the later one wins a label that the
     * server hands out by order.
     */
    public record Yield(String plugin, String label, String holder) {
    }

    private final List<Displacement> entries = new ArrayList<>();
    private final Map<String, Snapshot> snapshots = new HashMap<>();
    private final WeakIdentitySet<CommandNode<?>> bootstrap = new WeakIdentitySet<>();
    private final YieldTable yields = new YieldTable();
    private final AliasNodes aliasNodes = new AliasNodes();
    private final OperationNodes nodes = new OperationNodes();
    private final CommandOverrides overrides = new CommandOverrides();
    private boolean operation;

    /** Starts an operation: no snapshot of an earlier one is valid. */
    public void beginOperation() {
        snapshots.clear();
        nodes.clear();
        yields.closeOperation();
        operation = true;
    }

    /** Ends the operation: no snapshot stays, so the next load of a name is a fresh load; yields of plugins it left unloaded go. */
    public void endOperation() {
        snapshots.clear();
        nodes.clear();
        yields.closeOperation();
        operation = false;
    }

    /** Records a displacement; an earlier one of the same owner and label is replaced. */
    public void record(Displacement entry) {
        entries.removeIf(e -> e.owner() == entry.owner() && e.label().equals(entry.label()));
        entries.add(entry);
    }

    public Optional<Displacement> find(PluginMeta owner, String label) {
        for (var e : entries) if (e.owner() == owner && e.label().equals(label)) return Optional.of(e);
        return Optional.empty();
    }

    public List<Displacement> of(PluginMeta owner) {
        var out = new ArrayList<Displacement>();
        for (var e : entries) if (e.owner() == owner) out.add(e);
        return out;
    }

    /** The entry of the plugin that displaced {@code entry}'s own node at the same label, if any. */
    public Optional<Displacement> above(Displacement entry) {
        for (var e : entries) {
            if (e != entry && e.label().equals(entry.label()) && e.displaced() == entry.installed()) return Optional.of(e);
        }
        return Optional.empty();
    }

    /** Makes {@code entry} the owner of what {@code below} displaced: used when the plugin in the middle of a chain leaves. */
    public void relink(Displacement entry, Displacement below) {
        int at = indexOf(entry);
        if (at >= 0) entries.set(at, entry.below(below));
        remove(below);
    }

    public void remove(Displacement entry) {
        int at = indexOf(entry);
        if (at >= 0) entries.remove(at);
    }

    /** Drops every entry that has {@code meta} as owner or as displaced owner. Returns how many went. */
    public int dropFor(PluginMeta meta) {
        int before = entries.size();
        entries.removeIf(e -> e.owner() == meta || e.displacedOwner() == meta);
        overrides.take(meta);
        return before - entries.size();
    }

    void recordOverride(PluginMeta owner, CommandNode<?> node, Object before, Object dispatcher) {
        overrides.record(owner, node, before, dispatcher);
    }

    List<CommandOverrides.Entry> takeOverrides(PluginMeta owner) {
        return overrides.take(owner);
    }

    void recordRebuilt(String plugin, CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> node) {
        nodes.rebuilt(plugin, parent, node);
    }

    List<OperationNodes.Rebuilt> rebuiltOf(String plugin) {
        return nodes.rebuiltOf(plugin);
    }

    boolean isRebuilt(CommandNode<?> node) {
        return nodes.isRebuilt(node);
    }

    OperationNodes operationNodes() {
        return nodes;
    }

    /** Records that {@code plugin} leaves {@code label} to {@code holder}. */
    public void recordYield(String plugin, String label, String holder) {
        yields.record(plugin, label, holder);
    }

    public List<Yield> yields() {
        return yields.all();
    }

    public void dropYields(String name) {
        yields.drop(name);
    }

    YieldTable yieldTable() {
        return yields;
    }

    AliasNodes aliasNodes() {
        return aliasNodes;
    }

    /** Every snapshot of this operation. */
    public List<Snapshot> snapshots() {
        return List.copyOf(snapshots.values());
    }

    public List<Displacement> all() {
        return List.copyOf(entries);
    }

    /** The nodes the ledger holds for later, which are not in the tree: displaced originals and nothing else. */
    public List<CommandNode<CommandSourceStack>> displacedNodes() {
        var out = new ArrayList<CommandNode<CommandSourceStack>>();
        for (var e : entries) if (e.displaced() != null) out.add(e.displaced());
        return out;
    }

    /**
     * Keeps the snapshot of an unload for the rest of the operation. The first one of a name decides owned, shadowed
     * and alias labels (they are what the plugin had before the operation); later ones only replace what was restored.
     * Does nothing outside an operation.
     */
    public void remember(Snapshot snapshot) {
        if (!operation) return;
        snapshots.merge(YieldTable.key(snapshot.name()), snapshot, (first, later) -> {
            var restored = new LinkedHashMap<>(first.restored());
            restored.putAll(later.restored());
            return first.withRestored(restored);
        });
    }

    /** The snapshot of this operation, or empty (a fresh load). */
    public Optional<Snapshot> recall(String name) {
        return Optional.ofNullable(snapshots.get(YieldTable.key(name)));
    }

    public void forget(String name) {
        snapshots.remove(YieldTable.key(name));
    }

    /** A node that a load of this operation put in the tree: a later load of the operation may take its label. */
    public void markPlaced(CommandNode<?> node) {
        nodes.markPlaced(node);
    }

    /** A node that an unload of this operation put on a plain label (an original or a copy). It is placed, too. */
    public void markRestored(CommandNode<?> node) {
        nodes.markRestored(node);
    }

    /** True for nodes that this operation placed or restored, and for nothing that was in the tree before it. */
    public boolean isPlaced(CommandNode<?> node) {
        return nodes.isPlaced(node);
    }

    /** True for nodes that an unload of this operation restored: they carry the meta of their source, not an ownership. */
    public boolean isRestored(CommandNode<?> node) {
        return nodes.isRestored(node);
    }

    /** Marks a node as registered through a bootstrap-owned handler. */
    public void tagBootstrap(CommandNode<?> node) {
        bootstrap.add(node);
    }

    public boolean isBootstrap(CommandNode<?> node) {
        return bootstrap.contains(node);
    }

    public void untag(CommandNode<?> node) {
        bootstrap.remove(node);
    }

    /**
     * After a data reload: the dispatcher is new, so no node recorded about the old one holds. What is known by name
     * stays: the yields, and of the snapshots the labels (a plugin that reloads data while it is enabling still gets
     * its own labels and no others). The alias nodes stay as well: the server moves them to the new tree.
     */
    public void clear() {
        entries.clear();
        snapshots.replaceAll((name, snapshot) -> snapshot.withRestored(Map.of()));
        nodes.clear();
        overrides.clear();
        bootstrap.clear();
    }

    private int indexOf(Displacement entry) {
        for (int i = 0; i < entries.size(); i++) if (entries.get(i) == entry) return i;
        return -1;
    }
}
