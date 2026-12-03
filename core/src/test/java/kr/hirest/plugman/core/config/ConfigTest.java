package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.testkit.VirtualClock;
import kr.hirest.plugman.core.util.Files2;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {
    private static final String SERVER = template("leaf");
    private static final String VELOCITY = template("velocity");

    @TempDir
    Path folder;
    private Path file;
    private final List<Reason> log = new ArrayList<>();
    private final VirtualClock clock = new VirtualClock();

    private static String template(String module) {
        try {
            return Files.readString(Path.of("..", module, "src", "main", "resources", "config.yml"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @BeforeEach
    void setUp() {
        file = folder.resolve("config.yml");
    }

    private Config config() {
        return new Config(folder, SERVER, ConfigFlavor.SERVER, Optional.empty(), clock, log::add);
    }

    private Config started() {
        var config = config();
        config.start();
        return config;
    }

    private Config started(String text) throws IOException {
        Files.writeString(file, text);
        return started();
    }

    private static String fixture(String name) throws IOException {
        try (var in = ConfigTest.class.getResourceAsStream("/config-fixtures/" + name)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private List<MessageKey> logged() {
        return log.stream().map(Reason::key).toList();
    }

    private List<String> backups(String prefix) throws IOException {
        var backup = folder.resolve("backup");
        if (!Files.isDirectory(backup)) return List.of();
        try (Stream<Path> files = Files.list(backup)) {
            return files.map(path -> path.getFileName().toString()).filter(name -> name.startsWith(prefix)).sorted().toList();
        }
    }

    private static List<String> names(java.util.Set<PluginId> ids) {
        return ids.stream().map(PluginId::name).toList();
    }

    private Map<Path, byte[]> snapshot() throws IOException {
        var all = new HashMap<Path, byte[]>();
        try (var files = Files.walk(folder)) {
            for (var path : files.filter(Files::isRegularFile).collect(Collectors.toList())) all.put(path, Files.readAllBytes(path));
        }
        return all;
    }

    private static void assertSame(Map<Path, byte[]> before, Map<Path, byte[]> after) {
        assertEquals(before.keySet(), after.keySet());
        before.forEach((path, bytes) -> assertArrayEquals(bytes, after.get(path), path.toString()));
    }

    // ---- new file ----

    @Test
    void aMissingFileIsWrittenFromTheTemplate() throws IOException {
        var config = started();
        assertEquals(SERVER.replace("\r\n", "\n"), Files.readString(file));
        assertEquals(Config.State.OK, config.state());
        assertTrue(config.blocked().isEmpty());
        assertEquals(1, config.generation());
        assertEquals(List.of(), log);
        assertEquals(new ConfigValues.JarStore(2048, 200, 2), config.values().jarStore());
        assertEquals(new ConfigValues.Reports(200, 30), config.values().reports());
        assertEquals(DependentsMode.LINKED, config.values().dependentsMode());
        assertEquals(List.of("PlugMan", "PlugManX", "PlugManBungee", "ViaVersion", "ViaBackwards", "ViaRewind", "ProtocolSupport",
            "ProtocolLib", "PlotSquared", "packetevents"), names(config.values().ignoredPlugins()));
        assertTrue(config.values().showWarning());
        assertFalse(config.values().debug());
    }

    @Test
    void theVelocityTemplateIsComplete() {
        var config = new Config(folder, VELOCITY, ConfigFlavor.VELOCITY, Optional.empty(), clock, log::add);
        config.start();
        assertTrue(config.values().ignoredPlugins().contains(new PluginId("plugmanvelocity")));
        assertEquals(List.of(), log);
    }

    @Test
    void nothingRunsBeforeTheStart() {
        var config = config();
        assertEquals(Config.State.BROKEN, config.state());
        assertTrue(config.blocked().isPresent());
        assertFalse(config.values().ignoredPlugins().isEmpty());
        assertEquals(0, config.generation());
    }

    // ---- migration ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "v1.yml | PlugMan,ExampleOne,packetevents            | LINKED        | false | true  | false | 1",
        "v2.yml | PlugMan,Example Two,packetevents           | LINKED        | true  | true  | false | 1",
        "v3.yml | PlugMan,PlugManX,ViaVersion,PacketEvents   | LINKED        | true  | false | false | 0",
        "v4.yml | PlugMan,PlugManX,packetevents              | LINKED        | true  | false | true  | 1",
        "v5.yml | PlugMan,PlugManX,ExampleCore,packetevents  | REQUIRED_ONLY | true  | true  | false | 1",
    })
    void oldConfigsKeepTheirValues(String name, String ignored, DependentsMode mode, boolean notify, boolean warning,
                                   boolean debug, int added) throws IOException {
        var old = fixture(name);
        var config = started(old);
        var values = config.values();
        assertEquals(List.of(ignored.split(",")), names(values.ignoredPlugins()));
        assertEquals(mode, values.dependentsMode());
        assertEquals(notify, values.notifyBrokenCommands());
        assertEquals(warning, values.showWarning());
        assertEquals(debug, values.debug());
        assertEquals(added, logged().stream().filter(MessageKey.MIGRATE_PROTECTED_ADDED::equals).count());
        assertEquals(1, logged().stream().filter(MessageKey.MIGRATE_AUTO_REMOVED::equals).count());
        assertEquals(mode == DependentsMode.REQUIRED_ONLY, logged().contains(MessageKey.MIGRATE_MODE_KEPT));

        var text = Files.readString(file);
        assertFalse(text.contains("auto-"), text);
        assertTrue(text.contains("\nversion: 100\n"));
        assertTrue(text.contains("# 되돌리기에 쓸 jar 파일을 보관합니다."));
        var backup = backups("config.yml-");
        assertEquals(1, backup.size());
        assertTrue(backup.getFirst().matches("config\\.yml-\\d{8}-\\d{6}"));
        assertEquals(old, Files.readString(folder.resolve("backup").resolve(backup.getFirst())));

        var before = snapshot();
        log.clear();
        var again = started();
        assertEquals(values, again.values());
        assertEquals(Optional.empty(), again.reload());
        assertSame(before, snapshot());
        assertEquals(List.of(), log);
    }

    @Test
    void theVelocityConfigIsMigrated() throws IOException {
        Files.writeString(file, fixture("velocity6.yml"));
        var config = new Config(folder, VELOCITY, ConfigFlavor.VELOCITY, Optional.empty(), clock, log::add);
        config.start();
        assertEquals(List.of("PlugMan", "PlugManX", "PlugManVelocity", "exampleproxy", "packetevents"),
            names(config.values().ignoredPlugins()));
        assertEquals(DependentsMode.LINKED, config.values().dependentsMode());
        assertFalse(config.values().showWarning());
        assertTrue(config.values().debug());
        var text = Files.readString(file);
        assertFalse(text.contains("velocityDev") || text.contains("velocityCrash") || text.contains("auto-"), text);
        assertTrue(text.contains("reloadDependentsMode: LINKED"));
        var before = snapshot();
        config.reload();
        assertSame(before, snapshot());
    }

    @Test
    void unknownKeysAreKeptAtTheEnd() throws Exception {
        started(fixture("v5.yml"));
        var text = Files.readString(file);
        assertTrue(text.indexOf("# 이전 파일에서 가져온 값") > text.indexOf("version: 100"), text);
        var values = YamlText.parse(text);
        var own = new HashMap<String, Object>();
        own.put("list", List.of(1, "two: three"));
        own.put("empty", null);
        assertEquals(own, values.get("exampleOwnKey"));
        assertEquals("값 & 'x'", values.get("키 #1"));
    }

    @Test
    void unknownKeysInsideASectionAreKept() throws Exception {
        var config = started("version: 5\njarStore:\n  maxFileMb: 7\n  own: [a, b]\nupdateCheck:\n  hangar: {One: one-project}\n");
        assertEquals(new ConfigValues.JarStore(2048, 7, 2), config.values().jarStore());
        assertEquals(Map.of(new PluginId("one"), "one-project"), config.values().updateCheck().hangar());
        assertEquals(List.of("a", "b"), ((Map<?, ?>) YamlText.parse(Files.readString(file)).get("jarStore")).get("own"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"OFF", "off", "'OFF'", "false"})
    void modeOffSurvivesYaml(String value) throws IOException {
        assertEquals(DependentsMode.OFF, started("version: 5\nreloadDependentsMode: " + value + "\n").values().dependentsMode());
        assertEquals(DependentsMode.OFF, started().values().dependentsMode());
        assertTrue(logged().contains(MessageKey.MIGRATE_MODE_KEPT));
    }

    @Test
    void wrongOldValuesFallBackToSafeOnes() throws IOException {
        var config = started("version: 5\nreloadDependentsMode: SOMETIMES\nignored-plugins: {a: b}\njarStore: 5\nshowPaperWarning: maybe\n");
        assertEquals(DependentsMode.LINKED, config.values().dependentsMode());
        assertTrue(config.values().ignoredPlugins().contains(new PluginId("ViaVersion")));
        assertTrue(config.values().showWarning());
        assertEquals(List.of(MessageKey.MIGRATE_CONFIG_DONE, MessageKey.MIGRATE_VALUE_DROPPED, MessageKey.MIGRATE_MODE_INVALID,
            MessageKey.MIGRATE_VALUE_DROPPED, MessageKey.CONFIG_INVALID_VALUE), logged());
    }

    @Test
    void namesMayBeTextWithCommas() throws IOException {
        assertEquals(List.of("A", "B b", "packetevents"), names(started("version: 4\nignored-plugins: A, B b,\n").values().ignoredPlugins()));
    }

    @Test
    void aFileWithoutVersionOrKeysIsMigrated() throws IOException {
        var config = started("own: 1\nshowPaperWarning:\n");
        assertTrue(config.values().showWarning());
        assertTrue(config.values().ignoredPlugins().contains(new PluginId("packetevents")));
        assertTrue(Files.readString(file).endsWith("own: 1\n"));
    }

    @Test
    void windowsLineEndsAreFine() throws IOException {
        var config = started(fixture("v5.yml").replace("\n", "\r\n"));
        assertEquals(DependentsMode.REQUIRED_ONLY, config.values().dependentsMode());
        assertFalse(Files.readString(file).contains("\r"));
    }

    @Test
    void backupsNeverReplaceEachOther() throws IOException {
        for (var i = 0; i < 3; i++) started(fixture("v" + (i + 1) + ".yml"));
        assertEquals(3, backups("config.yml-").size());
    }

    @Test
    void theCurrentVersionIsOnlyRead() throws IOException {
        var text = "ignored-plugins: [A]\nversion: 100\nown: 2\n";
        var config = started(text);
        assertEquals(text, Files.readString(file));
        assertEquals(List.of("A"), names(config.values().ignoredPlugins()));
        assertEquals(200, config.values().reports().keepCount());
        assertEquals(List.of(), backups(""));
    }

    @Test
    void aStopBeforeTheMoveLeavesTheOldFile() throws IOException {
        var old = fixture("v5.yml");
        Files.writeString(folder.resolve("config.yml.tmp"), "ignored-plugins: [half");
        var config = started(old);
        assertEquals(DependentsMode.REQUIRED_ONLY, config.values().dependentsMode());
        assertFalse(Files.exists(folder.resolve("config.yml.tmp")));

        Files.writeString(file, old);
        Files.createDirectory(folder.resolve("config.yml.tmp"));
        log.clear();
        config = started();
        assertEquals(old, Files.readString(file));
        assertEquals(List.of(MessageKey.MIGRATE_CONFIG_FAILED), logged());
        assertEquals(Config.State.OK, config.state());
        assertTrue(config.values().ignoredPlugins().contains(new PluginId("packetevents")));

        Files.delete(folder.resolve("config.yml.tmp"));
        started();
        assertTrue(Files.readString(file).contains("version: 100"));
    }

    @Test
    void theOlderFolderIsImportedOnce() throws IOException {
        var old = folder.resolve("older").resolve("config.yml");
        Files2.write(old, fixture("velocity6.yml"));
        var config = new Config(folder.resolve("new"), VELOCITY, ConfigFlavor.VELOCITY, Optional.of(old), clock, log::add);
        config.start();
        assertTrue(config.values().ignoredPlugins().contains(new PluginId("exampleproxy")));
        assertTrue(logged().contains(MessageKey.MIGRATE_CONFIG_IMPORTED));
        assertEquals(fixture("velocity6.yml"), Files.readString(old));
        assertTrue(Files.readString(folder.resolve("new").resolve("config.yml")).contains("exampleproxy"));
        log.clear();
        config.reload();
        assertEquals(List.of(), log);
    }

    @Test
    void aBrokenOlderFolderBlocksInsteadOfBeingReplaced() throws IOException {
        var old = folder.resolve("older").resolve("config.yml");
        Files2.write(old, "a: [");
        var config = new Config(folder.resolve("new"), VELOCITY, ConfigFlavor.VELOCITY, Optional.of(old), clock, log::add);
        config.start();
        assertTrue(config.blocked().isPresent());
        assertFalse(Files.exists(folder.resolve("new").resolve("config.yml")));
    }

    @Test
    void resourceMapsAreMovedAway() throws IOException {
        Files.writeString(folder.resolve("resourcemaps.yml"), "Resources: {}");
        started();
        assertFalse(Files.exists(folder.resolve("resourcemaps.yml")));
        assertEquals(1, backups("resourcemaps.yml-").size());
        assertEquals(List.of(MessageKey.MIGRATE_RESOURCEMAPS), logged());
    }

    // ---- broken file ----

    @ParameterizedTest
    @ValueSource(strings = {"a: 1\nb: [ 1, 2\nc: 3\n", "a: b: c\n", "\ta: 1\n", "", "# only a comment\n", "- a\n- b\n", "text", "a: \u0001\n",
        "a: *missing\n", "a: &x {b: *x}", "a: !!java.net.URL [x]\n"})
    void aBrokenFileBlocksAndStaysAsItIs(String text) throws IOException {
        Files.writeString(file, text);
        Files.writeString(folder.resolve("resourcemaps.yml"), "x");
        var before = snapshot();
        var config = started();
        assertEquals(Config.State.BROKEN, config.state());
        assertTrue(config.blocked().isPresent());
        assertEquals(config.blocked().get(), log.getFirst());
        assertEquals(0, config.generation());
        assertTrue(config.values().ignoredPlugins().contains(new PluginId("ViaVersion")));
        assertFalse(config.setMode(DependentsMode.ALL));
        assertTrue(config.reload().isPresent());
        assertSame(before, snapshot());
    }

    @Test
    void theProblemNamesLineAndColumn() throws IOException {
        var config = started("a: 1\nb: c: d\n");
        assertEquals(new Reason(MessageKey.ERROR_CONFIG_BROKEN, List.of("2", "5")), config.blocked().orElseThrow());
        assertEquals(new Reason(MessageKey.RELOADCONFIG_POSITION, List.of("2", "5")), config.reload().orElseThrow());
    }

    @Test
    void otherEncodingsAreNotGuessed() throws IOException {
        var bytes = "a: '\uAC00'\n".getBytes(java.nio.charset.Charset.forName("MS949"));
        Files.write(file, bytes);
        assertEquals(MessageKey.ERROR_CONFIG_UNREADABLE, started().blocked().orElseThrow().key());
        assertArrayEquals(bytes, Files.readAllBytes(file));
        Files.writeString(file, "\uFEFFversion: 100\nignored-plugins: [A]\n");
        assertEquals(List.of("A"), names(started().values().ignoredPlugins()));
    }

    @Test
    void aFolderInPlaceOfTheFileBlocks() throws IOException {
        Files.createDirectory(file);
        assertEquals(MessageKey.ERROR_CONFIG_UNREADABLE, started().blocked().orElseThrow().key());
        assertTrue(Files.isDirectory(file));
    }

    @Test
    void aRepairedFileUnblocks() throws IOException {
        var config = started("a: [");
        Files.writeString(file, fixture("v5.yml"));
        assertEquals(Optional.empty(), config.reload());
        assertEquals(Optional.empty(), config.blocked());
        assertEquals(1, config.generation());
        assertEquals(DependentsMode.REQUIRED_ONLY, config.values().dependentsMode());
    }

    @Test
    void laterTheLastGoodConfigStays() throws IOException {
        var config = started("version: 100\nignored-plugins: [A]\n");
        Files.writeString(file, "ignored-plugins: [B");
        assertTrue(config.reload().isPresent());
        assertEquals(Config.State.OK, config.state());
        assertEquals(Optional.empty(), config.blocked());
        assertEquals(1, config.generation());
        assertEquals(List.of("A"), names(config.values().ignoredPlugins()));
        assertFalse(config.setMode(DependentsMode.OFF));
        assertEquals("ignored-plugins: [B", Files.readString(file));
        Files.writeString(file, "version: 100\nignored-plugins: [B]\n");
        assertEquals(Optional.empty(), config.reload());
        assertEquals(2, config.generation());
        assertEquals(List.of("B"), names(config.values().ignoredPlugins()));
    }

    @Test
    void wrongValuesHaveTheirDefault() throws IOException {
        var config = started("version: 100\njarStore: {maxTotalMb: -1, maxFileMb: many}\nreports: 3\nnotify-on-broken-command-removal: 1\n");
        assertEquals(new ConfigValues.JarStore(2048, 200, 2), config.values().jarStore());
        assertEquals(new ConfigValues.Reports(200, 30), config.values().reports());
        assertTrue(config.values().notifyBrokenCommands());
        assertEquals(new Reason(MessageKey.CONFIG_INVALID_VALUE, List.of("jarStore.maxTotalMb", "-1", "2048")), log.get(2));
        assertEquals("reports", log.getFirst().args().getFirst());
        assertEquals(4, log.size());
    }

    // ---- mode ----

    @Test
    void theModeIsWrittenAndNothingElseChanges() throws IOException {
        var config = started();
        var before = Files.readString(file);
        for (var mode : DependentsMode.values()) {
            assertTrue(config.setMode(mode));
            assertEquals(mode, config.values().dependentsMode());
            assertEquals(mode, started().values().dependentsMode());
        }
        assertEquals(1 + DependentsMode.values().length, config.generation());
        assertTrue(config.setMode(DependentsMode.LINKED));
        assertEquals(before, Files.readString(file));
    }

    @Test
    void theModeKeepsCommentsAndLineEnds() throws IOException {
        var config = started("version: 100\r\nreloadDependentsMode: \"ALL\"  # mine\r\nown: 1\r\n");
        assertTrue(config.setMode(DependentsMode.OFF));
        assertEquals("version: 100\r\nreloadDependentsMode: 'OFF'  # mine\r\nown: 1\r\n", Files.readString(file));
    }

    @Test
    void aMissingModeIsAdded() throws IOException {
        var config = started("version: 100");
        assertTrue(config.setMode(DependentsMode.ALL));
        assertEquals("version: 100\nreloadDependentsMode: ALL\n", Files.readString(file));
    }

    @Test
    void aModeThatCannotBeFoundIsNotSaved() throws IOException {
        for (var text : List.of("version: 100\nreloadDependentsMode:\n  ALL\n",
            "{version: 100, reloadDependentsMode: ALL}")) {
            var config = started(text);
            assertFalse(config.setMode(DependentsMode.OFF), text);
            assertEquals(DependentsMode.ALL, config.values().dependentsMode());
            assertEquals(text, Files.readString(file));
        }
    }

    @Test
    void aModeThatCannotBeWrittenIsNotSaved() throws IOException {
        var config = started();
        Files.createDirectory(folder.resolve("config.yml.tmp"));
        assertFalse(config.setMode(DependentsMode.OFF));
        assertEquals(DependentsMode.LINKED, config.values().dependentsMode());
        assertEquals(1, config.generation());
    }

    @Test
    void aQuotedModeKeyIsChanged() throws IOException {
        for (var quote : List.of("\"", "'")) {
            var config = started("version: 100\n" + quote + "reloadDependentsMode" + quote + " : ALL # x\n");
            assertTrue(config.setMode(DependentsMode.REQUIRED_ONLY));
            assertEquals("version: 100\n" + quote + "reloadDependentsMode" + quote + ": REQUIRED_ONLY # x\n", Files.readString(file));
        }
    }

    // ---- old values are never used as they are ----

    @Test
    void theModeMigratesAnOldFileFirst() throws IOException {
        var config = started();
        Files.writeString(file, fixture("v4.yml"));
        assertTrue(config.setMode(DependentsMode.ALL));
        assertTrue(Files.readString(file).contains("\nversion: 100\n"));
        assertTrue(config.values().ignoredPlugins().contains(new PluginId("packetevents")));
        assertEquals(DependentsMode.ALL, config.values().dependentsMode());
        assertEquals(DependentsMode.ALL, started().values().dependentsMode());
    }

    @Test
    void theModeIsNotSavedInAFileThatCannotBeMigrated() throws IOException {
        var config = started();
        var before = config.snapshot();
        Files.writeString(file, fixture("v4.yml"));
        Files.createDirectory(folder.resolve("config.yml.tmp"));
        assertFalse(config.setMode(DependentsMode.ALL));
        assertEquals(before, config.snapshot());
        assertEquals(fixture("v4.yml"), Files.readString(file));
    }

    @Test
    void valuesThatCannotBeCarriedOverAreStillProtected() throws IOException {
        // a key made of bytes is not equal to itself after it was written and read
        var old = "version: 5\nignored-plugins: [A]\n? !!binary aGVsbG8=\n: 1\n";
        var config = started(old);
        assertEquals(old, Files.readString(file));
        assertEquals(List.of(MessageKey.MIGRATE_CONFIG_FAILED), logged());
        assertEquals(List.of("A", "packetevents"), names(config.values().ignoredPlugins()));
        assertFalse(config.setMode(DependentsMode.ALL));
        assertEquals(List.of("A", "packetevents"), names(config.values().ignoredPlugins()));
    }

    @Test
    void textsWithLineBreaksAndBytesAreKept() throws Exception {
        started("version: 5\nraw: !!binary aGVsbG8=\nnested: {list: [!!binary aGk=]}\nlong: \"a\\nb\"\nbell: \"x\\ay\"\n"
            + "jarStore:\n  own: \"one\\ntwo\\n\\nthree: # x\"\n  bytes: !!binary aGVsbG8=\n  list: [\"p\\nq\", \"\\u2028\"]\n");
        var values = YamlText.parse(Files.readString(file));
        assertEquals(100, values.get("version"));
        assertEquals("hello", new String((byte[]) values.get("raw"), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("a\nb", values.get("long"));
        assertEquals("x\u0007y", values.get("bell"));
        var section = (Map<?, ?>) values.get("jarStore");
        assertEquals("one\ntwo\n\nthree: # x", section.get("own"));
        assertEquals(List.of("p\nq", "\u2028"), section.get("list"));
        assertEquals("hello", new String((byte[]) section.get("bytes"), java.nio.charset.StandardCharsets.UTF_8));
        assertFalse(logged().contains(MessageKey.MIGRATE_CONFIG_FAILED));
        assertTrue(started().setMode(DependentsMode.ALL));
    }

    // ---- bad entries ----

    @ParameterizedTest
    @ValueSource(ints = {5, 100})
    void oneBadEntryDoesNotDiscardTheList(int version) throws IOException {
        var config = started("version: " + version + "\nignored-plugins:\n- A\n- B: text\n- [x, y]\n- {c: 1, d: 2}\n- 7\n-\n- packetevents\n");
        assertEquals(List.of("A", "B", "7", "packetevents"), names(config.values().ignoredPlugins()));
        assertEquals(List.of("{B=text}", "[x, y]", "{c=1, d=2}"), log.stream()
            .filter(line -> line.key() == MessageKey.CONFIG_INVALID_ENTRY).map(line -> line.args().get(1)).toList());
        log.clear();
        started();
        assertEquals(version == 100 ? 3 : 0, log.size());
    }

    @Test
    void aListWithoutAnyNameHasTheDefault() throws IOException {
        assertTrue(started("version: 100\nignored-plugins: [[a], [b]]\n").values().ignoredPlugins().contains(new PluginId("ViaVersion")));
    }

    // ---- backups and temporary files ----

    @Test
    void theSameContentIsBackedUpOnce() throws IOException {
        Files.writeString(file, fixture("v5.yml"));
        Files.createDirectory(folder.resolve("config.yml.tmp"));
        for (var i = 0; i < 3; i++) {
            clock.advance(java.time.Duration.ofMinutes(1));
            started();
        }
        assertEquals(1, backups("config.yml-").size());
    }

    // ---- snapshot ----

    @Test
    void theSnapshotHoldsEverythingAtOneMoment() throws IOException {
        ConfigState config = started("version: 100\nignored-plugins: [A]\n");
        var snapshot = config.snapshot();
        assertEquals(List.of("A"), names(snapshot.values().ignoredPlugins()));
        assertEquals(config.generation(), snapshot.generation());
        assertEquals(config.blocked(), snapshot.blocked());
        ((Config) config).setMode(DependentsMode.OFF);
        assertEquals(DependentsMode.LINKED, snapshot.values().dependentsMode());
        assertEquals(snapshot.generation() + 1, config.snapshot().generation());
    }
}
