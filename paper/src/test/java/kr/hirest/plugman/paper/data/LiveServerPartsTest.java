package kr.hirest.plugman.paper.data;

import io.papermc.paper.command.brigadier.PaperCommands;
import io.papermc.paper.plugin.lifecycle.event.handler.LifecycleEventHandler;
import io.papermc.paper.plugin.lifecycle.event.types.AbstractLifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.registry.VanillaServer;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.flag.FeatureFlags;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The parts of the live data server that need no server: the real registrar, command tree, events and pack repository. */
class LiveServerPartsTest {
    private static final CommandBuildContext CONTEXT = CommandBuildContext.simple(VanillaServer.get().access(), FeatureFlags.DEFAULT_FLAGS);

    private final Plugin first = FakePlugins.plugin("First");
    private final Plugin second = FakePlugins.plugin("Second");
    private final Plugin third = FakePlugins.plugin("Third");
    private final List<String> ran = new ArrayList<>();
    private final boolean blockBefore = Internals.resolve().plugins().blockPluginReloading();
    private Commands live = commands();
    private final LiveRegistrar registrar = new LiveRegistrar(Internals.resolve().commands(), new LifecycleHandlers(Internals.resolve().plugins()), () -> live);

    private static Commands commands() {
        return new Commands(Commands.CommandSelection.DEDICATED, CONTEXT, true);
    }

    @BeforeEach
    void serve() {
        PaperCommands.INSTANCE.setDispatcher(live, CONTEXT);
        PaperCommands.INSTANCE.invalidate();
    }

    @AfterEach
    void takeOut() {
        ((AbstractLifecycleEventType<?, ?, ?>) (Object) LifecycleEvents.COMMANDS).removeMatching(h -> h.owner() == first || h.owner() == second || h.owner() == third);
        Internals.resolve().plugins().blockPluginReloading(blockBefore);
        PaperCommands.INSTANCE.invalidate();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void handler(Plugin owner, Runnable code) {
        LifecycleEventHandler handler = event -> {
            ran.add(owner.getName());
            code.run();
        };
        ((io.papermc.paper.plugin.lifecycle.event.handler.configuration.AbstractLifecycleEventHandlerConfiguration)
            ((AbstractLifecycleEventType) (Object) LifecycleEvents.COMMANDS).newHandler(handler)).registerFrom(owner);
    }

    private void node(String label, Plugin owner) {
        PaperCommands.INSTANCE.setValid();
        PaperCommands.INSTANCE.register(owner.getPluginMeta(), io.papermc.paper.command.brigadier.Commands.literal(label).build(), null, List.of());
        PaperCommands.INSTANCE.invalidate();
    }

    @Test
    void aFailedReloadIsSeenAndRepairedWithContextAndValidity() {
        assertTrue(registrar.usesLiveCommands());
        var before = registrar.state();
        assertTrue(before.invalid());
        var other = CommandBuildContext.simple(VanillaServer.get().access(), FeatureFlags.DEFAULT_FLAGS);
        PaperCommands.INSTANCE.setDispatcher(commands(), other);
        assertFalse(registrar.usesLiveCommands());
        assertFalse(registrar.state().invalid());
        registrar.repair(before);
        assertTrue(registrar.usesLiveCommands());
        assertSame(CONTEXT, PaperCommands.INSTANCE.getBuildContext());
        assertTrue(registrar.state().invalid());
        registrar.validity(new LiveRegistrar.State(CONTEXT, false));
        assertFalse(registrar.state().invalid());
        assertSame(live.getDispatcher(), dispatcherOfRegistrar());
    }

    private static Object dispatcherOfRegistrar() {
        return ((io.papermc.paper.command.brigadier.ApiMirrorRootNode) PaperCommands.INSTANCE.getDispatcherInternal().getRoot()).getDispatcher();
    }

    @Test
    void aReloadThatWentThroughIsSeen() {
        live = commands();
        assertFalse(registrar.usesLiveCommands());
        PaperCommands.INSTANCE.setDispatcher(live, CONTEXT);
        assertTrue(registrar.usesLiveCommands());
    }

    @Test
    void onlyPluginsThatHadNoTurnAreNamedOnceEachInHandlerOrder() {
        handler(first, () -> { });
        handler(second, () -> { });
        handler(second, () -> { });
        handler(third, () -> { });
        node("one", first);
        assertEquals(List.of("Second", "Third"), registrar.ownersWithoutCommands().stream().filter(p -> p == second || p == third || p == first).map(Plugin::getName).toList());
        assertSame(second, registrar.ownersWithoutCommands().stream().filter(p -> p.getName().equals("Second")).findFirst().orElseThrow());
    }

    @Test
    void aPluginOfTheSameNameIsAnotherOwner() {
        var same = FakePlugins.plugin("First");
        handler(first, () -> { });
        node("one", same);
        assertTrue(registrar.ownersWithoutCommands().stream().anyMatch(p -> p == first));
    }

    @Test
    void firingRunsOneOwnerIntoTheLiveTreeAndKeepsTheValidity() {
        handler(first, () -> { });
        handler(second, () -> PaperCommands.INSTANCE.register(second.getPluginMeta(), io.papermc.paper.command.brigadier.Commands.literal("fromsecond").build(), null, List.of("alias")));
        registrar.fire(second);
        assertEquals(List.of("Second"), ran);
        assertNotNull(live.getDispatcher().getRoot().getChild("fromsecond"));
        assertNotNull(live.getDispatcher().getRoot().getChild("alias"));
        assertTrue(registrar.state().invalid());
        assertFalse(registrar.ownersWithoutCommands().contains(second));
    }

    @Test
    void aHandlerThatThrowsKeepsTheValidityToo() {
        handler(first, () -> {
            throw new IllegalStateException("handler");
        });
        assertThrows(RuntimeException.class, () -> registrar.fire(first));
        assertTrue(registrar.state().invalid());
        assertNull(live.getDispatcher().getRoot().getChild("fromsecond"));
    }

    @Test
    void everyPartOfTheTailRunsWhateverThrowsBeforeIt() {
        var tail = new TailParts(DataProblem::english);
        tail.step(() -> {
            throw new IllegalStateException("structures");
        }).step(() -> ran.add("cache")).commands("Plug", () -> {
            throw new NoClassDefFoundError("gone");
        }).commands("Other", () -> ran.add("commands")).step(() -> {
            throw new StackOverflowError("help");
        }).step(() -> ran.add("event"));
        assertEquals(List.of("cache", "commands", "event"), ran);
        assertEquals(List.of(DataProblem.FINISHING.english(List.of("java.lang.IllegalStateException: structures")),
            DataProblem.COMMANDS.english(List.of("Plug", "java.lang.NoClassDefFoundError: gone")),
            DataProblem.FINISHING.english(List.of("java.lang.StackOverflowError: help"))), tail.problems());
    }

    @Test
    void discoveryKeepsTheSelectionAddsNewPacksAndLeavesDisabledOnesOut() {
        var packs = ServerPacksSource.createVanillaTrustedRepository();
        packs.reload();
        packs.setSelected(List.of("vanilla"), false);
        var available = List.copyOf(packs.getAvailableIds());
        assertTrue(available.size() > 1, available.toString());
        var all = LiveDataServer.discover(packs, List.of());
        assertEquals("vanilla", all.getFirst());
        assertEquals(java.util.Set.copyOf(available), java.util.Set.copyOf(all));
        assertEquals(available.size(), all.size(), "none twice");
        var disabled = available.stream().filter(id -> !id.equals("vanilla")).toList();
        packs.setSelected(List.of("vanilla"), false);
        assertEquals(List.of("vanilla"), LiveDataServer.discover(packs, disabled));
    }
}
