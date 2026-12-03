package kr.hirest.plugman.paper;

import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import bukkit.com.rylinaux.plugman.api.PlugManPostOperationEvent;
import bukkit.com.rylinaux.plugman.api.PlugManPreOperationEvent;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static kr.hirest.plugman.paper.PaperHooksRig.done;
import static kr.hirest.plugman.paper.PaperHooksRig.failure;
import static kr.hirest.plugman.paper.PaperHooksRig.members;
import static kr.hirest.plugman.paper.PaperHooksRig.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The hooks against the real state vault, in the order core calls them (see {@link PaperHooksRig}).
 */
class PaperHooksTest {
    private PaperHooksRig rig;

    @BeforeEach
    void open() {
        rig = new PaperHooksRig();
    }

    @AfterEach
    void close() {
        rig.close();
        PlugManBridge.setOn(false);
    }

    private static PlugManPreOperationEvent pre(Object event) {
        return assertInstanceOf(PlugManPreOperationEvent.class, event);
    }

    private static PlugManPostOperationEvent post(Object event) {
        return assertInstanceOf(PlugManPostOperationEvent.class, event);
    }

    @Test
    void aReloadHandsTheSavedValuesToTheNewInstance() {
        var old = FakePlugins.plugin("Shop");
        assertTrue(PlugManAPI.registerStateKeeper(old, out -> {
            out.put("count", 3);
            out.put("names", new ArrayList<>(List.of("a", "b")));
        }));
        var group = members("Shop", "1.0");
        var id = rig.start(Op.RELOAD, group);
        assertEquals(1, rig.events.size(), "the pre event fires once, in before");
        var before = pre(rig.events.getFirst());
        assertEquals("reload", before.operation());
        assertEquals(List.of("Shop"), before.plugins());
        assertFalse(before.data());
        assertTrue(before.force());

        var created = FakePlugins.plugin("Shop");
        var handed = PlugManAPI.handedState(created).orElseThrow();
        assertEquals("1.0", handed.fromVersion());
        assertFalse(handed.afterRollback());
        assertEquals(Set.of("count", "names"), handed.keys());
        assertEquals(Optional.of(3), handed.get("count", Integer.class));
        assertEquals(List.of("a", "b"), handed.get("names").orElseThrow());
        assertTrue(handed.get("count", String.class).isEmpty());
        assertTrue(handed.get("missing").isEmpty());
        assertEquals(1, rig.events.size());

        rig.end(id, done(Op.RELOAD, group));
        assertEquals(2, rig.events.size());
        var after = post(rig.events.getLast());
        assertEquals("reload", after.operation());
        assertEquals(List.of("Shop"), after.plugins());
        assertTrue(after.success());
        assertFalse(after.rolledBack());
        assertTrue(after.failedPlugin().isEmpty());
        assertTrue(after.failedStep().isEmpty());
        assertTrue(PlugManAPI.handedState(created).isEmpty(), "empty once the operation is closed");
        assertTrue(handed.get("count").isEmpty(), "a kept HandedState reads nothing either");
    }

    @Test
    void afterARollbackTheOldInstanceGetsItsValuesAndTheEventSaysSo() {
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Shop"), out -> out.put("count", 7));
        var group = members("Shop", "1.0");
        var id = rig.start(Op.RELOAD, group);
        rig.vault.rolledBack(new PluginId("Shop"));

        var restored = PlugManAPI.handedState(FakePlugins.plugin("Shop")).orElseThrow();
        assertTrue(restored.afterRollback());
        assertEquals(Optional.of(7), restored.get("count", Integer.class));

        rig.end(id, result(Op.RELOAD, false, true, group, List.of(failure(Step.LOAD, new PluginId("Shop")))));
        var after = post(rig.events.getLast());
        assertFalse(after.success());
        assertTrue(after.rolledBack());
        assertEquals(Optional.of("Shop"), after.failedPlugin());
        assertEquals(Optional.of("load"), after.failedStep());
    }

    @Test
    void aBundleWithTwoKeepersGivesEachPluginOnlyItsOwnValues() {
        var calls = new AtomicInteger();
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Shop"), out -> {
            calls.incrementAndGet();
            out.put("k", 1);
        });
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Bank"), out -> {
            calls.incrementAndGet();
            out.put("k", 2);
            out.put("only-bank", "x");
        });
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Idle"), out -> {
            throw new AssertionError("Idle is not in the bundle");
        });
        var group = members("Shop", "1", "Bank", "2");
        var id = rig.start(Op.RELOAD, group);
        assertEquals(2, calls.get());
        assertEquals(1, rig.events.size(), "one pre event for the bundle, not one per plugin");
        assertEquals(List.of("Shop", "Bank"), pre(rig.events.getFirst()).plugins());

        var shop = PlugManAPI.handedState(FakePlugins.plugin("Shop")).orElseThrow();
        var bank = PlugManAPI.handedState(FakePlugins.plugin("Bank")).orElseThrow();
        assertEquals(Set.of("k"), shop.keys());
        assertEquals(Optional.of(1), shop.get("k", Integer.class));
        assertEquals(Set.of("k", "only-bank"), bank.keys());
        assertEquals(Optional.of(2), bank.get("k", Integer.class));
        assertEquals("2", bank.fromVersion());
        assertTrue(PlugManAPI.handedState(FakePlugins.plugin("Idle")).isEmpty());
        rig.end(id, done(Op.RELOAD, group));
        assertEquals(2, rig.events.size());
    }

    @Test
    void aKeeperThatThrowsLeavesTheHooksAsItWasAndItsValuesAreDropped() {
        var failure = new IllegalStateException("boom");
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Shop"), out -> {
            out.put("half", 1);
            throw failure;
        });
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Bank"), out -> out.put("k", 2));
        var id = rig.start(Op.RELOAD, members("Shop", "1", "Bank", "1"));
        assertEquals(1, rig.keeperFailures.size());
        assertSame(failure, rig.keeperFailures.getFirst(), "the hooks hand the exception to core unchanged");
        assertTrue(PlugManAPI.handedState(FakePlugins.plugin("Shop")).isEmpty(), "nothing of a keeper that failed halfway");
        assertEquals(Optional.of(2), PlugManAPI.handedState(FakePlugins.plugin("Bank")).orElseThrow().get("k", Integer.class));
        rig.end(id, done(Op.RELOAD, members("Shop", "1", "Bank", "1")));
    }

    @Test
    void aRejectedValueReachesTheKeeperAsAnIllegalArgumentException() {
        var caught = new ArrayList<IllegalArgumentException>();
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Shop"), out -> {
            try {
                out.put("task", (Runnable) () -> {
                });
            } catch (IllegalArgumentException e) {
                caught.add(e);
            }
            out.put("ok", 1);
        });
        rig.start(Op.RELOAD, members("Shop", "1"));
        assertEquals(1, caught.size());
        assertTrue(caught.getFirst().getMessage().startsWith("State value rejected: key 'task'"), caught.getFirst().getMessage());
        assertEquals(1, rig.rejected.size(), "core has it for the report as well");
        assertEquals(Set.of("ok"), PlugManAPI.handedState(FakePlugins.plugin("Shop")).orElseThrow().keys());
        assertTrue(rig.keeperFailures.isEmpty(), "the keeper handled it, so the operation goes on");
    }

    @Test
    void allFiresOneEventPairPerBundleInOrder() {
        var names = List.of("A", "B", "C");
        for (var name : names) {
            var group = members(name, "1");
            rig.end(rig.start(Op.RELOAD, group), done(Op.RELOAD, group));
        }
        assertEquals(6, rig.events.size());
        for (var i = 0; i < names.size(); i++) {
            assertEquals(List.of(names.get(i)), pre(rig.events.get(2 * i)).plugins());
            assertEquals(List.of(names.get(i)), post(rig.events.get(2 * i + 1)).plugins());
        }
    }

    @Test
    void aRefusedOperationFiresNothing() {
        PlugManAPI.pleaseAddMeToGentleUnload(FakePlugins.plugin("Shop"), () -> false);
        var asked = rig.hooks.askUnload(new PluginId("Shop"));
        assertTrue(asked.isPresent(), "core stops at GATE and calls neither before nor after");
        assertTrue(rig.events.isEmpty());
        assertTrue(rig.vault.reader(new PluginId("Shop")).isEmpty());
    }

    @Test
    void failuresWithoutAPluginNameNoPlugin() {
        var group = members("Shop", "1");
        rig.end(rig.start(Op.RELOAD, group), result(Op.RELOAD, false, false, group, List.of(failure(Step.DATA, PluginId.OPERATION))));
        var after = post(rig.events.getLast());
        assertTrue(after.failedPlugin().isEmpty());
        assertEquals(Optional.of("data"), after.failedStep());
    }

    @Test
    void everyKindOfOperationFiresItsPreAndPostEvent() {
        for (var op : List.of(Op.LOAD, Op.UNLOAD, Op.ENABLE, Op.DISABLE)) {
            rig.hooks.before(op, List.of(new PluginId("Shop")), PaperHooksRig.OPTIONS);
            rig.hooks.after(done(op, members("Shop", "1")));
        }
        assertEquals(List.of("load", "unload", "enable", "disable"),
            rig.events.stream().filter(PlugManPreOperationEvent.class::isInstance).map(e -> pre(e).operation()).toList());
        assertEquals(8, rig.events.size());
    }

    @Test
    void whenAnOperationEndsPluginsThatTheServerNoLongerListsLoseTheirRegistrations() {
        var listed = FakePlugins.plugin("Shop");
        var ghost = FakePlugins.plugin("Ghost");
        rig.listed.add(listed);
        PlugManAPI.registerStateKeeper(listed, out -> {
        });
        PlugManAPI.registerStateKeeper(ghost, out -> {
        });
        PlugManAPI.pleaseAddMeToGentleUnload(ghost, () -> true);
        assertEquals(2, PlugManBridge.stateKeepers().size());
        rig.hooks.after(done(Op.RELOAD, members("Shop", "1")));
        assertEquals(List.of(listed), List.copyOf(PlugManBridge.stateKeepers().keySet()));
        assertTrue(PlugManAPI.getGentleUnloads().isEmpty());
    }

    @Test
    void whilePlugManXIsOffNothingIsRunningAndNothingIsHanded() {
        PlugManAPI.registerStateKeeper(FakePlugins.plugin("Shop"), out -> out.put("k", 1));
        var id = rig.start(Op.RELOAD, members("Shop", "1"));
        rig.busy.set(true);
        assertTrue(PlugManAPI.isOperationRunning());
        rig.close();
        assertFalse(PlugManAPI.isOperationRunning());
        assertTrue(PlugManAPI.handedState(FakePlugins.plugin("Shop")).isEmpty());
        assertTrue(PlugManBridge.stateKeepers().isEmpty(), "the registrations end with PlugManX");
        rig.vault.discard();
        assertTrue(id.startsWith("RELOAD"));
        PlugManBridge.setOn(false);
        assertFalse(PlugManAPI.iDoNotWantToBeUnOrReloaded(FakePlugins.plugin("Shop")));
    }
}
