package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.update.StubServer.Reply;
import kr.hirest.plugman.core.update.UpdateResult.State;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the independent review of the update check found: a check that must always end, answers that must have a
 * size, a wait that must have a budget, and a cancel that must reach every request.
 */
class UpdateHardeningTest extends UpdateTestBase {
    private static final int MEGABYTE = 1024 * 1024;

    // ---- finding 1: the flag and the future ----

    @Test
    void anErrorInsideTheRunStillCompletesTheFutureAndFreesTheCheck() {
        var settings = settings();
        var check = new UpdateCheck(platform, () -> {
            throw new StackOverflowError();
        }, settings, settings::newClient, pauses::add);
        var done = check.check(List.of(plugin("Foo", "1.0")));
        try {
            platform.tasks().runAsync();
        } catch (Throwable handedToTheTestByTheFakeTasks) {
            // a real scheduler would lose it
        }
        assertTrue(done.isDone(), "the future completes");
        assertTrue(done.isCompletedExceptionally());
        assertFalse(check.running(), "the next check may start");
    }

    @Test
    void aSchedulerThatThrowsFailsTheFutureAndLeavesTheCheckFree() {
        var failing = new Tasks() {
            @Override
            public void main(Runnable r) {
                platform.tasks().main(r);
            }

            @Override
            public void async(Runnable r) {
                throw new IllegalStateException("the plugin is disabled");
            }

            @Override
            public void asyncLater(Duration d, Runnable r) {
                platform.tasks().asyncLater(d, r);
            }

            @Override
            public boolean onMain() {
                return platform.tasks().onMain();
            }
        };
        var withFailingTasks = (Platform) Proxy.newProxyInstance(Platform.class.getClassLoader(), new Class<?>[]{Platform.class},
            (proxy, method, args) -> {
                if (method.getName().equals("tasks")) return failing;
                try {
                    return method.invoke(platform, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        var settings = settings();
        var check = new UpdateCheck(withFailingTasks, () -> config, settings, settings::newClient, pauses::add);
        var done = assertDoesNotThrow(() -> check.check(List.of(plugin("Foo", "1.0"))));
        assertTrue(done.isCompletedExceptionally());
        assertFalse(check.running());
        modrinth(Map.of(), Map.of());
        assertEquals(State.UNKNOWN, run(check(), List.of(plugin("Foo", "1.0"))).getFirst().state(), "and a later check works");
    }

    // ---- finding 7: hashing, the size of an answer, the wait, the cancel ----

    @Test
    void closeBeforeTheHashingStartsHashesNothing() {
        var check = check();
        var gone = info("Gone", "1.0", root.resolve("plugins").resolve("missing.jar"));
        var done = check.check(List.of(gone));
        check.close();
        platform.tasks().runAsync();
        var result = done.join().getFirst();
        assertEquals(State.ERROR, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Gone", Reason.of(MessageKey.CHECK_CANCELLED)), result.reason(), "not the error of the missing file");
    }

    @Test
    void anAnswerOfMoreThanEightMegabytesIsAnErrorNotAnOutOfMemory() {
        server.route("POST /v2/version_files", Reply.json("{}" + " ".repeat(8 * MEGABYTE + 1)));
        var result = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.ERROR, result.state());
        assertTrue(result.reason().args().get(1).toString().contains("too large"), result.reason().toString());
    }

    @Test
    void anAnswerOfSevenMegabytesIsStillRead() {
        server.route("POST /v2/version_files", Reply.json("{}" + " ".repeat(7 * MEGABYTE)));
        assertEquals(State.UNKNOWN, run(plugin("Foo", "1.0")).getFirst().state());
    }

    @Test
    void theWaitsOfOneCheckShareOneBudgetOfSixtySeconds() {
        var plugins = new ArrayList<PluginInfo>();
        for (var i = 0; i < 201; i++) plugins.add(plugin("P" + i, "1"));
        server.route("POST /v2/version_files",
            Reply.status(429).header("X-Ratelimit-Reset", "40"), Reply.json("{}"),
            Reply.status(429).header("X-Ratelimit-Reset", "40"), Reply.json("{}"),
            Reply.status(429).header("X-Ratelimit-Reset", "40"), Reply.json("{}"));
        var results = run(check(), plugins);
        assertEquals(List.of(Duration.ofSeconds(40), Duration.ofSeconds(20)), pauses, "the second wait is what is left");
        assertEquals(200, results.stream().filter(result -> result.state() == State.UNKNOWN).count());
        var last = results.getLast();
        assertEquals(State.ERROR, last.state(), "no budget left: the third 429 is an error at once");
        assertEquals(Reason.of(MessageKey.CHECK_ERROR, "P200", Reason.of(MessageKey.CHECK_HTTP, "429")), last.reason());
        assertEquals(5, server.requestsTo("/v2/version_files").size(), "and no request is repeated for nothing");
    }

    @Test
    void retryAfterIsHonouredInSecondsAndAsADate() {
        server.route("POST /v2/version_files", Reply.status(429).header("Retry-After", "5"), Reply.json("{}"));
        run(plugin("Foo", "1.0"));
        assertEquals(List.of(Duration.ofSeconds(5)), pauses);
        pauses.clear();
        server.route("POST /v2/version_files", Reply.status(429).header("Retry-After", "Wed, 21 Oct 2015 07:28:00 GMT"), Reply.json("{}"));
        run(plugin("Foo", "1.0"));
        assertEquals(List.of(Duration.ofSeconds(1)), pauses, "a date in the past is the shortest wait");
        pauses.clear();
        server.route("POST /v2/version_files", Reply.status(429).header("Retry-After", "86400"), Reply.json("{}"));
        run(plugin("Foo", "1.0"));
        assertEquals(List.of(Duration.ofSeconds(60)), pauses, "never more than the budget");
    }

    @Test
    void aCancelThatComesWhileTheClientIsBeingMadeStopsTheRequest() {
        var settings = settings();
        var session = new AtomicReference<HttpSession>();
        var opened = new HttpSession(settings, () -> {
            session.get().cancel();
            return settings.newClient();
        }, null, reason -> {
        });
        session.set(opened);
        server.route("GET /x", Reply.json("{}"));
        assertThrows(CheckFailure.class, () -> opened.get(server.uri().resolve("/x")));
        assertEquals(0, server.requests.size(), "nothing went out after the cancel");
        opened.close();
    }
}
