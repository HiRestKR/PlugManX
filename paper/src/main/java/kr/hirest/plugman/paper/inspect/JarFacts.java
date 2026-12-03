package kr.hirest.plugman.paper.inspect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Fixed lists of the 26.3 server that the inspector compares jar contents with. They are copies, because reading them
 * from the running server would need the main thread. They come from the decompiled 26.3 server (the root commands of the
 * dispatcher and the lists of RegistryDataLoader); a later server version can add entries.
 */
final class JarFacts {
    /** Root labels of the vanilla command dispatcher. */
    private static final Set<String> VANILLA_LABELS = Set.of("advancement", "attribute", "ban", "ban-ip", "banlist", "bossbar",
        "chase", "clear", "clone", "compute", "damage", "data", "datapack", "debug", "debugconfig", "debugpath", "defaultgamemode",
        "deop", "dialog", "difficulty", "effect", "enchant", "execute", "experience", "fetchprofile", "fill", "fillbiome",
        "forceload", "function", "gamemode", "gamerule", "give", "help", "item", "jfr", "kick", "kill", "list", "locate", "loot",
        "me", "msg", "op", "pardon", "pardon-ip", "particle", "perf", "place", "playsound", "posteffect", "publish", "raid",
        "random", "recipe", "reload", "return", "ride", "rotate", "save-all", "save-off", "save-on", "say", "schedule",
        "scoreboard", "seed", "serverpack", "setblock", "setidletimeout", "setworldspawn", "spawn_armor_trims", "spawnpoint",
        "spectate", "spreadplayers", "stop", "stopsound", "stopwatch", "summon", "swing", "tag", "team", "teammsg", "teleport",
        "tell", "tellraw", "test", "tick", "time", "title", "tm", "tp", "transfer", "trigger", "unpublish", "version", "w",
        "warden_spawn_tracker", "waypoint", "weather", "whitelist", "worldborder", "xp");

    /** Paths of the registries that the server reads only at start ({@code RegistryDataLoader}), below {@code data/<namespace>/}. */
    private static final Set<String> FIXED_REGISTRIES = Set.of("dimension", "dimension_type", "chat_type", "worldgen/biome",
        "worldgen/carver", "worldgen/feature", "worldgen/placed_feature", "worldgen/structure", "worldgen/structure_set",
        "worldgen/processor_list", "worldgen/template_pool", "worldgen/noise_settings", "worldgen/noise",
        "worldgen/density_function", "worldgen/material_rule", "worldgen/material_condition", "worldgen/world_preset",
        "worldgen/flat_level_generator_preset", "worldgen/multi_noise_biome_source_parameter_list",
        "worldgen/block_state_provider", "trim_pattern", "trim_material", "trial_spawner", "wolf_variant", "wolf_sound_variant",
        "pig_variant", "pig_sound_variant", "frog_variant", "cat_variant", "cat_sound_variant", "cow_variant",
        "cow_sound_variant", "sulfur_cube_archetype", "chicken_variant", "chicken_sound_variant", "zombie_nautilus_variant",
        "painting_variant", "damage_type", "banner_pattern", "enchantment", "enchantment_provider", "jukebox_song", "instrument",
        "test_environment", "test_instance", "dialog", "world_clock", "timeline", "villager_trade", "trade_set",
        "decorated_pot_pattern", "block_transformer");

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");
    private static final Pattern PATH = Pattern.compile("[a-z0-9/._-]+");

    private JarFacts() {
    }

    static boolean isVanillaLabel(String label) {
        return VANILLA_LABELS.contains(label.toLowerCase(Locale.ROOT));
    }

    /**
     * One JSON file of a registry that the server reads only at start.
     *
     * @param entry    the jar entry
     * @param registry id of the registry, {@code minecraft:<path>}
     * @param key      id of the entry the server makes of the file, {@code namespace:path}
     */
    record RegistryJson(String entry, String registry, String key) {
        /** Short text for evidence: the key and the registry path. */
        String label() {
            return key + " (" + registry.substring("minecraft:".length()) + ")";
        }
    }

    /**
     * A data pack of the jar: a folder with a {@code pack.mcmeta}, its overlay folders, and the registry JSON in them.
     *
     * @param root folder of the {@code pack.mcmeta}, with a trailing slash; empty for the jar root
     */
    record Pack(String root, List<RegistryJson> json) {
    }

    /**
     * The packs of the jar that hold JSON of fixed registries. A folder is a pack only with its own {@code pack.mcmeta}: the
     * server reads no other. The files of a pack are {@code data/<namespace>/<registry>/<path>.json} below its folder or
     * below the folder of one of its overlays, mapped to the registry and entry ids as the server's
     * {@code FileToIdConverter} does: the registry path is the folder, the entry path is everything after it without
     * {@code .json}, slashes included. Files whose ids the server would not accept are ignored, as it ignores them.
     *
     * @param format the data pack format of the server for overlays that name formats, or -1 when unknown
     */
    static List<Pack> packs(Map<String, String> packMeta, Collection<String> entries, int format) {
        var packs = new ArrayList<Pack>();
        packMeta.forEach((meta, text) -> {
            var root = meta.equals("pack.mcmeta") ? "" : meta.substring(0, meta.length() - "pack.mcmeta".length());
            var roots = new ArrayList<String>();
            roots.add(root);
            for (var directory : overlays(text, format)) roots.add(root + directory + "/");
            var json = new TreeMap<String, RegistryJson>();
            for (var entry : entries) {
                if (!entry.endsWith(".json")) continue;
                for (var folder : roots) {
                    if (!entry.startsWith(folder + "data/")) continue;
                    var found = registryJson(entry, entry.substring(folder.length() + "data/".length()));
                    if (found != null) json.put(entry, found);
                }
            }
            if (!json.isEmpty()) packs.add(new Pack(root, List.copyOf(json.values())));
        });
        return List.copyOf(packs);
    }

    private static RegistryJson registryJson(String entry, String underData) {
        var first = underData.indexOf('/');
        if (first < 0) return null;
        var namespace = underData.substring(0, first);
        var rest = underData.substring(first + 1);
        var slash = rest.indexOf('/');
        if (slash < 0) return null;
        var registry = rest.substring(0, slash);
        var end = slash;
        if (!FIXED_REGISTRIES.contains(registry)) {
            var second = rest.indexOf('/', slash + 1);
            if (second < 0) return null;
            registry = rest.substring(0, second);
            end = second;
            if (!FIXED_REGISTRIES.contains(registry)) return null;
        }
        var name = rest.substring(end + 1, rest.length() - ".json".length());
        if (name.isEmpty() || !NAMESPACE.matcher(namespace).matches() || !PATH.matcher(name).matches()) return null;
        return new RegistryJson(entry, "minecraft:" + registry, namespace + ":" + name);
    }

    /** The overlay folders of a {@code pack.mcmeta} that apply to {@code format}; none when the text has no overlays. */
    private static List<String> overlays(String text, int format) {
        var folders = new ArrayList<String>();
        try {
            if (!(JsonParser.parseString(text) instanceof JsonObject root) || !(root.get("overlays") instanceof JsonObject overlays)
                || !(overlays.get("entries") instanceof JsonArray entries)) {
                return folders;
            }
            for (var element : entries) {
                if (!(element instanceof JsonObject overlay) || !(overlay.get("directory") instanceof JsonPrimitive directory)) continue;
                var name = directory.getAsString().replaceAll("^/+|/+$", "");
                if (!name.isEmpty() && !name.contains("..") && appliesTo(overlay, format)) folders.add(name);
            }
        } catch (RuntimeException e) {
            return List.of();
        }
        return folders;
    }

    /** {@code formats} (a number, a pair, or a range object) or {@code min_format} and {@code max_format}; no format means always. */
    private static boolean appliesTo(JsonObject overlay, int format) {
        if (format < 0) return true;
        // the server takes the range of min_format and max_format when there is one, and formats only for older packs
        var min = overlay.get("min_format");
        var max = overlay.get("max_format");
        if (min != null || max != null) return (min == null || major(min) <= format) && (max == null || major(max) >= format);
        var formats = overlay.get("formats");
        return formats == null || inRange(formats, format);
    }

    private static boolean inRange(JsonElement formats, int format) {
        if (formats instanceof JsonArray pair) return pair.size() == 2 && pair.get(0).getAsInt() <= format && format <= pair.get(1).getAsInt();
        if (formats instanceof JsonObject range) {
            return (!range.has("min_inclusive") || range.get("min_inclusive").getAsInt() <= format)
                && (!range.has("max_inclusive") || range.get("max_inclusive").getAsInt() >= format);
        }
        return formats.getAsInt() == format;
    }

    /** A format is a number or {@code [major, minor]}. */
    private static int major(JsonElement format) {
        return format instanceof JsonArray pair ? pair.get(0).getAsInt() : format.getAsInt();
    }
}
