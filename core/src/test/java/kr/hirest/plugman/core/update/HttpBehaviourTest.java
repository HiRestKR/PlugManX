package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.update.StubServer.Reply;
import kr.hirest.plugman.core.update.UpdateResult.State;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpBehaviourTest extends UpdateTestBase {
    private void known(String hash) {
        server.route("POST /v2/version_files/update", request -> Reply.json("{\"" + hash + "\":" + version("v1", "1.0", null, hash) + "}"));
    }

    @Test
    void a429WithTheHeaderIsWaitedOutOnceAndAskedAgain() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        known(hash);
        server.route("POST /v2/version_files", Reply.status(429).header("X-Ratelimit-Reset", "7"),
            Reply.json("{\"" + hash + "\":" + version("v1", "1.0", null, hash) + "}"));
        assertEquals(State.UP_TO_DATE, run(foo).getFirst().state());
        assertEquals(List.of(Duration.ofSeconds(7)), pauses);
        assertEquals(List.of(Reason.of(MessageKey.CHECK_RATE_LIMITED, "7")), progress);
        assertEquals(2, server.requestsTo("/v2/version_files").size());
        assertEquals(server.requestsTo("/v2/version_files").get(0).body(), server.requestsTo("/v2/version_files").get(1).body());
    }

    @Test
    void theWaitIsTenSecondsWithoutAUsableHeaderAndAtMostSixty() {
        var cases = Map.of("none", Duration.ofSeconds(10), "abc", Duration.ofSeconds(10), "", Duration.ofSeconds(10),
            "0", Duration.ofSeconds(1), "-5", Duration.ofSeconds(1), "45", Duration.ofSeconds(45), "3600", Duration.ofSeconds(60),
            "99999999999999999999", Duration.ofSeconds(10));
        for (var entry : cases.entrySet()) {
            pauses.clear();
            var reply = Reply.status(429);
            if (!entry.getKey().equals("none")) reply = reply.header("X-Ratelimit-Reset", entry.getKey());
            server.route("POST /v2/version_files", reply, Reply.json("{}"));
            run(plugin("Foo", "1.0"));
            assertEquals(List.of(entry.getValue()), pauses, "header " + entry.getKey());
        }
    }

    @Test
    void aSecond429IsAnErrorAndIsNotWaitedOutAgain() {
        server.route("POST /v2/version_files", Reply.status(429).header("X-Ratelimit-Reset", "2"));
        var result = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.ERROR, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_HTTP, "429")), result.reason());
        assertEquals(1, pauses.size());
        assertEquals(2, server.requestsTo("/v2/version_files").size());
    }

    @Test
    void aLaterBatchMayWaitAgainWhileTheBudgetLasts() {
        var plugins = new java.util.ArrayList<kr.hirest.plugman.core.model.PluginInfo>();
        for (var i = 0; i < 101; i++) plugins.add(plugin("P" + i, "1"));
        server.route("POST /v2/version_files", Reply.status(429).header("X-Ratelimit-Reset", "1"), Reply.json("{}"),
            Reply.status(429).header("X-Ratelimit-Reset", "2"), Reply.json("{}"));
        var results = run(check(), plugins);
        assertTrue(results.stream().allMatch(result -> result.state() == State.UNKNOWN));
        assertEquals(List.of(Duration.ofSeconds(1), Duration.ofSeconds(2)), pauses);
    }

    // ---- lifecycle ----

    @Test
    void nothingIsSentAndNoClientMadeBeforeACheckIsAskedFor() {
        var check = check();
        assertFalse(check.running());
        assertEquals(0, server.requests.size());
        assertEquals(0, clients.size());
    }

    @Test
    void theClientIsMadeAtTheFirstRequestAndClosedAfterTheCheck() {
        modrinthEmpty();
        run(plugin("Foo", "1.0"));
        assertEquals(1, clients.size());
        assertTrue(clients.getFirst().isTerminated());
        run(plugin("Foo", "1.0"));
        assertEquals(2, clients.size(), "a client per check, none kept in between");
    }

    @Test
    void aCheckWhereEveryPluginIsExcludedMakesNoClient() {
        config = new kr.hirest.plugman.core.config.ConfigValues.UpdateCheck(java.util.Set.of(new kr.hirest.plugman.core.model.PluginId("Foo")), Map.of());
        run(plugin("Foo", "1.0"));
        assertEquals(0, clients.size());
        assertEquals(0, server.requests.size());
    }

    @Test
    void nothingRunsOnTheCallingThread() throws Exception {
        modrinthEmpty();
        var check = check();
        var foo = plugin("Foo", "1.0");
        var done = platform.tasks().callMain(() -> check.check(List.of(foo)));
        assertEquals(0, server.requests.size());
        assertFalse(done.isDone());
        assertTrue(check.running());
        platform.tasks().runAsync();
        assertEquals(State.UNKNOWN, done.join().getFirst().state());
        assertFalse(check.running());
    }

    @Test
    void aSecondCheckWhileOneRunsIsRefusedAndALaterOneWorks() {
        modrinthEmpty();
        var check = check();
        var foo = plugin("Foo", "1.0");
        var first = check.check(List.of(foo));
        var second = check.check(List.of(foo));
        assertTrue(second.isCompletedExceptionally());
        platform.tasks().runAsync();
        assertEquals(1, first.join().size());
        var third = check.check(List.of(foo));
        platform.tasks().runAsync();
        assertEquals(1, third.join().size());
    }

    @Test
    void aClosedCheckRefusesNewChecks() {
        var check = check();
        check.close();
        assertTrue(check.check(List.of(plugin("Foo", "1.0"))).isCompletedExceptionally());
        assertThrows(java.util.concurrent.CompletionException.class, () -> check.check(List.of()).join());
    }

    private void modrinthEmpty() {
        modrinth(Map.of(), Map.of());
    }
}
