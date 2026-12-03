package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.OwnedHolder;
import org.bukkit.conversations.Conversable;
import org.bukkit.conversations.Conversation;
import org.bukkit.conversations.Prompt;
import org.bukkit.craftbukkit.conversations.ConversationTracker;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiCleanerTest {
    private static final Internals INTERNALS = Internals.resolve();
    private final IsolatedLoader own = new IsolatedLoader(OwnedHolder.class);
    private final Plugin target = FakePlugins.plugin("Target");
    private final TargetRef ref = new TargetRef(target.getPluginMeta(), target, List.of(own));
    private final GuiOwnerLedger ledger = new GuiOwnerLedger();
    private final List<String> closed = new ArrayList<>();

    private HumanEntity human(String name, UUID id, InventoryHolder holder) {
        var inventory = (Inventory) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Inventory.class}, (p, m, a) -> switch (m.getName()) {
            case "getHolder" -> holder;
            default -> throw new UnsupportedOperationException(m.getName());
        });
        var view = (InventoryView) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{InventoryView.class}, (p, m, a) -> switch (m.getName()) {
            case "getTopInventory" -> inventory;
            case "hashCode" -> 1;
            case "equals" -> p == a[0];
            default -> throw new UnsupportedOperationException(m.getName());
        });
        return (HumanEntity) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{HumanEntity.class}, (p, m, a) -> switch (m.getName()) {
            case "getOpenInventory" -> view;
            case "getUniqueId" -> id;
            case "closeInventory" -> {
                closed.add(name);
                yield null;
            }
            case "hashCode" -> id.hashCode();
            case "equals" -> p == a[0];
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void inventoriesOfTheTargetAreClosedByHolderOrLedgerOthersStay() {
        var byHolder = human("by-holder", UUID.randomUUID(), (InventoryHolder) own.instance(OwnedHolder.class));
        var foreignHolder = human("foreign-holder", UUID.randomUUID(), new OwnedHolder());
        var anonymousId = UUID.randomUUID();
        var byLedger = human("by-ledger", anonymousId, null);
        var unseen = human("unseen", UUID.randomUUID(), null);
        ledger.record(anonymousId, List.of(own));
        var step = new UiCleaner(ledger, INTERNALS.entities(), () -> List.of(byHolder, foreignHolder, byLedger, unseen), List::of);

        var report = new Cleaner(List.of(step), reason -> "").run(ref);

        assertEquals(List.of("by-holder", "by-ledger"), closed);
        assertEquals(List.of(new CleanCount("inventories", 2)), report.counts());
        assertEquals(List.of(), report.failures());
    }

    @Test
    void conversationsOfThePluginAreAbandonedAndLeaveTheQueue() {
        var tracker = new ConversationTracker();
        var forWhom = (Conversable) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Conversable.class}, (p, m, a) -> null);
        var mine = new Conversation(target, forWhom, Prompt.END_OF_CONVERSATION);
        var lookalike = new Conversation(FakePlugins.plugin("Target"), forWhom, Prompt.END_OF_CONVERSATION);
        var other = new Conversation(FakePlugins.plugin("Other"), forWhom, Prompt.END_OF_CONVERSATION);
        INTERNALS.entities().conversationQueue(tracker).addAll(List.of(mine, lookalike, other));
        var step = new UiCleaner(ledger, INTERNALS.entities(), List::of, () -> List.of(tracker));

        var report = new Cleaner(List.of(step), reason -> "").run(ref);

        assertEquals(List.of(new CleanCount("conversations", 1)), report.counts());
        assertEquals(List.of(lookalike, other), INTERNALS.entities().conversationQueue(tracker));
        assertTrue(report.failures().isEmpty());
    }
}
