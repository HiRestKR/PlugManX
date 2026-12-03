package kr.hirest.plugman.paper.registry;

import com.destroystokyo.paper.profile.PlayerProfile;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(120)
class LoginHoldTest {
    private static CompletableFuture<Void> login(LoginHold hold) {
        var started = new CompletableFuture<Void>();
        var done = new CompletableFuture<Void>();
        Thread.ofPlatform().daemon().start(() -> {
            started.complete(null);
            hold.await();
            done.complete(null);
        });
        started.join();
        return done;
    }

    @Test
    void withoutAHoldALoginGoesOnAtOnce() {
        login(new LoginHold(Duration.ofMinutes(5))).orTimeout(60, TimeUnit.SECONDS).join();
    }

    @Test
    void aLoginWaitsForTheEndOfTheHoldAndTheNextOneDoesNot() throws Exception {
        var hold = new LoginHold(Duration.ofMinutes(5));
        var held = hold.hold();
        var waiting = login(hold);
        Thread.sleep(200);
        assertFalse(waiting.isDone());
        held.close();
        waiting.orTimeout(60, TimeUnit.SECONDS).join();
        login(hold).orTimeout(60, TimeUnit.SECONDS).join();
    }

    @Test
    void aLoginNeverWaitsLongerThanTheLimit() {
        var hold = new LoginHold(Duration.ofMillis(150));
        var start = System.nanoTime();
        var held = hold.hold();
        login(hold).orTimeout(60, TimeUnit.SECONDS).join();
        assertTrue(System.nanoTime() - start >= Duration.ofMillis(140).toNanos());
        held.close();
    }

    @Test
    void twoHoldsAtOnceAreAnErrorAndAClosedOneCanBeFollowed() {
        var hold = new LoginHold();
        var held = hold.hold();
        assertThrows(IllegalStateException.class, hold::hold);
        held.close();
        hold.hold().close();
    }

    /** The real event through a real handler list, on a login thread. */
    @Test
    void aRealPreLoginEventWaitsForTheHold() throws Exception {
        var hold = new LoginHold(Duration.ofMinutes(5));
        var method = LoginHold.class.getMethod("onPreLogin", AsyncPlayerPreLoginEvent.class);
        var annotation = method.getAnnotation(EventHandler.class);
        var listener = new RegisteredListener(hold, EventExecutor.create(method, AsyncPlayerPreLoginEvent.class), annotation.priority(),
            FakePlugins.plugin("PlugMan"), annotation.ignoreCancelled());
        AsyncPlayerPreLoginEvent.getHandlerList().register(listener);
        try {
            var event = new AsyncPlayerPreLoginEvent("Player", InetAddress.getLoopbackAddress(), UUID.randomUUID(), false,
                (PlayerProfile) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PlayerProfile.class}, (proxy, called, args) -> null));
            assertTrue(event.isAsynchronous());
            var held = hold.hold();
            var login = CompletableFuture.supplyAsync(() -> {
                try {
                    for (var each : event.getHandlers().getRegisteredListeners()) each.callEvent(event);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return event.getLoginResult();
            });
            assertThrows(TimeoutException.class, () -> login.get(200, TimeUnit.MILLISECONDS));
            held.close();
            assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, login.get(60, TimeUnit.SECONDS));
        } finally {
            AsyncPlayerPreLoginEvent.getHandlerList().unregister(listener);
        }
    }

    @Test
    void theListenerIsTheFirstOfTheAsyncPreLogin() throws Exception {
        var method = LoginHold.class.getMethod("onPreLogin", AsyncPlayerPreLoginEvent.class);
        assertEquals(EventPriority.LOWEST, method.getAnnotation(EventHandler.class).priority());
    }
}
