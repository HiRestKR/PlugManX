package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.EntityInternals;
import kr.hirest.plugman.paper.engine.TargetRef;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.command.CraftConsoleCommandSender;
import org.bukkit.craftbukkit.conversations.ConversationTracker;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Design step 2, run before {@code disablePlugin}, while the plugin is still enabled and its loader open, so that its own
 * close handler can give items back: closes the inventories that belong to the target and abandons its conversations.
 * An inventory belongs to the target when its holder or its view class was defined by the target's loaders, or when the
 * {@link GuiOwnerLedger} saw a target loader on the stack when it was opened. A GUI with a null holder that nobody saw is
 * not found (documented). Conversations are found by {@code getContext().getPlugin()}. Close handlers, abandon listeners
 * and the holder accessors are plugin code: each player and each conversation is guarded on its own, and what was done
 * is counted as it happens. Main thread.
 */
public final class UiCleaner implements CleanStep {
    private final GuiOwnerLedger ledger;
    private final EntityInternals entities;
    private final Supplier<? extends Collection<? extends HumanEntity>> humans;
    private final Supplier<? extends Collection<? extends ConversationTracker>> trackers;

    /**
     * @param humans   players whose open inventory may belong to the target
     * @param trackers conversation trackers of the players and the console
     */
    public UiCleaner(GuiOwnerLedger ledger, EntityInternals entities, Supplier<? extends Collection<? extends HumanEntity>> humans,
                     Supplier<? extends Collection<? extends ConversationTracker>> trackers) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.entities = Objects.requireNonNull(entities, "entities");
        this.humans = Objects.requireNonNull(humans, "humans");
        this.trackers = Objects.requireNonNull(trackers, "trackers");
    }

    /** The online players and the console of the running server. */
    public static UiCleaner live(GuiOwnerLedger ledger, EntityInternals entities) {
        return new UiCleaner(ledger, entities, () -> List.copyOf(Bukkit.getOnlinePlayers()), () -> {
            var out = new ArrayList<ConversationTracker>();
            for (var player : Bukkit.getOnlinePlayers()) if (player instanceof CraftPlayer craft) out.add(entities.conversations(craft));
            if (Bukkit.getConsoleSender() instanceof CraftConsoleCommandSender console) out.add(entities.conversations(console));
            return out;
        });
    }

    @Override
    public String name() {
        return "ui";
    }

    @Override
    public void run(CleanRun run) {
        var failures = new Failures();
        failures.attempt(() -> inventories(run, failures));
        failures.attempt(() -> conversations(run, failures));
        failures.rethrow();
    }

    private void inventories(CleanRun run, Failures failures) {
        for (var human : List.copyOf(humans.get())) {
            failures.attempt(() -> {
                if (!owned(run.target(), human, human.getOpenInventory())) return;
                human.closeInventory();
                run.count(MessageKey.CLEAN_INVENTORIES, 1);
            });
        }
    }

    private boolean owned(TargetRef target, HumanEntity human, InventoryView view) {
        var holder = view.getTopInventory().getHolder(false);
        if (target.classOwned(holder) || holder instanceof Plugin plugin && target.owns(plugin)) return true;
        return target.classOwned(view) || ledger.openedBy(human.getUniqueId(), target);
    }

    private void conversations(CleanRun run, Failures failures) {
        for (var tracker : trackers.get()) {
            var queue = entities.conversationQueue(tracker);
            for (var conversation : new ArrayList<>(queue)) {
                failures.attempt(() -> {
                    if (!run.target().owns(conversation.getContext().getPlugin())) return;
                    try {
                        conversation.abandon();
                    } finally {
                        queue.removeIf(held -> held == conversation);
                        run.count(MessageKey.CLEAN_CONVERSATIONS, 1);
                    }
                });
            }
        }
    }
}
