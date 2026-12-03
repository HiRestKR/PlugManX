package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.util.Files2;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * config.yml. A file that cannot be read is never written, moved or backed up over: at the start every operation is
 * blocked until it can be read, later the last good values stay.
 *
 * <p>Reading values: any thread. {@link #start}, {@link #reload} and {@link #setMode} do file work and belong off the
 * main thread, except for the start of the plugin.
 */
public final class Config implements ConfigState {
    public enum State { OK, BROKEN }

    private static final Pattern MODE_LINE = Pattern.compile(
        "(?m)^(?<key>([\"']?)reloadDependentsMode\\2)[ \\t]*:[ \\t]*[^#\\r\\n]*?(?<comment>[ \\t]+#[^\\r\\n]*)?$");

    private final Path file;
    private final Path backups;
    private final Path resourceMaps;
    private final Optional<Path> importFrom;
    private final String template;
    private final Map<Object, Object> defaults;
    private final ConfigFlavor flavor;
    private final InstantSource clock;
    private final Consumer<Reason> log;
    private volatile ConfigSnapshot snapshot;

    /**
     * @param template   text of the bundled config.yml, which has every key
     * @param importFrom config of an older data folder, used while this one has none
     * @param log        prints a line to the console
     */
    public Config(Path dataDirectory, String template, ConfigFlavor flavor, Optional<Path> importFrom, InstantSource clock,
                  Consumer<Reason> log) {
        file = dataDirectory.resolve("config.yml");
        backups = dataDirectory.resolve("backup");
        resourceMaps = dataDirectory.resolve("resourcemaps.yml");
        this.importFrom = Objects.requireNonNull(importFrom, "importFrom");
        this.template = template.replace("\r\n", "\n");
        this.flavor = Objects.requireNonNull(flavor, "flavor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.log = Objects.requireNonNull(log, "log");
        try {
            defaults = YamlText.parse(this.template);
        } catch (YamlText.Broken e) {
            throw new IllegalArgumentException("bundled config.yml", e);
        }
        var standard = ConfigValues.read(defaults, defaults, flavor, log);
        snapshot = new ConfigSnapshot(standard, 0, Optional.of(unreadable("아직 읽지 않음")));
    }

    /**
     * Migrates and reads the file. Never throws: look at {@link #blocked()}.
     */
    public synchronized void start() {
        var problem = load();
        if (problem.isPresent()) {
            block(problem.get());
            log.accept(problem.get());
        }
    }

    /**
     * Reads the file again.
     *
     * @return why it could not be read, to be put into {@code reloadconfig.failed}; the values are as before then
     */
    public synchronized Optional<Reason> reload() {
        var problem = load();
        if (problem.isPresent() && state() == State.BROKEN) block(problem.get());
        return problem.map(reason -> new Reason(reason.key() == MessageKey.ERROR_CONFIG_BROKEN
            ? MessageKey.RELOADCONFIG_POSITION : MessageKey.REASON_CAUSE, reason.args()));
    }

    /**
     * Writes the mode to the file, leaving everything else in it as it is. A file of an older version is migrated first.
     *
     * @return false when it was not saved; the values are as before then
     */
    public synchronized boolean setMode(DependentsMode mode) {
        if (state() == State.BROKEN) return false;
        try {
            var text = YamlText.read(file);
            var expected = YamlText.parse(text);
            if (isOld(expected)) {
                migrate(expected, false);
                text = YamlText.read(file);
                expected = YamlText.parse(text);
                if (isOld(expected)) return false;
            }
            var matcher = MODE_LINE.matcher(text);
            String changed;
            if (matcher.find()) {
                var comment = Objects.requireNonNullElse(matcher.group("comment"), "");
                changed = text.substring(0, matcher.start()) + matcher.group("key") + ": " + YamlText.inline(mode.name()) + comment
                    + text.substring(matcher.end());
            } else if (expected.containsKey("reloadDependentsMode")) {
                return false;
            } else {
                changed = text + (text.endsWith("\n") ? "" : "\n") + "reloadDependentsMode: " + YamlText.inline(mode.name()) + "\n";
            }
            expected.put("reloadDependentsMode", mode.name());
            if (!YamlText.same(YamlText.parse(changed), expected)) return false;
            Files2.write(file, changed);
            accept(expected);
            return true;
        } catch (IOException | YamlText.Broken e) {
            return false;
        }
    }

    @Override
    public ConfigSnapshot snapshot() {
        return snapshot;
    }

    public State state() {
        return snapshot.blocked().isPresent() ? State.BROKEN : State.OK;
    }

    /**
     * The last good values; the bundled ones when there are none.
     */
    public ConfigValues values() {
        return snapshot.values();
    }

    private void block(Reason problem) {
        snapshot = new ConfigSnapshot(snapshot.values(), snapshot.generation(), Optional.of(problem));
    }

    private Optional<Reason> load() {
        try {
            accept(readAndMigrate());
        } catch (YamlText.Broken e) {
            return Optional.of(e.line() == 0 ? unreadable(e.getMessage())
                : new Reason(MessageKey.ERROR_CONFIG_BROKEN, List.of(Integer.toString(e.line()), Integer.toString(e.column()))));
        } catch (IOException e) {
            return Optional.of(unreadable(e.toString()));
        }
        moveResourceMaps();
        return Optional.empty();
    }

    private void accept(Map<Object, Object> values) {
        snapshot = new ConfigSnapshot(ConfigValues.read(values, defaults, flavor, log), snapshot.generation() + 1, Optional.empty());
    }

    private Map<Object, Object> readAndMigrate() throws IOException, YamlText.Broken {
        if (exists(file)) {
            var old = YamlText.parse(YamlText.read(file));
            return isOld(old) ? migrate(old, false) : old;
        }
        if (importFrom.isPresent() && exists(importFrom.get())) {
            var text = YamlText.read(importFrom.get());
            var old = YamlText.parse(text);
            if (isOld(old)) return migrate(old, true);
            Files2.write(file, text);
            log.accept(new Reason(MessageKey.MIGRATE_CONFIG_IMPORTED, List.of(importFrom.get().toString())));
            return old;
        }
        Files2.write(file, template);
        return new LinkedHashMap<>(defaults);
    }

    private static boolean isOld(Map<?, ?> values) {
        return ConfigMigration.version(values) < ConfigMigration.VERSION;
    }

    private Map<Object, Object> migrate(Map<Object, Object> old, boolean imported) {
        ConfigMigration.Result result;
        try {
            result = ConfigMigration.migrate(old, template);
        } catch (RuntimeException e) {
            log.accept(new Reason(MessageKey.MIGRATE_CONFIG_FAILED, List.of(String.valueOf(e.getMessage()))));
            return ConfigMigration.protectedCopy(old);
        }
        try {
            Reason done;
            if (imported) {
                done = new Reason(MessageKey.MIGRATE_CONFIG_IMPORTED, List.of(importFrom.orElseThrow().toString()));
            } else {
                var backup = Files2.backup(backups, file, clock.instant());
                done = new Reason(MessageKey.MIGRATE_CONFIG_DONE, List.of(backup.toString()));
            }
            Files2.write(file, result.text());
            log.accept(done);
            result.log().forEach(log);
        } catch (IOException e) {
            log.accept(new Reason(MessageKey.MIGRATE_CONFIG_FAILED, List.of(e.toString())));
        }
        return result.values();
    }

    private void moveResourceMaps() {
        if (!Files.isRegularFile(resourceMaps)) return;
        try {
            var backup = Files2.backupPath(backups, "resourcemaps.yml", clock.instant());
            Files.move(resourceMaps, backup);
            log.accept(new Reason(MessageKey.MIGRATE_RESOURCEMAPS, List.of(backup.toString())));
        } catch (IOException e) {
            log.accept(new Reason(MessageKey.MIGRATE_FILE_FAILED, List.of("resourcemaps.yml", e.toString())));
        }
    }

    /**
     * Only a path where surely nothing is may be written to.
     */
    private static boolean exists(Path path) {
        return !Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
    }

    private static Reason unreadable(String cause) {
        return new Reason(MessageKey.ERROR_CONFIG_UNREADABLE, List.of(cause));
    }
}
