package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Fires the COMMANDS lifecycle event for one owner (the plugin, or its bootstrap context) and nobody else, so that the
 * handlers of every other plugin stay silent and their nodes stay the same objects. The registrar's validity flag is
 * restored in a {@code finally}, because the runner only invalidates after a success.
 *
 * <p>It refuses, before anything runs, when (A7) the registrar writes to another dispatcher than the server's live one
 * or a data reload replaced the dispatcher since the marks were taken, or (A19) the tree still holds a node of the
 * target taken before the load: firing over old nodes would lose aliases, the old nodes must have been removed first.
 * Nodes that a bootstrap-owned fire adds are tagged in the ledger. Main thread only.
 */
public final class CommandEvents {
    /** The server side of a fire; {@link ServerRegistrar} in production. */
    public interface Registrar {
        boolean invalid();

        void setValid();

        void invalidate();

        /** Delivers COMMANDS to {@code owner} only. */
        void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> ownerClass);
    }

    public enum OwnerKind { PLUGIN, BOOTSTRAP }

    /** Why a fire did not start. */
    public static final class Refused extends IllegalStateException {
        public Refused(String message) {
            super(message);
        }
    }

    /** {@code labels} are the root labels the fire added or replaced; {@code skipped} when the server had delivered COMMANDS already. */
    public record Fired(List<String> labels, boolean skipped) {
    }

    private final CommandSurface surface;
    private final CommandLedger ledger;
    private final Registrar registrar;
    private final NodeOwner owner;

    public CommandEvents(CommandSurface surface, CommandLedger ledger, Registrar registrar) {
        this.surface = surface;
        this.ledger = ledger;
        this.registrar = registrar;
        this.owner = new NodeOwner(surface);
    }

    /**
     * @param marks the marks of this load, taken before anything of the target existed
     * @throws Refused when a precondition does not hold; nothing was fired then
     */
    public Fired fire(LifecycleEventOwner eventOwner, Class<? extends LifecycleEventOwner> ownerClass, OwnerKind kind,
                      CommandMarks marks, CommandTarget target) {
        if (surface.dispatcher() != surface.mirroredDispatcher()) throw new Refused("the registrar writes to another dispatcher than the live one");
        // a plugin that reloaded data while it was enabling was already given COMMANDS by the server, on the new tree
        if (marks.dispatcher() != surface.dispatcher()) return new Fired(List.of(), true);
        var leftover = new ArrayList<String>();
        var pass = owner.pass(target);
        for (var node : marks.nodes()) if (pass.named(node)) leftover.add(node.getName());
        if (!leftover.isEmpty()) throw new Refused("nodes of the old instance are still in the tree: " + leftover);

        var before = List.copyOf(surface.root().getChildren());
        boolean was = registrar.invalid();
        registrar.setValid();
        var labels = new ArrayList<String>();
        try {
            registrar.fire(eventOwner, ownerClass);
        } finally {
            if (was) registrar.invalidate();
            else registrar.setValid();
            // also after a throwing handler: what it registered before it threw is in the tree
            var unchanged = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
            var same = 0;
            for (var child : surface.root().getChildren()) {
                // what was there before keeps its place, so most are met in step
                if (same < before.size() && before.get(same) == child) {
                    same++;
                    continue;
                }
                if (unchanged.isEmpty()) unchanged.addAll(before.subList(same, before.size()));
                if (unchanged.contains(child)) continue;
                labels.add(child.getName());
                if (kind == OwnerKind.BOOTSTRAP) ledger.tagBootstrap(child);
            }
            // only the target's handlers ran: a label whose node is not the one from before was changed by the target
            for (var node : before.subList(same, before.size())) {
                var left = surface.root().getChild(node.getName());
                if (left != node) marks.noteFired(node.getName(), left);
            }
        }
        return new Fired(labels, false);
    }
}
