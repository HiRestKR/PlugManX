package kr.hirest.plugman.core.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import kr.hirest.plugman.core.model.MessageKey;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Asks Hangar for the newest release of one project, named in the config. Only the project name, the platform and
 * the game version leave the server. Blocking, one request per call.
 */
final class HangarClient {
    /**
     * The newest release.
     *
     * @param sha256    of the file Hangar hosts; empty for a file hosted elsewhere
     * @param createdAt when the release was published, if the answer says
     */
    record Version(String name, Optional<String> sha256, Optional<Instant> createdAt) {
    }

    private static final Pattern SLUG = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}");

    private final HttpSession http;
    private final String base;

    HangarClient(HttpSession http, HttpSettings settings) {
        this.http = http;
        base = settings.hangarBase();
    }

    /**
     * @param platform for example {@code PAPER}, the key of the {@code downloads} map
     * @return empty when the project has no release for this platform and game version
     * @throws CheckFailure with status 404 when Hangar does not know the project
     */
    Optional<Version> latest(String slug, String platform, String gameVersion) throws CheckFailure {
        if (!SLUG.matcher(slug).matches()) throw CheckFailure.reason(MessageKey.CHECK_BAD_PROJECT, slug);
        var uri = URI.create(base + "/api/v1/projects/" + slug + "/versions?limit=1&offset=0&channel=Release&platform="
            + encode(platform) + "&platformVersion=" + encode(gameVersion));
        var response = http.get(uri);
        if (response.status() != 200) throw CheckFailure.http(response.status());
        try {
            var root = JsonParser.parseString(response.body()).getAsJsonObject();
            if (!(root.get("result") instanceof JsonArray result)) throw CheckFailure.reason(MessageKey.CHECK_BAD_ANSWER, "Hangar");
            if (result.isEmpty()) return Optional.empty();
            var version = result.get(0).getAsJsonObject();
            var name = ModrinthClient.text(version, "name").orElseThrow(() -> CheckFailure.reason(MessageKey.CHECK_BAD_ANSWER, "Hangar"));
            return Optional.of(new Version(name, sha256(version, platform), created(version)));
        } catch (JsonParseException | IllegalStateException e) {
            throw CheckFailure.reason(MessageKey.CHECK_BAD_ANSWER, "Hangar");
        }
    }

    /**
     * {@code fileInfo} is null for a file that Hangar does not host.
     */
    private static Optional<String> sha256(JsonObject version, String platform) {
        if (version.get("downloads") instanceof JsonObject downloads && downloads.get(platform) instanceof JsonObject download
            && download.get("fileInfo") instanceof JsonObject info)
            return ModrinthClient.text(info, "sha256Hash");
        return Optional.empty();
    }

    private static Optional<Instant> created(JsonObject version) {
        try {
            return ModrinthClient.text(version, "createdAt").map(text -> OffsetDateTime.parse(text).toInstant());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
