package kr.hirest.plugman.core.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import kr.hirest.plugman.core.model.MessageKey;

import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Asks Modrinth about files by their SHA-512. Only hashes, the loaders, the game version and the word {@code release}
 * leave the server; never a plugin name. Blocking, one request per call.
 */
final class ModrinthClient {
    /**
     * A version of a project.
     *
     * @param label     the version number, else the name, else the id
     * @param published when it was published, if the answer says
     * @param hashes    SHA-512 of its files, lower case
     */
    record Version(String id, String label, Optional<Instant> published, Set<String> hashes) {
    }

    private final HttpSession http;
    private final URI versionFiles;
    private final URI update;

    ModrinthClient(HttpSession http, HttpSettings settings) {
        this.http = http;
        versionFiles = URI.create(settings.modrinthBase() + "/v2/version_files");
        update = URI.create(settings.modrinthBase() + "/v2/version_files/update");
    }

    /**
     * The version each file belongs to; a hash Modrinth does not know is missing from the map.
     */
    Map<String, Version> known(List<String> hashes) throws CheckFailure {
        var body = new JsonObject();
        body.add("hashes", strings(hashes));
        body.addProperty("algorithm", "sha512");
        return versions(http.post(versionFiles, body.toString()));
    }

    /**
     * The newest release for this server per file; a hash with no release for these loaders and this game version is
     * missing from the map.
     */
    Map<String, Version> latest(List<String> hashes, List<String> loaders, String gameVersion) throws CheckFailure {
        var body = new JsonObject();
        body.add("hashes", strings(hashes));
        body.addProperty("algorithm", "sha512");
        body.add("loaders", strings(loaders));
        body.add("game_versions", strings(List.of(gameVersion)));
        body.add("version_types", strings(List.of("release")));
        return versions(http.post(update, body.toString()));
    }

    private static JsonArray strings(List<String> values) {
        var array = new JsonArray();
        values.forEach(array::add);
        return array;
    }

    private static Map<String, Version> versions(HttpSession.Response response) throws CheckFailure {
        if (response.status() != 200) throw CheckFailure.http(response.status());
        JsonObject root;
        try {
            root = JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw CheckFailure.reason(MessageKey.CHECK_BAD_ANSWER, "Modrinth");
        }
        var versions = new LinkedHashMap<String, Version>();
        for (var entry : root.entrySet()) {
            if (entry.getValue().isJsonObject()) versions.put(entry.getKey().toLowerCase(Locale.ROOT), version(entry.getValue().getAsJsonObject()));
        }
        return versions;
    }

    private static Version version(JsonObject object) {
        var id = text(object, "id").orElse("");
        var label = text(object, "version_number").or(() -> text(object, "name")).orElse(id);
        var published = text(object, "date_published").flatMap(ModrinthClient::instant);
        var hashes = new LinkedHashSet<String>();
        if (object.get("files") instanceof JsonArray files) {
            for (var file : files) {
                if (file.isJsonObject() && file.getAsJsonObject().get("hashes") instanceof JsonObject all)
                    text(all, "sha512").ifPresent(hash -> hashes.add(hash.toLowerCase(Locale.ROOT)));
            }
        }
        return new Version(id, label, published, hashes);
    }

    static Optional<String> text(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
            ? Optional.of(element.getAsString()) : Optional.empty();
    }

    private static Optional<Instant> instant(String text) {
        try {
            return Optional.of(Instant.parse(text));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
