package kr.hirest.plugman.paper.api;

import bukkit.com.rylinaux.plugman.api.HandedState;
import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import bukkit.com.rylinaux.plugman.api.PlugManPostOperationEvent;
import bukkit.com.rylinaux.plugman.api.PlugManPreOperationEvent;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The public API classes with a fake platform behind them.
 */
class PlugManApiTest {
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean main = new AtomicBoolean(true);
    private final List<Plugin> asked = new ArrayList<>();
    private PlugManBridge.Backend backend;

    @AfterEach
    void reset() {
        if (backend != null) PlugManBridge.uninstall(backend);
        PlugManBridge.setOn(false);
    }

    private void install() {
        backend = new PlugManBridge.Backend() {
            @Override
            public boolean operationRunning() {
                return running.get();
            }

            @Override
            public boolean onMainThread() {
                return main.get();
            }

            @Override
            public Optional<HandedState> handedState(Plugin self) {
                asked.add(self);
                return Optional.empty();
            }
        };
        PlugManBridge.install(backend);
    }

    @Test
    void theApiVersionIsTwo() {
        assertEquals(2, PlugManAPI.apiVersion());
    }

    @Test
    void aKeeperIsOnePerPluginAndNeverNull() {
        var plugin = FakePlugins.plugin("Shop");
        assertFalse(PlugManAPI.registerStateKeeper(null, out -> {
        }));
        assertFalse(PlugManAPI.registerStateKeeper(plugin, null));
        assertTrue(PlugManAPI.registerStateKeeper(plugin, out -> {
        }));
        assertFalse(PlugManAPI.registerStateKeeper(plugin, out -> {
        }), "taken");
        PlugManBridge.pluginDisabled(plugin);
        assertTrue(PlugManAPI.registerStateKeeper(plugin, out -> {
        }), "free again once the plugin was disabled");
        PlugManBridge.pluginDisabled(plugin);
    }

    @Test
    void anEntryBelongsToTheInstanceNotToTheName() {
        var old = FakePlugins.plugin("Shop");
        var created = FakePlugins.plugin("Shop");
        assertTrue(old.equals(created), "plugins compare by name, as PluginBase does");
        assertTrue(PlugManAPI.pleaseAddMeToGentleUnload(old, () -> true));
        assertTrue(PlugManAPI.pleaseAddMeToGentleUnload(created, () -> true), "the new instance is not blocked by the entry of the old one");
        assertEquals(1, PlugManAPI.getGentleUnloads().size(), "a map keyed by equals folds them, as in 3.2.1");
        PlugManBridge.pluginDisabled(old);
        var left = PlugManAPI.getGentleUnloads().keySet().iterator().next();
        assertTrue(left == created, "the disable event of the old instance leaves the entry of the new one");
        PlugManBridge.pluginDisabled(created);
        assertTrue(PlugManAPI.getGentleUnloads().isEmpty());
    }

    @Test
    void theGentleTableIsACopy() {
        var plugin = FakePlugins.plugin("Shop");
        assertTrue(PlugManAPI.pleaseAddMeToGentleUnload(plugin, () -> true));
        assertFalse(PlugManAPI.pleaseAddMeToGentleUnload(plugin, () -> false), "taken");
        var copy = PlugManAPI.getGentleUnloads();
        assertEquals(1, copy.size());
        copy.clear();
        assertNotSame(copy, PlugManAPI.getGentleUnloads());
        assertEquals(1, PlugManAPI.getGentleUnloads().size());
        PlugManBridge.pluginDisabled(plugin);
    }

    @Test
    void theDisableEventTakesEveryRegistrationOfThePluginAndOnlyOfIt() throws Exception {
        var shop = FakePlugins.plugin("Shop");
        var bank = FakePlugins.plugin("Bank");
        for (var plugin : List.of(shop, bank)) {
            PlugManAPI.pleaseAddMeToGentleUnload(plugin, () -> true);
            PlugManAPI.registerStateKeeper(plugin, out -> {
            });
        }
        ServerStub.disable(shop, new DisableCleanup());
        assertEquals(List.of(bank), List.copyOf(PlugManAPI.getGentleUnloads().keySet()));
        assertEquals(List.of(bank), List.copyOf(PlugManBridge.stateKeepers().keySet()));
        ServerStub.disable(bank, new DisableCleanup());
        assertTrue(PlugManAPI.getGentleUnloads().isEmpty());
        assertTrue(PlugManBridge.stateKeepers().isEmpty());
    }

    @Test
    void theCleanupRunsAtMonitorSoAfterEveryOtherListener() throws Exception {
        var handler = DisableCleanup.class.getMethod("disabled", PluginDisableEvent.class).getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, handler.priority());
    }

    @Test
    void whileOffNothingIsProtectedAndEveryAnswerIsEmpty() {
        var plugin = FakePlugins.plugin("Shop");
        assertFalse(PlugManAPI.iDoNotWantToBeUnOrReloaded(plugin));
        assertFalse(PlugManAPI.isOperationRunning());
        assertTrue(PlugManAPI.handedState(plugin).isEmpty());
        assertTrue(PlugManAPI.getGentleUnloads().isEmpty());
    }

    @Test
    void thePlugManXFlagGatesTheProtection() {
        var plugin = FakePlugins.plugin("Shop");
        PlugManBridge.setOn(true);
        assertFalse(PlugManAPI.iDoNotWantToBeUnOrReloaded((Plugin) null));
        assertTrue(PlugManAPI.iDoNotWantToBeUnOrReloaded(plugin));
        assertFalse(PlugManAPI.iDoNotWantToBeUnOrReloaded(plugin), "already in");
        assertFalse(PlugManAPI.getGentleUnloads().get(plugin).askingForGentleUnload(), "the entry says no to every unload");
        PlugManBridge.setOn(false);
        assertFalse(PlugManAPI.iDoNotWantToBeUnOrReloaded(FakePlugins.plugin("Bank")));
        PlugManBridge.pluginDisabled(plugin);
    }

    @Test
    void anOperationRunsFromAnyThread() throws Exception {
        install();
        assertFalse(PlugManAPI.isOperationRunning());
        running.set(true);
        var seen = new AtomicReference<Boolean>();
        var thread = new Thread(() -> seen.set(PlugManAPI.isOperationRunning()));
        thread.start();
        thread.join();
        assertEquals(Boolean.TRUE, seen.get());
    }

    @Test
    void handedStateIsForTheMainThreadOnly() throws Exception {
        install();
        var plugin = FakePlugins.plugin("Shop");
        assertTrue(PlugManAPI.handedState(plugin).isEmpty());
        assertEquals(List.of(plugin), asked);
        assertTrue(PlugManAPI.handedState(null).isEmpty());
        main.set(false);
        assertThrows(IllegalStateException.class, () -> PlugManAPI.handedState(plugin));
        assertEquals(1, asked.size(), "a call on the wrong thread asks nobody");
    }

    @Test
    void removingTheLinkEmptiesTheTablesButOnlyForTheLinkThatIsInstalled() {
        install();
        var plugin = FakePlugins.plugin("Shop");
        PlugManAPI.pleaseAddMeToGentleUnload(plugin, () -> true);
        PlugManAPI.registerStateKeeper(plugin, out -> {
        });
        PlugManBridge.uninstall(new ApiLink(new kr.hirest.plugman.core.state.MemoryStateVault(new kr.hirest.plugman.core.state.StateCodec(new kr.hirest.plugman.paper.PaperStateTypes()), reason -> {
        }), () -> false, () -> true));
        assertEquals(1, PlugManAPI.getGentleUnloads().size(), "another link is none of its business");
        PlugManBridge.uninstall(backend);
        assertTrue(PlugManAPI.getGentleUnloads().isEmpty());
        assertTrue(PlugManBridge.stateKeepers().isEmpty());
        assertFalse(PlugManAPI.isOperationRunning());
    }

    @Test
    void theEventsAreSynchronousAndNotCancellable() {
        var pre = new PlugManPreOperationEvent("reload", List.of("A", "B"), true, false);
        var post = new PlugManPostOperationEvent("reload", List.of("A"), false, true, null, "load");
        assertFalse(pre.isAsynchronous());
        assertFalse(post.isAsynchronous());
        assertFalse(Cancellable.class.isAssignableFrom(PlugManPreOperationEvent.class));
        assertFalse(Cancellable.class.isAssignableFrom(PlugManPostOperationEvent.class));
        assertEquals(List.of("A", "B"), pre.plugins());
        assertTrue(pre.data());
        assertFalse(pre.force());
        assertEquals("reload", post.operation());
        assertTrue(post.failedPlugin().isEmpty());
        assertEquals(Optional.of("load"), post.failedStep());
        assertThrows(UnsupportedOperationException.class, () -> pre.plugins().add("C"));
        assertEquals(PlugManPreOperationEvent.getHandlerList(), pre.getHandlers());
        assertEquals(PlugManPostOperationEvent.getHandlerList(), post.getHandlers());
    }
}
