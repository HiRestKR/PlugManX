package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.PaperBrigadier;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Gives a plain label back to what held it before a plugin took it. Order: the ledger entry of the plugin (the very
 * original node it displaced), then a namespaced twin {@code ns:label} of another owner, ranked plugin Brigadier,
 * Bukkit, bootstrap Brigadier, server internal, vanilla. Inside a rank the server's own order decides: a primary label
 * before an alias; among Brigadier registrations the last one (the later handler overrides), among Bukkit commands the
 * first. A twin is copied the way the server registers its aliases, so the copy carries the ownership of its source and
 * is recognised by {@link NodeOwner} later. Main thread only.
 */
final class LabelRestorer {
    private record Candidate(CommandNode<CommandSourceStack> node, NodeOwner.Info info, int rank, int alias, int pluginKey, int order) {
    }

    private final CommandSurface surface;
    private final NodeOwner owner;
    private final CommandLedger ledger;

    LabelRestorer(CommandSurface surface, NodeOwner owner, CommandLedger ledger) {
        this.surface = surface;
        this.owner = owner;
        this.ledger = ledger;
    }

    /** What now is at {@code label}, or empty when nothing could be restored. The label must be free. */
    Optional<CommandLedger.Restored> restore(String label, CommandTarget target) {
        return session(target).restore(label);
    }

    /** Restores many labels of one target: the classification, the alias names and the twin index are made once. */
    Session session(CommandTarget target) {
        return new Session(target);
    }

    final class Session {
        private final CommandTarget target;
        private final NodePass pass;
        private Set<String> aliasNames;
        private Map<String, List<CommandNode<CommandSourceStack>>> twins;

        private Session(CommandTarget target) {
            this.target = target;
            this.pass = owner.pass(target);
        }

        /** The twins that could not be looked at or asked whose they are, by label. */
        Map<String, Throwable> broken() {
            return pass.broken();
        }

        Optional<CommandLedger.Restored> restore(String label) {
            var fromLedger = LabelRestorer.this.fromLedger(label, target);
            return fromLedger.isPresent() ? fromLedger : fromTwin(label);
        }

        private Optional<CommandLedger.Restored> fromTwin(String label) {
            for (var candidate : candidates(label)) {
                var placed = place(candidate.node(), label);
                if (placed != null) return Optional.of(new CommandLedger.Restored(placed, false, candidate.node(), ownerMeta(candidate)));
            }
            return Optional.empty();
        }

        /** The twin that a restore would copy from, without placing anything. */
        private Optional<CommandLedger.Restored> best(String label) {
            return candidates(label).stream().findFirst().map(c -> new CommandLedger.Restored(null, false, c.node(), ownerMeta(c)));
        }

        /** The namespaced twins of the label that can be copied, best first. */
        List<Candidate> candidates(String label) {
            if (twins == null) index();
            var candidates = new ArrayList<Candidate>();
            int order = 0;
            for (var node : twins.getOrDefault(label, List.of())) {
                NodeOwner.Info info;
                try {
                    info = pass.classify(node);
                } catch (RuntimeException | LinkageError e) {
                    // a twin that cannot be looked at is no candidate; the others are
                    pass.broken().putIfAbsent(node.getName(), e);
                    continue;
                }
                int rank = rank(info, node);
                if (rank < 0) continue;
                candidates.add(new Candidate(node, info, rank, isAlias(node, info, label, aliasNames) ? 1 : 0, pluginKey(info), order++));
            }
            candidates.sort(Comparator.comparingInt(Candidate::rank).thenComparingInt(Candidate::alias)
                .thenComparingInt(Candidate::pluginKey).thenComparingInt(Candidate::order));
            return candidates;
        }

        /** One scan of the root: twins by plain label, in tree order, and every alias name an API registration made. */
        private void index() {
            twins = new HashMap<>();
            aliasNames = new HashSet<>();
            for (var node : surface.root().getChildren()) {
                var name = node.getName();
                int colon = name.indexOf(':');
                if (colon > 0) twins.computeIfAbsent(name.substring(colon + 1), k -> new ArrayList<>()).add(node);
                CommandNode<?> wrapped = node.wrappedCached;
                if (wrapped != null && wrapped.apiCommandMeta != null) aliasNames.addAll(wrapped.apiCommandMeta.aliases());
            }
        }
    }

    /** Puts back what an earlier restore had put, as far as it still exists; else restores as usual. */
    Optional<CommandLedger.Restored> restoreLike(String label, CommandTarget target, CommandLedger.Restored previous) {
        if (previous.original()) {
            surface.root().removeCommand(label);
            surface.root().addChild(previous.node());
            return Optional.of(previous);
        }
        var twin = previous.twin();
        if (twin != null && surface.root().getChild(twin.getName()) == twin) {
            var placed = place(twin, label);
            if (placed != null) return Optional.of(new CommandLedger.Restored(placed, false, twin, previous.owner()));
        }
        return restore(label, target);
    }

    private Optional<CommandLedger.Restored> fromLedger(String label, CommandTarget target) {
        var found = ledger.find(target.meta(), label);
        if (found.isEmpty() || found.get().dispatcher() != surface.dispatcher()) return Optional.empty();
        var entry = found.get();
        if (entry.displacedOwner() != null && owner.livePlugin(entry.displacedOwner()) == null) return Optional.empty();
        surface.root().removeCommand(label);
        surface.root().addChild(entry.displaced());
        return Optional.of(new CommandLedger.Restored(entry.displaced(), true, null, entry.displacedOwner()));
    }

    /** The twin that a restore would copy from, without placing anything: the node and its owner (null: the server). */
    Optional<CommandLedger.Restored> twinFor(String label, CommandTarget target) {
        return session(target).best(label);
    }

    private static io.papermc.paper.plugin.configuration.PluginMeta ownerMeta(Candidate candidate) {
        return candidate.info().owner() == null ? null : candidate.info().owner().getPluginMeta();
    }

    private int rank(NodeOwner.Info info, CommandNode<CommandSourceStack> node) {
        // a tree that the target merged a child into still ranks by the code of its own root
        boolean other = info.relation() == NodeOwner.Relation.OTHER
            || (info.relation() == NodeOwner.Relation.MIXED && info.owner() != null);
        return switch (info.kind()) {
            case API -> other ? (bootstrap(info, node) ? 2 : 0) : -1;
            case RAW -> other ? 0 : -1;
            case BUKKIT -> other ? 1 : -1;
            case INTERNAL -> 3;
            case VANILLA -> info.meta() == null ? 4 : -1;
            case ALIAS -> -1;
        };
    }

    /** Tagged by PlugManX, or a plugin whose COMMANDS handlers all belong to its bootstrap context. */
    private boolean bootstrap(NodeOwner.Info info, CommandNode<CommandSourceStack> node) {
        return ledger.isBootstrap(node) || (info.meta() != null && surface.bootstrapOnly(info.meta()));
    }

    private boolean isAlias(CommandNode<CommandSourceStack> node, NodeOwner.Info info, String label, Set<String> aliasNames) {
        if (info.command() != null) return !info.command().getName().equalsIgnoreCase(label);
        return aliasNames.contains(node.getName());
    }

    /** Brigadier registrations: the later plugin overrides, so it comes first. Bukkit and the rest: the earlier one wins. */
    private int pluginKey(NodeOwner.Info info) {
        var plugins = surface.plugins();
        int index = Integer.MAX_VALUE;
        for (int i = 0; i < plugins.size(); i++) if (plugins.get(i) == info.owner()) index = i;
        boolean brigadier = info.kind() == NodeOwner.Kind.API || info.kind() == NodeOwner.Kind.RAW;
        return brigadier && index != Integer.MAX_VALUE ? -index : index;
    }

    /**
     * End of an operation: a plain label that still sits on a copy that an unload of this operation placed gets the
     * best twin of the final state, which may be a plugin that was down when the copy was made. Returns the labels
     * that changed.
     */
    List<String> settleCopies() {
        var labels = new ArrayList<String>();
        var root = surface.root();
        // what is placed below are plain labels, and a session looks at the namespaced ones
        var session = new Session[1];
        for (var snapshot : ledger.snapshots()) {
            if (snapshot.restored().isEmpty()) continue;
            var updated = new java.util.LinkedHashMap<String, CommandLedger.Restored>();
            snapshot.restored().forEach((label, restored) -> {
                if (restored.original() || root.getChild(label) != restored.node()) return;
                if (session[0] == null) session[0] = session(NodeOwner.nobody());
                var better = session[0].best(label);
                if (better.isEmpty() || better.get().twin() == restored.twin()) return;
                var placed = place(better.get().twin(), label);
                if (placed == null) return;
                ledger.markRestored(placed);
                updated.put(label, new CommandLedger.Restored(placed, false, better.get().twin(), better.get().owner()));
                labels.add(label);
            });
            if (!updated.isEmpty()) ledger.remember(snapshot.withRestored(updated));
        }
        return labels;
    }

    /** Copies the twin to {@code label} the way its own kind registers: command map, API root or plain copy. */
    CommandNode<CommandSourceStack> place(CommandNode<CommandSourceStack> twin, String label) {
        var root = surface.root();
        var command = owner.bukkitCommand(twin);
        if (command != null) {
            surface.knownCommands().put(label, command);
        } else if (twin.wrappedCached instanceof LiteralCommandNode<io.papermc.paper.command.brigadier.CommandSourceStack> api
            && api.apiCommandMeta != null) {
            var copy = PaperBrigadier.copyLiteral(label, api);
            copy.apiCommandMeta = api.apiCommandMeta;
            root.removeCommand(label);
            surface.apiRoot().addChild(copy);
        } else if (twin instanceof LiteralCommandNode<CommandSourceStack> literal) {
            root.removeCommand(label);
            root.addChild(PaperBrigadier.copyLiteral(label, literal));
        } else {
            return null;
        }
        return root.getChild(label);
    }
}
