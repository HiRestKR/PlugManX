package kr.hirest.plugman.velocity.platform;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.velocitypowered.api.plugin.PluginDescription;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.platform.JarDescriptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.zip.ZipFile;

/**
 * Reads {@code velocity-plugin.json} of a jar and the class file version of its main class, the way the proxy does at
 * start but without loading a class. Any thread.
 */
final class PluginJson {
    static final String FILE = "velocity-plugin.json";
    private static final int MAGIC = 0xCAFEBABE;

    private PluginJson() {
    }

    /**
     * @throws IOException the jar cannot be read, has no descriptor, or the descriptor is not valid; the message says which
     */
    static JarDescriptor read(Path jar) throws IOException {
        try (var zip = new ZipFile(jar.toFile())) {
            var entry = zip.getEntry(FILE);
            if (entry == null) throw new IOException(jar.getFileName() + " has no " + FILE + ", it is not a Velocity plugin");
            JsonObject json;
            try (var in = zip.getInputStream(entry)) {
                json = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (JsonParseException | IllegalStateException e) {
                throw new IOException(FILE + " of " + jar.getFileName() + " cannot be read: " + e.getMessage(), e);
            }
            var id = text(json, "id", true);
            if (!PluginDescription.ID_PATTERN.matcher(id).matches()) {
                throw new IOException(FILE + ": id '" + id + "' does not match " + PluginDescription.ID_PATTERN.pattern());
            }
            var main = text(json, "main", true);
            var version = text(json, "version", false);
            var required = new LinkedHashSet<PluginId>();
            var optional = new LinkedHashSet<PluginId>();
            dependencies(json, required, optional);
            var provides = new LinkedHashSet<String>();
            for (var provided : strings(json, "provides")) provides.add(provided);
            return new JarDescriptor(new PluginId(id), version.isBlank() ? PluginInfos.UNKNOWN_VERSION : version, PluginKind.VELOCITY,
                required, optional, Set.of(), provides, main, classVersion(zip, main));
        }
    }

    private static void dependencies(JsonObject json, Set<PluginId> required, Set<PluginId> optional) throws IOException {
        var element = json.get("dependencies");
        if (element == null || element.isJsonNull()) return;
        if (!element.isJsonArray()) throw new IOException(FILE + ": dependencies is not a list");
        for (var item : element.getAsJsonArray()) {
            if (!item.isJsonObject()) throw new IOException(FILE + ": a dependency is not an object");
            var dependency = item.getAsJsonObject();
            var name = text(dependency, "id", true);
            var isOptional = dependency.has("optional") && dependency.get("optional").isJsonPrimitive()
                && dependency.get("optional").getAsBoolean();
            (isOptional ? optional : required).add(new PluginId(name));
        }
    }

    private static Iterable<String> strings(JsonObject json, String key) throws IOException {
        var element = json.get(key);
        var list = new LinkedHashSet<String>();
        if (element == null || element.isJsonNull()) return list;
        if (!element.isJsonArray()) throw new IOException(FILE + ": " + key + " is not a list");
        JsonArray array = element.getAsJsonArray();
        for (JsonElement item : array) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) throw new IOException(FILE + ": " + key + " holds a non-text value");
            list.add(item.getAsString());
        }
        return list;
    }

    private static String text(JsonObject json, String key, boolean required) throws IOException {
        var element = json.get(key);
        if (element == null || element.isJsonNull()) {
            if (required) throw new IOException(FILE + ": " + key + " is missing");
            return "";
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) throw new IOException(FILE + ": " + key + " is not text");
        var value = element.getAsString();
        if (required && value.isBlank()) throw new IOException(FILE + ": " + key + " is empty");
        return value;
    }

    private static int classVersion(ZipFile zip, String main) throws IOException {
        var entry = zip.getEntry(main.replace('.', '/') + ".class");
        if (entry == null) throw new IOException("the main class " + main + " is not in the jar");
        try (var in = zip.getInputStream(entry)) {
            var head = in.readNBytes(8);
            if (head.length < 8 || ((head[0] & 0xFF) << 24 | (head[1] & 0xFF) << 16 | (head[2] & 0xFF) << 8 | (head[3] & 0xFF)) != MAGIC) {
                throw new IOException("the main class " + main + " is not a class file");
            }
            return (head[6] & 0xFF) << 8 | (head[7] & 0xFF);
        }
    }
}
