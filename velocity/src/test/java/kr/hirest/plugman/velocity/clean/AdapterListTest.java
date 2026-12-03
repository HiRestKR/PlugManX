package kr.hirest.plugman.velocity.clean;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** The proxy iterates its handler adapter list without a lock; the swap makes it safe to remove an adapter meanwhile. */
class AdapterListTest extends CleanerTest {
    @Test
    void theHandlerAdapterListIsACopyOnWriteListAfterTheSwap() {
        assertTrue(world.internals.events().handlerAdapters(world.events) instanceof CopyOnWriteArrayList<?>,
            world.internals.events().handlerAdapters(world.events).getClass().getName());
    }

    @Test
    void anAdapterThatIsRemovedWhileAnotherPluginRegistersListenersBreaksNothing() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        var statics = new StaticLeftovers(world.internals, world.events, world.server);
        for (var i = 0; i < 50; i++) {
            world.call(target, "adapter");
            var registering = Thread.ofPlatform().daemon().start(() -> {
                try {
                    for (var n = 0; n < 20; n++) world.call(other, "listen");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            statics.clean(CleanTarget.of(target.container()), kr.hirest.plugman.velocity.testkit.ProxyWorld.log());
            registering.join(10_000);
        }
        assertTrue(statics.remaining(target.instance().getClass().getClassLoader()) == 0);
    }
}
