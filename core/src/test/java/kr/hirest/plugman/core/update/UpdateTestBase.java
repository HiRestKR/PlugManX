package kr.hirest.plugman.core.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.util.Hashes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A fake server, real jar files, and an {@link UpdateCheck} that talks to the fake server. Waits after a 429 are
 * recorded in {@link #pauses}, not waited.
 */
abstract class UpdateTestBase {
    @TempDir
    Path root;
    FakePlatform platform;
    StubServer server;
    final List<Duration> pauses = new ArrayList<>();
    final List<HttpClient> clients = new ArrayList<>();
    final List<Reason> progress = new ArrayList<>();
    ConfigValues.UpdateCheck config = new ConfigValues.UpdateCheck(Set.of(), Map.of());
    Duration timeout = Duration.ofSeconds(120);

    @BeforeEach
    void startServer() {
        platform = FakePlatform.server(root);
        server = new StubServer();
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    HttpSettings settings() {
        return new HttpSettings(server.uri(), server.uri(), timeout, "HiRestKR/PlugManX/test");
    }

    UpdateCheck check(FakePlatform on) {
        var settings = settings();
        return new UpdateCheck(on, () -> config, settings, () -> {
            var client = settings.newClient();
            clients.add(client);
            return client;
        }, pauses::add);
    }

    UpdateCheck check() {
        return check(platform);
    }

    List<UpdateResult> run(UpdateCheck check, List<PluginInfo> plugins) {
        var done = check.check(plugins, progress::add);
        platform.tasks().runAsync();
        return done.join();
    }

    List<UpdateResult> run(PluginInfo... plugins) {
        return run(check(), List.of(plugins));
    }

    /**
     * A plugin with a jar of its own on disk.
     */
    PluginInfo plugin(String name, String version) {
        try {
            var jar = Files.writeString(root.resolve("plugins").resolve(name.replaceAll("\\W", "_") + ".jar"), "bytes of " + name + " " + version);
            return info(name, version, jar);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static PluginInfo info(String name, String version, Path jar) {
        return new PluginInfo(new PluginId(name), version, PluginKind.PAPER, PluginState.ENABLED, false, List.of(), "", jar,
            Set.of(), Set.of(), Set.of(), Set.of(), List.of());
    }

    static String sha512(PluginInfo plugin) {
        try {
            return Hashes.sha512(plugin.jar());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String sha256(PluginInfo plugin) {
        try {
            return Hashes.sha256(plugin.jar());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- Modrinth ----

    static String version(String id, String number, String published, String... hashes) {
        var version = new JsonObject();
        version.addProperty("id", id);
        version.addProperty("project_id", "project-" + id);
        version.addProperty("version_number", number);
        if (published != null) version.addProperty("date_published", published);
        var files = new JsonArray();
        for (var hash : hashes) {
            var file = new JsonObject();
            var all = new JsonObject();
            all.addProperty("sha512", hash);
            all.addProperty("sha1", "ignored");
            file.add("hashes", all);
            file.addProperty("filename", "x.jar");
            files.add(file);
        }
        version.add("files", files);
        return version.toString();
    }

    /**
     * Answers both Modrinth endpoints from two maps of hash to version; hashes that are not in the map are left out,
     * as the real service does.
     */
    void modrinth(Map<String, String> known, Map<String, String> latest) {
        server.route("POST /v2/version_files", request -> StubServer.Reply.json(pick(request, known)));
        server.route("POST /v2/version_files/update", request -> StubServer.Reply.json(pick(request, latest)));
    }

    private static String pick(StubServer.Request request, Map<String, String> versions) {
        var out = new JsonObject();
        for (var hash : JsonParser.parseString(request.body()).getAsJsonObject().getAsJsonArray("hashes")) {
            if (versions.containsKey(hash.getAsString())) out.add(hash.getAsString(), JsonParser.parseString(versions.get(hash.getAsString())));
        }
        return out.toString();
    }

    // ---- Hangar ----

    static String hangar(String name, String sha256, String externalUrl, String createdAt) {
        var root = JsonParser.parseString(hangar(name, sha256, externalUrl)).getAsJsonObject();
        if (createdAt != null) root.getAsJsonArray("result").get(0).getAsJsonObject().addProperty("createdAt", createdAt);
        return root.toString();
    }

    static String hangar(String name, String sha256, String externalUrl) {
        var download = new JsonObject();
        if (sha256 == null) download.add("fileInfo", com.google.gson.JsonNull.INSTANCE);
        else {
            var info = new JsonObject();
            info.addProperty("name", "x.jar");
            info.addProperty("sha256Hash", sha256);
            download.add("fileInfo", info);
        }
        if (externalUrl == null) download.add("externalUrl", com.google.gson.JsonNull.INSTANCE);
        else download.addProperty("externalUrl", externalUrl);
        var downloads = new JsonObject();
        downloads.add("PAPER", download);
        var version = new JsonObject();
        version.addProperty("name", name);
        version.add("downloads", downloads);
        var result = new JsonArray();
        result.add(version);
        var root = new JsonObject();
        root.add("pagination", new JsonObject());
        root.add("result", result);
        return root.toString();
    }
}
