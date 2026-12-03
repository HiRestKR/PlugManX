package kr.hirest.plugman.core.op;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kr.hirest.plugman.core.util.Files2;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code plugins.move} in the data folder: written before the first file of an install is moved and deleted when the
 * update is released or taken back completely, so that a crash in between leaves what {@link UpdateRecovery} needs.
 */
final class UpdateMarker {
    /**
     * @param origin the jar that the update displaces, or null
     * @param sha    the stored copy of that jar, or null
     */
    record Entry(String id, String from, String to, String origin, String sha) {
    }

    private final Path file;
    private final List<Entry> entries = new ArrayList<>();

    UpdateMarker(Path data) {
        file = data.resolve("plugins.move");
    }

    /**
     * Records the move that is about to happen; the whole marker is written again in one atomic move.
     */
    synchronized void add(Entry entry) throws IOException {
        entries.add(entry);
        var all = new JsonArray();
        for (var e : entries) {
            var o = new JsonObject();
            o.addProperty("id", e.id());
            o.addProperty("from", e.from());
            o.addProperty("to", e.to());
            if (e.origin() != null) o.addProperty("origin", e.origin());
            if (e.sha() != null) o.addProperty("sha", e.sha());
            all.add(o);
        }
        Files2.write(file, all.toString());
    }

    /**
     * Forgets the entries and deletes the file; a file that stays is found at the next start.
     */
    synchronized void clear() {
        entries.clear();
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // the next start finds nothing to do and deletes it
        }
    }

    /**
     * The entries of a marker that an earlier run left; empty when there is none.
     */
    static List<Entry> read(Path data) throws IOException {
        var file = data.resolve("plugins.move");
        if (Files.notExists(file)) return List.of();
        var found = new ArrayList<Entry>();
        for (var element : JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonArray()) {
            var o = element.getAsJsonObject();
            found.add(new Entry(o.get("id").getAsString(), o.get("from").getAsString(), o.get("to").getAsString(),
                o.has("origin") ? o.get("origin").getAsString() : null, o.has("sha") ? o.get("sha").getAsString() : null));
        }
        return found;
    }

    static void delete(Path data) throws IOException {
        Files.deleteIfExists(data.resolve("plugins.move"));
    }
}
