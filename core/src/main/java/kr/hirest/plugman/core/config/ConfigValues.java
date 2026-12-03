package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.util.Copies;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The values of config.yml. A value that is missing or wrong has its default.
 */
public record ConfigValues(Set<PluginId> ignoredPlugins, DependentsMode dependentsMode, boolean notifyBrokenCommands,
                           boolean showWarning, boolean debug, JarStore jarStore, Reports reports,
                           UpdateCheck updateCheck) {
    public record JarStore(int maxTotalMb, int maxFileMb, int keepPrevious) {
    }

    public record Reports(int keepCount, int keepDays) {
    }

    /**
     * @param hangar plugin to Hangar project
     */
    public record UpdateCheck(Set<PluginId> exclude, Map<PluginId, String> hangar) {
        public UpdateCheck {
            exclude = Copies.set(exclude, "exclude");
            hangar = Copies.map(hangar, "hangar");
        }
    }

    public ConfigValues {
        ignoredPlugins = Copies.set(ignoredPlugins, "ignoredPlugins");
        Objects.requireNonNull(dependentsMode, "dependentsMode");
        Objects.requireNonNull(jarStore, "jarStore");
        Objects.requireNonNull(reports, "reports");
        Objects.requireNonNull(updateCheck, "updateCheck");
    }

    /**
     * @param defaults the bundled config, which has every key
     * @param log      gets a line for every wrong value
     */
    static ConfigValues read(Map<?, ?> values, Map<?, ?> defaults, ConfigFlavor flavor, Consumer<Reason> log) {
        var reader = new Reader(values, defaults, log);
        reader.checkSections();
        return new ConfigValues(reader.plugins("ignored-plugins"), reader.mode(), reader.bool("notify-on-broken-command-removal"),
            reader.bool(flavor.warningKey()), reader.bool(flavor.debugKey()),
            new JarStore(reader.number("jarStore.maxTotalMb"), reader.number("jarStore.maxFileMb"), reader.number("jarStore.keepPrevious")),
            new Reports(reader.number("reports.keepCount"), reader.number("reports.keepDays")),
            new UpdateCheck(reader.plugins("updateCheck.exclude"), reader.projects()));
    }

    static Optional<DependentsMode> mode(Object value) {
        // unquoted OFF is the boolean false in YAML
        var name = Boolean.FALSE.equals(value) ? "OFF" : String.valueOf(value).strip();
        return Arrays.stream(DependentsMode.values()).filter(mode -> mode.name().equalsIgnoreCase(name)).findFirst();
    }

    /**
     * Names from a list, or from text with commas. A name that became the key of a map, as in {@code - Name: text}, is
     * kept. Empty when it is neither, or a list without a single name in it.
     *
     * @param bad gets every entry that is not a plain name
     */
    static Optional<List<String>> names(Object value, Consumer<Object> bad) {
        Collection<?> parts = switch (value) {
            case String text -> Arrays.asList(text.split(","));
            case Collection<?> list -> list;
            case null, default -> null;
        };
        if (parts == null) return Optional.empty();
        var names = new ArrayList<String>();
        var wrong = new ArrayList<>();
        for (Object part : parts) {
            var plain = !(part instanceof Map || part instanceof Collection || part instanceof byte[]);
            if (!plain) wrong.add(part);
            var name = part instanceof Map<?, ?> map && map.size() == 1 ? map.keySet().iterator().next() : plain ? part : null;
            if (name != null && !name.toString().isBlank()) names.add(name.toString().strip());
        }
        if (names.isEmpty() && !wrong.isEmpty()) return Optional.empty();
        wrong.forEach(bad);
        return Optional.of(names);
    }

    static Reason badEntry(String path, Object entry) {
        return new Reason(MessageKey.CONFIG_INVALID_ENTRY, List.of(path, String.valueOf(entry)));
    }

    private record Reader(Map<?, ?> values, Map<?, ?> defaults, Consumer<Reason> log) {
        void checkSections() {
            defaults.forEach((key, section) -> {
                var value = values.get(key);
                if (section instanceof Map && value != null && !(value instanceof Map))
                    log.accept(new Reason(MessageKey.CONFIG_INVALID_VALUE, List.of(String.valueOf(key), String.valueOf(value), String.valueOf(section))));
            });
        }

        private Object find(Map<?, ?> root, String path) {
            Object at = root;
            for (var part : path.split("\\.")) {
                if (!(at instanceof Map<?, ?> map)) return null;
                at = map.get(part);
            }
            return at;
        }

        private <T> T read(String path, Function<Object, Optional<T>> parse) {
            var used = find(defaults, path);
            var standard = parse.apply(used).orElseThrow(() -> new IllegalStateException("bundled config.yml: " + path));
            var value = find(values, path);
            if (value == null) return standard;
            return parse.apply(value).orElseGet(() -> {
                log.accept(new Reason(MessageKey.CONFIG_INVALID_VALUE, List.of(path, String.valueOf(value), String.valueOf(used))));
                return standard;
            });
        }

        boolean bool(String path) {
            return read(path, value -> switch (String.valueOf(value).strip().toLowerCase(Locale.ROOT)) {
                case "true" -> Optional.of(true);
                case "false" -> Optional.of(false);
                default -> Optional.empty();
            });
        }

        int number(String path) {
            return read(path, value -> {
                try {
                    var number = Integer.parseInt(String.valueOf(value).strip());
                    return number < 0 ? Optional.empty() : Optional.of(number);
                } catch (NumberFormatException e) {
                    return Optional.empty();
                }
            });
        }

        Set<PluginId> plugins(String path) {
            return read(path, value -> names(value, bad -> log.accept(badEntry(path, bad))).map(names -> {
                var ids = new LinkedHashSet<PluginId>();
                names.forEach(name -> ids.add(new PluginId(name)));
                return ids;
            }));
        }

        DependentsMode mode() {
            return read("reloadDependentsMode", ConfigValues::mode);
        }

        Map<PluginId, String> projects() {
            return read("updateCheck.hangar", value -> {
                if (!(value instanceof Map<?, ?> map)) return Optional.empty();
                var projects = new LinkedHashMap<PluginId, String>();
                for (var entry : map.entrySet()) {
                    var plugin = String.valueOf(entry.getKey()).strip();
                    if (plugin.isEmpty() || entry.getValue() == null || entry.getValue() instanceof Map) return Optional.empty();
                    projects.put(new PluginId(plugin), entry.getValue().toString().strip());
                }
                return Optional.of(projects);
            });
        }
    }
}
