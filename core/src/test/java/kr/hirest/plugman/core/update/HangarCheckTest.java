package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.update.StubServer.Reply;
import kr.hirest.plugman.core.update.UpdateResult.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HangarCheckTest extends UpdateTestBase {
    private static final String PROJECT = "/api/v1/projects/foo-project/versions";
    private static final String FUTURE = "2999-01-01T00:00:00Z";
    private static final String PAST = "2000-01-01T00:00:00Z";

    @BeforeEach
    void modrinthKnowsNothing() {
        modrinth(Map.of(), Map.of());
        config = new ConfigValues.UpdateCheck(Set.of(), Map.of(new PluginId("Foo"), "foo-project"));
    }

    @Test
    void theRequestIsTheDesignedOne() {
        server.route("GET " + PROJECT, Reply.json(hangar("2.0", "abc", null)));
        var result = run(plugin("Foo", "1.0")).getFirst();
        var request = server.requestsTo(PROJECT).getFirst();
        assertEquals(PROJECT + "?limit=1&offset=0&channel=Release&platform=PAPER&platformVersion=26.3", request.target());
        assertEquals("GET", request.method());
        assertEquals("HiRestKR/PlugManX/test", request.header("User-Agent"));
        assertEquals(State.OUTDATED, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_OUT_OF_DATE, "Foo", "1.0", "2.0", "Hangar"), result.reason());
    }

    @Test
    void theVelocityPlatformIsAskedForByName() {
        var velocity = kr.hirest.plugman.core.testkit.FakePlatform.velocity(root.resolve("v"));
        server.route("GET " + PROJECT, Reply.json(hangar("2.0", "abc", null)));
        var done = check(velocity).check(List.of(plugin("Foo", "1.0")));
        velocity.tasks().runAsync();
        done.join();
        assertTrue(server.requestsTo(PROJECT).getFirst().target().contains("platform=VELOCITY&platformVersion=26.3"));
    }

    @Test
    void theSameFileIsUpToDateWhateverTheCaseOfTheHash() {
        var foo = plugin("Foo", "1.0");
        server.route("GET " + PROJECT, Reply.json(hangar("1.5", sha256(foo).toUpperCase(java.util.Locale.ROOT), null)));
        assertEquals(State.UP_TO_DATE, run(foo).getFirst().state());
    }

    @Test
    void aFileHangarDoesNotHostIsComparedByVersionName() {
        server.route("GET " + PROJECT, Reply.json(hangar("v1.0", null, "https://example.org/foo.jar")));
        var same = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.UP_TO_DATE, same.state(), "null fileInfo and an external file");
        server.route("GET " + PROJECT, Reply.json(hangar("1.1", null, "https://example.org/foo.jar", FUTURE)));
        var newer = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.OUTDATED, newer.state());
        assertEquals(Optional.of("1.1"), newer.latest());
    }

    @Test
    void aReleaseWithoutDownloadsOrWithAnotherPlatformIsComparedByName() {
        server.route("GET " + PROJECT, Reply.json("{\"result\":[{\"name\":\"3.0\",\"createdAt\":\"" + FUTURE + "\"}]}"));
        assertEquals(State.OUTDATED, run(plugin("Foo", "1.0")).getFirst().state());
        server.route("GET " + PROJECT, Reply.json("{\"result\":[{\"name\":\"1.0\",\"downloads\":{\"WATERFALL\":{\"fileInfo\":{\"sha256Hash\":\"x\"}}}}]}"));
        assertEquals(State.UP_TO_DATE, run(plugin("Foo", "1.0")).getFirst().state());
    }

    @Test
    void noReleaseForThisPlatformAndGameVersion() {
        server.route("GET " + PROJECT, Reply.json("{\"pagination\":{},\"result\":[]}"));
        assertEquals(State.NO_GAME_VERSION, run(plugin("Foo", "1.0")).getFirst().state());
    }

    @Test
    void anUnknownProjectIsStillUnknown() {
        server.route("GET " + PROJECT, new Reply(404, "{\"httpCode\":404,\"message\":\"Not found\"}", Map.of(), 0));
        var result = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.UNKNOWN, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_UNKNOWN, "Foo"), result.reason());
    }

    @Test
    void otherFailuresAreErrorsWithTheirStatus() {
        for (var status : List.of(410, 500)) {
            server.route("GET " + PROJECT, Reply.status(status));
            assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_HTTP, Integer.toString(status))),
                run(plugin("Foo", "1.0")).getFirst().reason());
        }
        server.route("GET " + PROJECT, Reply.json("{broken"));
        assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_BAD_ANSWER, "Hangar")), run(plugin("Foo", "1.0")).getFirst().reason());
        server.route("GET " + PROJECT, Reply.json("{\"result\":[{\"version\":\"no name\"}]}"));
        assertEquals(State.ERROR, run(plugin("Foo", "1.0")).getFirst().state());
    }

    @Test
    void aRateLimitIsWaitedOutOnceHere_too() {
        server.route("GET " + PROJECT, Reply.status(429).header("X-Ratelimit-Reset", "3"), Reply.json(hangar("1.0", null, null)));
        assertEquals(State.UP_TO_DATE, run(plugin("Foo", "1.0")).getFirst().state());
        assertEquals(List.of(java.time.Duration.ofSeconds(3)), pauses);
    }

    @Test
    void aProjectNameThatCouldChangeThePathIsRefusedWithoutARequest() {
        for (var slug : List.of("../x", "a/b", "", ".", "..", "a b", "a?x=1", "%2e%2e")) {
            config = new ConfigValues.UpdateCheck(Set.of(), Map.of(new PluginId("Foo"), slug));
            var result = run(plugin("Foo", "1.0")).getFirst();
            assertEquals(State.ERROR, result.state(), slug);
        }
        assertEquals(0, server.requests.stream().filter(request -> request.method().equals("GET")).count());
    }

    @Test
    void hangarIsOnlyAskedAboutPluginsModrinthDoesNotKnow() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", null, hash)), Map.of(hash, version("v1", "1.0", null, hash)));
        assertEquals(State.UP_TO_DATE, run(foo).getFirst().state());
        assertEquals(0, server.requestsTo(PROJECT).size());
    }

    @Test
    void aPluginWithoutAProjectIsNotAskedAboutAtHangar() {
        var bar = plugin("Bar", "1.0");
        assertEquals(State.UNKNOWN, run(bar).getFirst().state());
        assertEquals(0, server.requests.stream().filter(request -> request.method().equals("GET")).count());
    }

    @Test
    void whenModrinthFailedHangarCanStillAnswer() {
        server.route("POST /v2/version_files", Reply.status(500));
        server.route("GET " + PROJECT, Reply.json(hangar("1.0", null, null)));
        assertEquals(State.UP_TO_DATE, run(plugin("Foo", "1.0")).getFirst().state());
    }

    @Test
    void whenBothFailTheModrinthErrorStays() {
        server.route("POST /v2/version_files", Reply.status(500));
        server.route("GET " + PROJECT, Reply.status(404));
        assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_HTTP, "500")), run(plugin("Foo", "1.0")).getFirst().reason());
    }

    @Test
    void anExcludedPluginIsNotAskedAboutAtHangarEither() {
        config = new ConfigValues.UpdateCheck(Set.of(new PluginId("Foo")), Map.of(new PluginId("Foo"), "foo-project"));
        assertEquals(State.EXCLUDED, run(plugin("Foo", "1.0")).getFirst().state());
        assertEquals(0, server.requests.size());
    }

    // ---- names that differ are no proof of an update ----

    @Test
    void differentNamesAreOutdatedOnlyWhenHangarPublishedAfterTheJarWasWritten() {
        var foo = plugin("Foo", "1.8.2");
        server.route("GET " + PROJECT, Reply.json(hangar("1.8.3", null, "https://example.org/foo.jar", FUTURE)));
        assertEquals(State.OUTDATED, run(foo).getFirst().state());
        server.route("GET " + PROJECT, Reply.json(hangar("1.8.3", null, "https://example.org/foo.jar", PAST)));
        assertEquals(State.UNKNOWN, run(foo).getFirst().state(), "published before our file: we may run something newer");
    }

    @Test
    void aFreeFormVersionNameOfTheSameNumberIsNotAnUpdate() {
        server.route("GET " + PROJECT, Reply.json(hangar("1.8.2-release", null, null, PAST)));
        assertEquals(State.UNKNOWN, run(plugin("Foo", "1.8.2")).getFirst().state());
    }

    @Test
    void withoutADateDifferentNamesAreUnknownNotOutdated() {
        server.route("GET " + PROJECT, Reply.json(hangar("2.0", null, null)));
        var result = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.UNKNOWN, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_UNKNOWN, "Foo"), result.reason());
    }

    @Test
    void aDifferentHostedFileWithADifferentNameIsOutdatedWhateverTheDate() {
        server.route("GET " + PROJECT, Reply.json(hangar("2.0", "abc", null, PAST)));
        assertEquals(State.OUTDATED, run(plugin("Foo", "1.0")).getFirst().state());
    }

    @Test
    void anUnreadableDateIsNoDate() {
        server.route("GET " + PROJECT, Reply.json(hangar("2.0", null, null, "yesterday")));
        assertEquals(State.UNKNOWN, run(plugin("Foo", "1.0")).getFirst().state());
    }

    @Test
    void anUndecidedHangarAnswerKeepsTheModrinthError() {
        server.route("POST /v2/version_files", Reply.status(500));
        server.route("GET " + PROJECT, Reply.json(hangar("2.0", null, null, PAST)));
        assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_HTTP, "500")), run(plugin("Foo", "1.0")).getFirst().reason());
    }
}
