package kr.hirest.plugman.core.store;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kr.hirest.plugman.core.store.StoreIndex.Entry;
import kr.hirest.plugman.core.store.StoreIndex.Meta;
import kr.hirest.plugman.core.store.StoreIndex.Snapshot;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;

/**
 * The text form of {@code jars/index.json}. Pure; a text that is not an index of this format is refused with a
 * RuntimeException.
 */
final class IndexJson {
    static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final int FORMAT = 1;

    private IndexJson() {
    }

    static Snapshot parse(String text) {
        var root = JsonParser.parseString(text).getAsJsonObject();
        if (root.get("format").getAsInt() != FORMAT) throw new IllegalArgumentException("format");
        var jars = new LinkedHashMap<String, Meta>();
        for (var e : root.getAsJsonObject("jars").entrySet()) {
            var o = e.getValue().getAsJsonObject();
            jars.put(sha(e.getKey()), new Meta(o.get("version").getAsString(), o.get("size").getAsLong(), Instant.parse(o.get("capturedAt").getAsString())));
        }
        var plugins = new LinkedHashMap<String, Entry>();
        for (var e : root.getAsJsonObject("plugins").entrySet()) {
            var o = e.getValue().getAsJsonObject();
            var history = new ArrayList<String>();
            for (var element : o.getAsJsonArray("history")) history.add(sha(element.getAsString()));
            plugins.put(e.getKey(), new Entry(o.get("name").getAsString(), optionalSha(o, "running"), optional(o, "origin"),
                optional(o, "stamp"), history));
        }
        return new Snapshot(plugins, jars);
    }

    private static String sha(String text) {
        if (!SHA.matcher(text).matches()) throw new IllegalArgumentException("sha " + text);
        return text;
    }

    private static String optional(JsonObject o, String key) {
        JsonElement element = o.get(key);
        return element == null || element.isJsonNull() ? null : element.getAsString();
    }

    private static String optionalSha(JsonObject o, String key) {
        var text = optional(o, key);
        return text == null ? null : sha(text);
    }

    static String json(Snapshot snapshot) {
        var root = new JsonObject();
        root.addProperty("format", FORMAT);
        var jars = new JsonObject();
        snapshot.jars().forEach((sha, meta) -> {
            var o = new JsonObject();
            o.addProperty("version", meta.version());
            o.addProperty("size", meta.size());
            o.addProperty("capturedAt", meta.capturedAt().toString());
            jars.add(sha, o);
        });
        root.add("jars", jars);
        var plugins = new JsonObject();
        snapshot.plugins().forEach((key, entry) -> {
            var o = new JsonObject();
            o.addProperty("name", entry.name());
            if (entry.running() != null) o.addProperty("running", entry.running());
            if (entry.origin() != null) o.addProperty("origin", entry.origin());
            if (entry.stamp() != null) o.addProperty("stamp", entry.stamp());
            var history = new JsonArray();
            entry.history().forEach(history::add);
            o.add("history", history);
            plugins.add(key, o);
        });
        root.add("plugins", plugins);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }
}
