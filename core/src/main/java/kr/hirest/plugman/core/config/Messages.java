package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.util.Files2;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Texts of messages.yml. A text that the file lacks comes from the jar.
 *
 * <p>Reading texts: any thread. {@link #start} and {@link #reload} do file work and belong off the main thread, except
 * for the start of the plugin.
 */
public final class Messages {
    private static final String FILE = "messages.yml";
    private static final String MARKER = "messages-version";
    private static final Pattern MARKER_LINE = Pattern.compile("(?m)^([\"']?)" + MARKER + "\\1[ \\t]*:");
    private static final Pattern ARGUMENT = Pattern.compile("\\{(\\d+)}");
    /**
     * Control characters (also the C1 ones, with U+0085) and the Unicode line and paragraph separators.
     */
    private static final Pattern LINE_BREAKS = Pattern.compile("[\\p{Cc}\\x{2028}\\x{2029}]");
    /** Indent, key as written, and what follows the colon (null when nothing). */
    private static final Pattern KEY_LINE = Pattern.compile("^( *)('(?:[^']|'')*'|\"(?:[^\"\\\\]|\\\\.)*\"|[^\\s:#'\"-][^:]*?)\\s*:(?:\\s+(.*))?$");
    private static final String PREVIOUS = "messages-previous.yml";
    private static final int DEEPEST = 4;
    private static final LegacyComponentSerializer COLOURS = LegacyComponentSerializer.legacyAmpersand();

    private final Path folder;
    private final InstantSource clock;
    private final Consumer<Reason> log;
    private final String bundledText;
    private final Map<String, String> bundled;
    private final int bundledVersion;
    /** Earlier shipped defaults by path. */
    private final Map<String, List<String>> previous;
    private volatile Map<String, String> texts;

    /**
     * @param log prints a line to the console
     */
    public Messages(Path dataDirectory, InstantSource clock, Consumer<Reason> log) {
        folder = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.log = Objects.requireNonNull(log, "log");
        try (var in = Messages.class.getResourceAsStream("/" + FILE)) {
            if (in == null) throw new IllegalStateException(FILE + " is missing from the PlugManX jar");
            bundledText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            var root = YamlText.parse(bundledText);
            bundled = flatten(root);
            bundledVersion = version(root.get(MARKER));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (YamlText.Broken e) {
            throw new IllegalStateException(FILE + " in the PlugManX jar", e);
        }
        try (var in = Messages.class.getResourceAsStream(PREVIOUS)) {
            if (in == null) throw new IllegalStateException(PREVIOUS + " is missing from the PlugManX jar");
            var all = new HashMap<String, List<String>>();
            YamlText.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).forEach((path, old) -> {
                if (old instanceof List<?> list) all.put(String.valueOf(path), list.stream().filter(String.class::isInstance).map(String.class::cast).toList());
            });
            previous = Map.copyOf(all);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (YamlText.Broken e) {
            throw new IllegalStateException(PREVIOUS + " in the PlugManX jar", e);
        }
        texts = bundled;
    }

    // ---- file ----

    /**
     * Replaces the files of PlugManX 3, then reads the file. Never throws: the bundled texts are used when it fails.
     */
    public synchronized void start() {
        load().ifPresent(cause -> log.accept(new Reason(MessageKey.CONFIG_MESSAGES_BROKEN, List.of(cause))));
    }

    /**
     * Reads the file again.
     *
     * @return why it could not be read; the texts are as before then
     */
    public synchronized Optional<Reason> reload() {
        return load().map(cause -> new Reason(MessageKey.CONFIG_MESSAGES_KEPT, List.of(cause)));
    }

    private Optional<String> load() {
        try {
            migrate();
            texts = flatten(YamlText.parse(YamlText.read(folder.resolve(FILE))));
            return Optional.empty();
        } catch (YamlText.Broken e) {
            return Optional.of(e.line() == 0 ? e.getMessage()
                : plain(MessageKey.RELOADCONFIG_POSITION, Integer.toString(e.line()), Integer.toString(e.column())));
        } catch (IOException e) {
            return Optional.of(e.toString());
        }
    }

    /**
     * A file with the marker is never touched, even when it is broken. Nor is one that is not UTF-8. Only one with a
     * marker older than the jar's gets the new default texts, except for the ones that were edited.
     */
    private void migrate() throws IOException, YamlText.Broken {
        var file = folder.resolve(FILE);
        var there = !Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
        if (there) {
            var text = YamlText.read(file);
            if (hasMarker(text)) {
                upgrade(file, text);
                return;
            }
        }
        try {
            var old = oldFiles();
            // last, so that a stop in between is repaired by the next start
            if (there) old.add(file);
            if (!old.isEmpty()) {
                var backup = Files2.backupPath(folder.resolve("backup"), "messages", clock.instant());
                Files.createDirectory(backup);
                for (var path : old) Files.move(path, backup.resolve(path.getFileName()));
                log.accept(new Reason(MessageKey.MIGRATE_MESSAGES, List.of(backup.toString())));
            }
            Files2.write(file, bundledText);
        } catch (IOException e) {
            log.accept(new Reason(MessageKey.MIGRATE_MESSAGES_FAILED, List.of(e.toString())));
            throw e;
        }
    }

    /**
     * Replaces the texts of a file with an older marker that were not edited. Whatever goes wrong, the file stays.
     */
    private void upgrade(Path file, String text) {
        Map<Object, Object> parsed;
        try {
            parsed = YamlText.parse(text);
        } catch (YamlText.Broken e) {
            return;
        }
        var old = version(parsed.get(MARKER));
        if (old < 0 || old >= bundledVersion) return;
        var present = flatten(parsed);
        var expected = new HashMap<String, String>();
        var kept = new HashMap<String, String>();
        bundled.forEach((path, fresh) -> {
            var mine = present.get(path);
            var edited = mine != null && !mine.equals(fresh) && !previous.getOrDefault(path, List.of()).contains(mine);
            expected.put(path, edited ? mine : fresh);
            if (edited) kept.put(path, mine);
        });
        try {
            var result = kept.isEmpty() ? bundledText : withValues(bundledText, kept);
            if (!flatten(YamlText.parse(result)).equals(expected)) {
                log.accept(new Reason(MessageKey.MIGRATE_MESSAGES_FAILED, List.of("새 파일이 예상과 다름")));
                return;
            }
            var backup = Files2.backupPath(folder.resolve("backup"), "messages", clock.instant());
            try {
                Files.createDirectory(backup);
                Files.copy(file, backup.resolve(file.getFileName()));
            } catch (IOException e) {
                Files.deleteIfExists(backup.resolve(file.getFileName()));
                Files.deleteIfExists(backup);
                throw e;
            }
            Files2.write(file, result);
            log.accept(new Reason(MessageKey.MIGRATE_MESSAGES_UPGRADED, List.of(backup.toString(), Integer.toString(kept.size()))));
        } catch (IOException | YamlText.Broken e) {
            log.accept(new Reason(MessageKey.MIGRATE_MESSAGES_FAILED, List.of(e.toString())));
        }
    }

    /**
     * The marker as a number: an integer or digits in a string. -1 for anything else.
     */
    private static int version(Object marker) {
        try {
            return switch (marker) {
                case Integer number -> number;
                case String digits when digits.matches("[0-9]{1,9}") -> Integer.parseInt(digits);
                case null, default -> -1;
            };
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * The template with the value of each path written onto the line of that path. Texts have at most three levels, and
     * the template is plain block YAML; the caller checks the result.
     */
    private static String withValues(String template, Map<String, String> values) {
        var lines = template.split("\n", -1);
        var path = new ArrayList<String>();
        var indents = new ArrayList<Integer>();
        for (var i = 0; i < lines.length; i++) {
            var match = KEY_LINE.matcher(lines[i]);
            if (!match.matches()) continue;
            var indent = match.group(1).length();
            while (!indents.isEmpty() && indents.getLast() >= indent) {
                indents.removeLast();
                path.removeLast();
            }
            var key = unquote(match.group(2));
            var rest = match.group(3);
            if (rest == null || rest.isBlank() || rest.stripLeading().startsWith("#")) {
                indents.add(indent);
                path.add(key);
                continue;
            }
            var full = String.join(".", path) + (path.isEmpty() ? "" : ".") + key;
            var value = values.get(full);
            if (value != null) lines[i] = match.group(1) + match.group(2) + ": " + YamlText.inline(value);
        }
        return String.join("\n", lines);
    }

    private static String unquote(String key) {
        if (key.length() >= 2 && key.startsWith("'") && key.endsWith("'")) return key.substring(1, key.length() - 1).replace("''", "'");
        if (key.length() >= 2 && key.startsWith("\"") && key.endsWith("\"")) return key.substring(1, key.length() - 1);
        return key;
    }

    private static boolean hasMarker(String text) {
        if (MARKER_LINE.matcher(text).find()) return true;
        try {
            return YamlText.parse(text).containsKey(MARKER);
        } catch (YamlText.Broken e) {
            return false;
        }
    }

    private List<Path> oldFiles() throws IOException {
        var found = new ArrayList<Path>();
        if (!Files.isDirectory(folder)) return found;
        try (var children = Files.newDirectoryStream(folder)) {
            for (var child : children) {
                var name = child.getFileName().toString();
                if (Files.isDirectory(child) ? name.equals("messages") : name.startsWith("messages_") && name.endsWith(".yml"))
                    found.add(child);
            }
        }
        found.sort(null);
        return found;
    }

    private static Map<String, String> flatten(Map<?, ?> root) {
        var all = new HashMap<String, String>();
        flatten("", root, all);
        return Map.copyOf(all);
    }

    private static void flatten(String path, Map<?, ?> section, Map<String, String> all) {
        section.forEach((key, value) -> {
            if (value instanceof Map<?, ?> inner) flatten(path + key + ".", inner, all);
            else if (value instanceof String text) all.put(path + key, text);
        });
    }

    // ---- texts ----

    /**
     * The text with its arguments. A {@link Component}, {@link MessageKey} or {@link Reason} keeps its colours; anything
     * else is put in as plain text on one line (a line break or control character becomes a space). Reasons inside
     * reasons are resolved down to the fourth message; deeper ones show their key.
     *
     * @throws IllegalArgumentException wrong number of arguments
     */
    public Component get(MessageKey key, Object... args) {
        return get(1, key, args);
    }

    private Component get(int depth, MessageKey key, Object... args) {
        if (args.length != key.argCount())
            throw new IllegalArgumentException(key.path() + " takes " + key.argCount() + " arguments, got " + args.length);
        var text = texts.getOrDefault(key.path(), bundled.get(key.path()));
        var template = COLOURS.deserialize(text);
        if (args.length == 0) return template;
        var values = new Component[args.length];
        for (var i = 0; i < args.length; i++) values[i] = component(depth + 1, args[i]);
        return fill(template, values);
    }

    public Component get(Reason reason) {
        return get(reason.key(), reason.args().toArray());
    }

    /**
     * The text behind the prefix, as it is sent to a player or the console.
     */
    public Component line(MessageKey key, Object... args) {
        return Component.text().append(get(MessageKey.PREFIX)).append(get(key, args)).build();
    }

    public Component line(Reason reason) {
        return line(reason.key(), reason.args().toArray());
    }

    /**
     * The text without colours: for logs, files and residues.
     */
    public String plain(MessageKey key, Object... args) {
        return PlainTextComponentSerializer.plainText().serialize(get(key, args));
    }

    public String plain(Reason reason) {
        return plain(reason.key(), reason.args().toArray());
    }

    // ---- names ----

    public Component name(Feature value) {
        return name("feature", value);
    }

    public Component name(Support value) {
        return name("support", value);
    }

    public Component name(Step value) {
        return name("step", value);
    }

    public Component name(Outcome value) {
        return name("outcome", value);
    }

    public Component name(Op value) {
        return name("operation", value);
    }

    public Component name(PluginState value) {
        return name("status", value);
    }

    public Component name(PluginKind value) {
        return name("kind", value);
    }

    public Component name(DependentsMode value) {
        return name("mode", value);
    }

    /**
     * Name and number. A kind that is not in the catalogue shows as it is.
     */
    public Component name(CleanCount count) {
        var what = MessageKey.byPath("clean." + count.what()).map(key -> get(key)).orElseGet(() -> Component.text(count.what()));
        return get(MessageKey.OP_CLEAN_COUNT, what, count.count());
    }

    private Component name(String section, Enum<?> value) {
        return get(MessageKey.byPath(section + "." + value.name().toLowerCase(Locale.ROOT).replace('_', '-')).orElseThrow());
    }

    private Component component(int depth, Object arg) {
        return switch (arg) {
            case Component component -> component;
            case MessageKey key -> depth > DEEPEST ? Component.text(key.path()) : get(depth, key);
            case Reason reason -> depth > DEEPEST ? Component.text(reason.key().path()) : get(depth, reason.key(), reason.args().toArray());
            // the client would read a section sign as a colour, and no argument may add a line of its own
            case null, default -> Component.text(LINE_BREAKS.matcher(String.valueOf(arg)).replaceAll(" ").replace('§', '&'));
        };
    }

    private static Component fill(Component template, Component[] values) {
        var children = new ArrayList<Component>();
        var filled = template;
        if (template instanceof TextComponent text) {
            var matcher = ARGUMENT.matcher(text.content());
            var end = 0;
            while (matcher.find()) {
                if (matcher.group(1).length() > 2) continue;
                var index = Integer.parseInt(matcher.group(1));
                if (index >= values.length) continue;
                if (matcher.start() > end) children.add(Component.text(text.content().substring(end, matcher.start())));
                children.add(values[index]);
                end = matcher.end();
            }
            if (end > 0) {
                if (end < text.content().length()) children.add(Component.text(text.content().substring(end)));
                filled = text.content("");
            }
        }
        for (var child : template.children()) children.add(fill(child, values));
        return filled.children(children);
    }
}
