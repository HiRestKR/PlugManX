package kr.hirest.plugman.paper.lifecycle;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.types.MonitorableLifecycleEventType;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.check.PluginLists;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real event types and the real runner flag; the handlers are ours. */
class LifecycleHandlersTest {
    private final PluginLists lists = Internals.resolve().plugins();
    private final LifecycleHandlers handlers = new LifecycleHandlers(lists);
    private final List<MonitorableLifecycleEventType<LifecycleEventOwner, LifecycleEvent>> made = new ArrayList<>();
    private boolean flagBefore;

    @BeforeEach
    void remember() {
        flagBefore = lists.blockPluginReloading();
        lists.blockPluginReloading(false);
    }

    @AfterEach
    void restore() {
        lists.lifecycleEventTypes().removeAll(made);
        lists.blockPluginReloading(flagBefore);
    }

    private MonitorableLifecycleEventType<LifecycleEventOwner, LifecycleEvent> type(String name) {
        var type = new MonitorableLifecycleEventType<LifecycleEventOwner, LifecycleEvent>(name, LifecycleEventOwner.class);
        made.add(type);
        return type;
    }

    private static BootstrapContext bootstrap(String name) {
        var meta = FakePlugins.meta(name);
        return (BootstrapContext) Proxy.newProxyInstance(LifecycleHandlersTest.class.getClassLoader(), new Class<?>[]{BootstrapContext.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getPluginMeta" -> meta;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "FakeBootstrap(" + name + ")";
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }

    @Test
    void everyHandlerIsSeenAndNoneIsRemoved() {
        var first = type("test-first");
        var second = type("test-second");
        var plugin = FakePlugins.plugin("Alpha");
        var ctx = bootstrap("Alpha");
        first.newHandler(event -> {
        }).registerFrom(plugin);
        first.newHandler(event -> {
        }).registerFrom(plugin);
        second.newHandler(event -> {
        }).registerFrom(ctx);

        var all = handlers.all();
        assertEquals(3, all.size());
        assertEquals(List.of(plugin, plugin, ctx), all.stream().map(LifecycleHandlers.Handler::owner).toList());
        assertSame(first, all.getFirst().type());
        assertEquals(List.of(false, false, true), all.stream().map(LifecycleHandlers.Handler::blocksReloading).toList());
        assertEquals(1, handlers.ownedBy(owner -> owner == ctx).size());
        assertEquals(2, handlers.ownedBy(owner -> owner == plugin).size());
        assertEquals(3, handlers.all().size(), "visiting twice changes nothing");
    }

    @Test
    void theBlockFlagFollowsTheRemainingHandlersAndIsWrittenOnlyWhenItDiffers() {
        var type = type("test-block");
        var ctx = bootstrap("Beta");
        type.newHandler(event -> {
        }).registerFrom(ctx);
        assertTrue(lists.blockPluginReloading(), "the server sets it when a bootstrap handler registers");
        assertTrue(handlers.anyBlocksReloading());
        assertFalse(handlers.recomputeBlockFlag(), "already right, nothing written");

        type.removeMatching(handler -> handler.owner() == ctx);
        assertTrue(lists.blockPluginReloading(), "the server never lowers it by itself");
        assertFalse(handlers.anyBlocksReloading());
        assertTrue(handlers.recomputeBlockFlag());
        assertFalse(lists.blockPluginReloading());
        assertFalse(handlers.recomputeBlockFlag());
    }

    @Test
    void anotherBootstrapHandlerKeepsTheFlagUp() {
        var type = type("test-keep");
        var gone = bootstrap("Gone");
        var stays = bootstrap("Stays");
        type.newHandler(event -> {
        }).registerFrom(gone);
        type.newHandler(event -> {
        }).registerFrom(stays);
        type.removeMatching(handler -> handler.owner() == gone);
        assertFalse(handlers.recomputeBlockFlag());
        assertTrue(lists.blockPluginReloading());
    }

    @Test
    void handlersAreRemovedByPluginNameAndTheBlockFlagStepFollows() {
        var type = type("test-by-name");
        var ctx = bootstrap("Delta");
        var plugin = FakePlugins.plugin("Delta");
        var other = FakePlugins.plugin("Epsilon");
        type.newHandler(event -> {
        }).registerFrom(ctx);
        type.newHandler(event -> {
        }).registerFrom(plugin);
        type.newHandler(event -> {
        }).registerFrom(other);
        assertTrue(lists.blockPluginReloading());

        assertEquals(2, handlers.removeOwnedByName("Delta"), "plugin and bootstrap context of the name");
        assertEquals(0, handlers.removeOwnedByName("Delta"));
        assertEquals(1, handlers.all().size());
        var step = new kr.hirest.plugman.paper.clean.BlockReloadFlag(handlers);
        var report = new kr.hirest.plugman.paper.clean.Cleaner(List.of(step), reason -> "")
            .run(new kr.hirest.plugman.paper.engine.TargetRef(plugin.getPluginMeta(), plugin, List.of()));
        assertEquals(List.of(), report.failures());
        assertFalse(lists.blockPluginReloading());
    }

    @Test
    void aPluginHandlerNeverBlocks() {
        var type = type("test-plugin");
        type.newHandler(event -> {
        }).registerFrom(FakePlugins.plugin("Gamma"));
        assertFalse(handlers.anyBlocksReloading());
        assertFalse(lists.blockPluginReloading());
        assertFalse(handlers.recomputeBlockFlag());
    }
}
