package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns the config of PlugManX 3 into the current one: the bundled text with its comments, filled with the old values.
 */
final class ConfigMigration {
    static final int VERSION = 100;

    private static final Set<String> AUTO_KEYS = Set.of("auto-load", "auto-unload", "auto-reload");
    private static final Set<String> OTHER_DROPPED_KEYS =
        Set.of("velocityDevMode", "velocityCrashDumps", "velocityDevTestFunctions", "version");
    private static final String ALWAYS_PROTECTED = "packetevents";
    private static final Pattern KEY_LINE = Pattern.compile("( *)([A-Za-z][\\w-]*):(.*)");

    /**
     * @param values what the text says
     * @param log    lines to print once the text is written
     */
    record Result(String text, Map<Object, Object> values, List<Reason> log) {
    }

    private ConfigMigration() {
    }

    static int version(Map<?, ?> values) {
        try {
            return Integer.parseInt(String.valueOf(values.get("version")).strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * @throws RuntimeException the old values cannot be carried over; nothing may be written then
     */
    static Result migrate(Map<?, ?> old, String template) {
        var log = new ArrayList<Reason>();
        var defaults = parse(template);
        var kept = new LinkedHashMap<Object, Object>(old);
        kept.entrySet().removeIf(entry -> entry.getValue() == null && defaults.containsKey(entry.getKey()));
        if (kept.keySet().removeIf(key -> key instanceof String name && AUTO_KEYS.contains(name)))
            log.add(new Reason(MessageKey.MIGRATE_AUTO_REMOVED, List.of()));
        kept.keySet().removeIf(key -> key instanceof String name && OTHER_DROPPED_KEYS.contains(name));
        protect(kept, log);
        keepMode(kept, log);
        dropWrongSections(kept, defaults, log);

        var text = fill(template, kept, defaults);
        var unknown = new LinkedHashMap<Object, Object>(kept);
        unknown.keySet().removeAll(defaults.keySet());
        if (!unknown.isEmpty()) text += "\n# 이전 파일에서 가져온 값\n" + YamlText.block(unknown);

        var expected = merge(defaults, kept);
        var written = parse(text);
        if (!YamlText.same(written, expected)) throw new IllegalStateException("config.yml would not keep every value");
        return new Result(text, written, List.copyOf(log));
    }

    /**
     * The old values as far as they matter when they cannot be carried over: what is protected stays protected.
     */
    static Map<Object, Object> protectedCopy(Map<?, ?> old) {
        var kept = new LinkedHashMap<Object, Object>(old);
        protect(kept, new ArrayList<>());
        return kept;
    }

    private static Map<Object, Object> parse(String text) {
        try {
            return YamlText.parse(text);
        } catch (YamlText.Broken e) {
            throw new IllegalStateException(e);
        }
    }

    private static void protect(Map<Object, Object> kept, List<Reason> log) {
        if (!kept.containsKey("ignored-plugins")) return;
        var names = ConfigValues.names(kept.get("ignored-plugins"),
            bad -> log.add(ConfigValues.badEntry("ignored-plugins", bad)));
        if (names.isEmpty()) {
            // the bundled list protects more than a value that cannot be read
            var wrong = kept.remove("ignored-plugins");
            log.add(new Reason(MessageKey.MIGRATE_VALUE_DROPPED, List.of("ignored-plugins", String.valueOf(wrong))));
            return;
        }
        var list = new ArrayList<>(names.get());
        if (list.stream().noneMatch(ALWAYS_PROTECTED::equalsIgnoreCase)) {
            list.add(ALWAYS_PROTECTED);
            log.add(new Reason(MessageKey.MIGRATE_PROTECTED_ADDED, List.of(ALWAYS_PROTECTED)));
        }
        kept.put("ignored-plugins", list);
    }

    private static void keepMode(Map<Object, Object> kept, List<Reason> log) {
        if (!kept.containsKey("reloadDependentsMode")) return;
        var value = kept.get("reloadDependentsMode");
        var mode = ConfigValues.mode(value);
        if (mode.isEmpty()) log.add(new Reason(MessageKey.MIGRATE_MODE_INVALID, List.of(String.valueOf(value))));
        else if (mode.get() != DependentsMode.LINKED) log.add(new Reason(MessageKey.MIGRATE_MODE_KEPT, List.of(mode.get().name())));
        kept.put("reloadDependentsMode", mode.orElse(DependentsMode.LINKED).name());
    }

    private static void dropWrongSections(Map<Object, Object> kept, Map<?, ?> defaults, List<Reason> log) {
        defaults.forEach((key, value) -> {
            if (!(value instanceof Map) || !kept.containsKey(key) || kept.get(key) instanceof Map) return;
            log.add(new Reason(MessageKey.MIGRATE_VALUE_DROPPED, List.of(String.valueOf(key), String.valueOf(kept.remove(key)))));
        });
    }

    private static Map<Object, Object> merge(Map<?, ?> defaults, Map<?, ?> kept) {
        var merged = new LinkedHashMap<Object, Object>(defaults);
        kept.forEach((key, value) -> {
            if (value == null && defaults.containsKey(key)) return;
            var section = defaults.get(key);
            var both = value instanceof Map && section instanceof Map<?, ?> known && !known.isEmpty();
            merged.put(key, both ? merge((Map<?, ?>) section, (Map<?, ?>) value) : value);
        });
        return merged;
    }

    private static String fill(String template, Map<?, ?> kept, Map<?, ?> defaults) {
        var out = new StringBuilder();
        Map<?, ?> section = Map.of();
        for (var line : template.lines().toList()) {
            var matcher = KEY_LINE.matcher(line);
            if (!matcher.matches()) {
                out.append(line).append('\n');
                continue;
            }
            var indent = matcher.group(1);
            var key = matcher.group(2);
            var top = indent.isEmpty();
            var values = top ? kept : section;
            if (top && matcher.group(3).isBlank()) {
                section = kept.get(key) instanceof Map<?, ?> map ? map : Map.of();
                out.append(line).append('\n');
                var known = (Map<?, ?>) defaults.get(key);
                section.forEach((name, value) -> {
                    if (!known.containsKey(name))
                        out.append("  ").append(YamlText.inline(name)).append(": ").append(YamlText.inline(value)).append('\n');
                });
            } else if (values.get(key) != null) {
                out.append(indent).append(key).append(": ").append(YamlText.inline(values.get(key))).append('\n');
            } else {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }
}
