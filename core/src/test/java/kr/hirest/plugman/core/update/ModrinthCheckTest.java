package kr.hirest.plugman.core.update;

import com.google.gson.JsonParser;
import kr.hirest.plugman.core.PlugManCore;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.update.StubServer.Reply;
import kr.hirest.plugman.core.update.UpdateResult.State;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModrinthCheckTest extends UpdateTestBase {
    private static final String LOADERS = "[\"paper\",\"purpur\",\"folia\",\"spigot\",\"bukkit\"]";

    @Test
    void theUserAgentNamesPlugManXAndItsVersion() {
        assertEquals("HiRestKR/PlugManX/" + PlugManCore.VERSION, HttpSettings.defaults().userAgent());
    }

    @Test
    void aFileOfTheNewestReleaseIsUpToDate() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", "2026-01-01T00:00:00Z", hash)), Map.of(hash, version("v1", "1.0", "2026-01-01T00:00:00Z", hash)));
        var result = run(foo).getFirst();
        assertEquals(State.UP_TO_DATE, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_UP_TO_DATE, "Foo", "1.0"), result.reason());
        assertEquals(java.util.Optional.of("Modrinth"), result.source());
    }

    @Test
    void theRequestBodiesAreExactlyTheDesignedOnes() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", null, hash)), Map.of(hash, version("v1", "1.0", null, hash)));
        run(foo);
        var known = server.requestsTo("/v2/version_files");
        var update = server.requestsTo("/v2/version_files/update");
        assertEquals(1, known.size());
        assertEquals(1, update.size());
        assertEquals("{\"hashes\":[\"" + hash + "\"],\"algorithm\":\"sha512\"}", known.getFirst().body());
        assertEquals("{\"hashes\":[\"" + hash + "\"],\"algorithm\":\"sha512\",\"loaders\":" + LOADERS
            + ",\"game_versions\":[\"26.3\"],\"version_types\":[\"release\"]}", update.getFirst().body());
        for (var request : server.requests) {
            assertEquals("POST", request.method());
            assertEquals("HiRestKR/PlugManX/test", request.header("User-Agent"));
            assertEquals("application/json", request.header("Content-Type"));
        }
    }

    @Test
    void velocityAsksForTheVelocityLoader() {
        var velocity = kr.hirest.plugman.core.testkit.FakePlatform.velocity(root.resolve("v"));
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", null, hash)), Map.of(hash, version("v1", "1.0", null, hash)));
        var check = check(velocity);
        var done = check.check(List.of(foo));
        velocity.tasks().runAsync();
        done.join();
        assertTrue(server.requestsTo("/v2/version_files/update").getFirst().body().contains("\"loaders\":[\"velocity\"]"));
    }

    @Test
    void aNewerReleaseIsOutdated() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", "2026-01-01T00:00:00Z", hash)),
            Map.of(hash, version("v2", "2.0", "2026-02-01T10:15:30.123456Z", "other")));
        var result = run(foo).getFirst();
        assertEquals(State.OUTDATED, result.state());
        assertEquals(java.util.Optional.of("2.0"), result.latest());
        assertEquals(Reason.of(MessageKey.CHECK_OUT_OF_DATE, "Foo", "1.0", "2.0", "Modrinth"), result.reason());
    }

    @Test
    void aReleaseOlderInTimeThanOurPrereleaseIsNotNewer() {
        var foo = plugin("Foo", "2.1-beta");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v3", "2.1-beta", "2026-03-01T00:00:00Z", hash)),
            Map.of(hash, version("v2", "2.0", "2026-02-01T00:00:00Z", "other")));
        assertEquals(State.UP_TO_DATE, run(foo).getFirst().state());
    }

    @Test
    void withoutDatesAnotherVersionIdIsNewer() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", null, hash)), Map.of(hash, version("v2", "1.1", null, "other")));
        assertEquals(State.OUTDATED, run(foo).getFirst().state());
    }

    @Test
    void noReleaseForThisGameVersion() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", null, hash)), Map.of());
        var result = run(foo).getFirst();
        assertEquals(State.NO_GAME_VERSION, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_NO_GAME_VERSION, "Foo"), result.reason());
    }

    @Test
    void aHashModrinthDoesNotKnowIsUnknownAndIsNotAskedAboutAgain() {
        var foo = plugin("Foo", "1.0");
        modrinth(Map.of(), Map.of());
        var result = run(foo).getFirst();
        assertEquals(State.UNKNOWN, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_UNKNOWN, "Foo"), result.reason());
        assertEquals(0, server.requestsTo("/v2/version_files/update").size());
    }

    @Test
    void plugInsWithTheSameFileShareOneHashAndEachGetAnAnswer() {
        var foo = plugin("Foo", "1.0");
        var copy = info("FooCopy", "1.0", foo.jar());
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", null, hash)), Map.of(hash, version("v1", "1.0", null, hash)));
        var results = run(check(), List.of(foo, copy));
        assertEquals(List.of(State.UP_TO_DATE, State.UP_TO_DATE), results.stream().map(UpdateResult::state).toList());
        assertEquals(1, JsonParser.parseString(server.requestsTo("/v2/version_files").getFirst().body()).getAsJsonObject().getAsJsonArray("hashes").size());
    }

    @Test
    void resultsComeInTheOrderOfTheInput() {
        var a = plugin("A", "1");
        var b = plugin("B", "1");
        var c = plugin("C", "1");
        config = new kr.hirest.plugman.core.config.ConfigValues.UpdateCheck(Set.of(new PluginId("B")), Map.of());
        var hashC = sha512(c);
        modrinth(Map.of(hashC, version("c1", "1", null, hashC)), Map.of(hashC, version("c1", "1", null, hashC)));
        assertEquals(List.of(State.UNKNOWN, State.EXCLUDED, State.UP_TO_DATE), run(a, b, c).stream().map(UpdateResult::state).toList());
    }

    @Test
    void anExcludedPluginIsNeitherHashedNorSent() {
        var kept = plugin("Kept", "1.0");
        var excluded = plugin("Secret", "1.0");
        var gone = info("Missing", "1.0", root.resolve("plugins/does-not-exist.jar"));
        config = new kr.hirest.plugman.core.config.ConfigValues.UpdateCheck(Set.of(new PluginId("secret"), new PluginId("MISSING")), Map.of());
        modrinth(Map.of(), Map.of());
        var results = run(kept, excluded, gone);
        assertEquals(List.of(State.UNKNOWN, State.EXCLUDED, State.EXCLUDED), results.stream().map(UpdateResult::state).toList());
        assertEquals(Reason.of(MessageKey.CHECK_EXCLUDED, "Secret"), results.get(1).reason());
        // an unreadable jar would be an ERROR if anything had tried to hash it
        assertEquals(1, server.requests.size());
        var sent = server.requests.getFirst().body();
        assertTrue(sent.contains(sha512(kept)));
        assertFalse(sent.contains(sha512(excluded)));
        for (var request : server.requests) {
            var everything = request.target() + request.body() + request.headers().entrySet();
            for (var name : List.of("Kept", "Secret", "Missing", "Foo")) assertFalse(everything.contains(name), name);
        }
    }

    @Test
    void anUnreadableJarIsAnErrorForThatPluginOnly() {
        var foo = plugin("Foo", "1.0");
        var gone = info("Gone", "1.0", root.resolve("plugins/does-not-exist.jar"));
        var hash = sha512(foo);
        modrinth(Map.of(hash, version("v1", "1.0", null, hash)), Map.of(hash, version("v1", "1.0", null, hash)));
        var results = run(gone, foo);
        assertEquals(State.ERROR, results.getFirst().state());
        assertEquals(State.UP_TO_DATE, results.get(1).state());
        assertEquals(1, JsonParser.parseString(server.requestsTo("/v2/version_files").getFirst().body()).getAsJsonObject().getAsJsonArray("hashes").size());
    }

    @Test
    void filesGoInBatchesOfOneHundredForBothRequests() {
        var plugins = new ArrayList<kr.hirest.plugman.core.model.PluginInfo>();
        var known = new HashMap<String, String>();
        for (var i = 0; i < 250; i++) {
            var plugin = plugin("P" + i, "1");
            plugins.add(plugin);
            if (i < 130) known.put(sha512(plugin), version("v" + i, "1", null, sha512(plugin)));
        }
        modrinth(known, known);
        var results = run(check(), plugins);
        assertEquals(250, results.size());
        assertEquals(130, results.stream().filter(result -> result.state() == State.UP_TO_DATE).count());
        assertEquals(120, results.stream().filter(result -> result.state() == State.UNKNOWN).count());
        var sizes = server.requests.stream().map(request ->
            request.path().substring(request.path().lastIndexOf('/') + 1) + ":" + JsonParser.parseString(request.body()).getAsJsonObject().getAsJsonArray("hashes").size()).toList();
        // known: 100, 100, 50 hashes; update: only the files Modrinth knew (100 and 30 of the first two batches)
        assertEquals(List.of("version_files:100", "update:100", "version_files:100", "update:30", "version_files:50"), sizes);
    }

    @Test
    void aWholeBatchFailsTogetherWithTheStatus() {
        for (var status : List.of(404, 410, 500)) {
            server.requests.clear();
            server.route("POST /v2/version_files", Reply.status(status));
            var foo = plugin("Foo", "1.0");
            var result = run(foo).getFirst();
            assertEquals(State.ERROR, result.state(), String.valueOf(status));
            assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_HTTP, Integer.toString(status))), result.reason());
        }
    }

    @Test
    void whenTheUpdateRequestFailsOnlyTheKnownFilesAreErrors() {
        var foo = plugin("Foo", "1.0");
        var bar = plugin("Bar", "1.0");
        var hash = sha512(foo);
        server.route("POST /v2/version_files", request -> Reply.json("{\"" + hash + "\":" + version("v1", "1.0", null, hash) + "}"));
        server.route("POST /v2/version_files/update", Reply.status(500));
        assertEquals(List.of(State.ERROR, State.UNKNOWN), run(foo, bar).stream().map(UpdateResult::state).toList());
    }

    @Test
    void anAnswerThatIsNotAModrinthAnswerIsAnError() {
        for (var body : List.of("{not json", "[]", "\"text\"", "", "null")) {
            server.route("POST /v2/version_files", Reply.json(body));
            var result = run(plugin("Foo", "1.0")).getFirst();
            assertEquals(State.ERROR, result.state(), body);
            assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_BAD_ANSWER, "Modrinth")), result.reason(), body);
        }
    }

    @Test
    void aVersionWithoutFilesOrDateStillWorks() {
        var foo = plugin("Foo", "1.0");
        var hash = sha512(foo);
        server.route("POST /v2/version_files", Reply.json("{\"" + hash + "\":{\"id\":\"v1\"},\"other\":null,\"x\":3}"));
        server.route("POST /v2/version_files/update", Reply.json("{\"" + hash + "\":{\"id\":\"v1\",\"name\":\"Release\"}}"));
        assertEquals(State.UP_TO_DATE, run(foo).getFirst().state());
    }

    @Test
    void aTimeoutIsAnErrorWithTheTimeoutText() {
        timeout = java.time.Duration.ofMillis(300);
        server.route("POST /v2/version_files", Reply.json("{}").after(1500));
        var result = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.ERROR, result.state());
        assertEquals(Reason.of(MessageKey.CHECK_ERROR, "Foo", Reason.of(MessageKey.CHECK_TIMEOUT)), result.reason());
    }

    @Test
    void aRefusedConnectionIsAnError() {
        server.close();
        var result = run(plugin("Foo", "1.0")).getFirst();
        assertEquals(State.ERROR, result.state());
        assertTrue(result.reason().args().get(1) instanceof String);
        server = new StubServer();
    }
}
