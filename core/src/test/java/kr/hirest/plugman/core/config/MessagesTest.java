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
import kr.hirest.plugman.core.testkit.VirtualClock;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesTest {
    @TempDir
    Path folder;
    private final List<Reason> log = new ArrayList<>();

    private Messages started() {
        var messages = new Messages(folder, new VirtualClock(), log::add);
        messages.start();
        return messages;
    }

    private Messages with(String text) throws IOException {
        Files.writeString(folder.resolve("messages.yml"), "messages-version: 101\n" + text);
        return started();
    }

    private static String legacy(Component component) {
        return LegacyComponentSerializer.legacyAmpersand().serialize(component);
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private List<Path> backups() throws IOException {
        var backup = folder.resolve("backup");
        if (!Files.isDirectory(backup)) return List.of();
        try (Stream<Path> files = Files.list(backup)) {
            return files.sorted().toList();
        }
    }

    // ---- formatting ----

    @Test
    void argumentsAreInserted() {
        var messages = started();
        assertEquals("&a다시 불러왔습니다: A 1.0", legacy(messages.get(MessageKey.RELOAD_RELOADED, "A", "1.0")));
        assertEquals("다시 불러왔습니다: A 1.0", messages.plain(MessageKey.RELOAD_RELOADED, "A", "1.0"));
        assertEquals("[PlugMan] 권한이 없습니다.", plain(messages.line(MessageKey.ERROR_NO_PERMISSION)));
        var reason = new Reason(MessageKey.ERROR_IGNORED, List.of("A"));
        assertEquals("보호된 플러그인입니다: A", messages.plain(reason));
        assertEquals(messages.line(MessageKey.ERROR_IGNORED, "A"), messages.line(reason));
        assertEquals(messages.get(MessageKey.ERROR_IGNORED, "A"), messages.get(reason));
    }

    @Test
    void argumentsCannotInjectColours() {
        var messages = started();
        assertEquals("보호된 플러그인입니다: &aA&kB", messages.plain(MessageKey.ERROR_IGNORED, "&aA&kB"));
        assertEquals("보호된 플러그인입니다: &cA", messages.plain(MessageKey.ERROR_IGNORED, "\u00A7cA"));
        var component = messages.get(MessageKey.ERROR_IGNORED, "&aA");
        assertEquals(NamedTextColor.RED, component.color());
        assertFalse(component.children().stream().anyMatch(child -> child.color() != null));
    }

    @Test
    void argumentsAreNotExpandedAgain() {
        var messages = started();
        assertEquals("다시 불러왔습니다: {1} {0}", messages.plain(MessageKey.RELOAD_RELOADED, "{1}", "{0}"));
        assertEquals("다시 불러왔습니다: {1}$1\\ x", messages.plain(MessageKey.RELOAD_RELOADED, Component.text("{1}$1\\"), "x"));
        assertEquals("보호된 플러그인입니다: null", messages.plain(MessageKey.ERROR_IGNORED, (Object) null));
    }

    @Test
    void componentsKeepTheirColours() {
        var messages = started();
        var line = messages.get(MessageKey.INFO_STATUS, messages.name(PluginState.ENABLED));
        assertEquals("&7상태: &a켜짐", legacy(line));
        assertEquals("&7상태: &a켜짐", legacy(messages.get(MessageKey.INFO_STATUS, MessageKey.STATUS_ENABLED)));
        assertEquals("&e주의: A: 파일이 바뀌지 않음",
            legacy(messages.get(MessageKey.DRYRUN_RISK, new Reason(MessageKey.RISK_SAME_JAR, List.of("A")))));
    }

    @Test
    void coloursInsideATextStay() {
        assertEquals("&a성공 1, &c실패 2&a, &e건너뜀 3&a, 4초", legacy(started().get(MessageKey.RELOAD_SUMMARY, 1, 2, 3, 4)));
    }

    @Test
    void theNumberOfArgumentsMustFit() {
        var messages = started();
        assertThrows(IllegalArgumentException.class, () -> messages.get(MessageKey.ERROR_IGNORED));
        assertThrows(IllegalArgumentException.class, () -> messages.get(MessageKey.ERROR_STOPPING, "A"));
    }

    @Test
    void everyKeyHasAText() {
        var messages = started();
        for (var key : MessageKey.values()) {
            var args = Stream.generate(() -> "x").limit(key.argCount()).toArray();
            var text = messages.plain(key, args);
            assertFalse(text.isBlank() || text.contains("{"), key.path());
        }
    }

    @Test
    void everyValueHasAName() {
        var messages = started();
        for (var value : Feature.values()) messages.name(value);
        for (var value : Support.values()) messages.name(value);
        for (var value : Step.values()) messages.name(value);
        for (var value : Outcome.values()) messages.name(value);
        for (var value : Op.values()) messages.name(value);
        for (var value : PluginKind.values()) messages.name(value);
        for (var value : PluginState.values()) messages.name(value);
        for (var value : DependentsMode.values()) messages.name(value);
        assertEquals("명령어 3", plain(messages.name(new CleanCount("commands", 3))));
        assertEquals("new-kind 1", plain(messages.name(new CleanCount("new-kind", 1))));
    }

    // ---- file ----

    @Test
    void aMissingFileIsWritten() throws IOException {
        started();
        try (var in = Messages.class.getResourceAsStream("/messages.yml")) {
            assertEquals(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), Files.readString(folder.resolve("messages.yml")));
        }
        assertEquals(List.of(), log);
        assertEquals(List.of(), backups());
    }

    @Test
    void ownTextsAreUsedAndMissingOnesComeFromTheJar() throws IOException {
        var text = "error:\n  ignored: '&b내 문장 {0} {7} {123456789012}'\n  stopping: [1]\nload: text\n";
        var messages = with(text);
        assertEquals("&b내 문장 A {7} {123456789012}", legacy(messages.get(MessageKey.ERROR_IGNORED, "A")));
        assertEquals("서버가 종료되는 중입니다.", messages.plain(MessageKey.ERROR_STOPPING));
        assertEquals("불러오지 못했습니다: A", messages.plain(MessageKey.LOAD_FAILED, "A"));
        assertEquals("messages-version: 101\n" + text, Files.readString(folder.resolve("messages.yml")));
        assertEquals(List.of(), backups());
    }

    @Test
    void filesOfTheOldVersionAreReplaced() throws IOException {
        Files.writeString(folder.resolve("messages.yml"), "prefix: '&7old'\n");
        Files.writeString(folder.resolve("messages_de.yml"), "x: y\n");
        Files.createDirectory(folder.resolve("messages"));
        Files.writeString(folder.resolve("messages").resolve("messages_es.yml"), "x: y\n");
        Files.writeString(folder.resolve("other.yml"), "x: y\n");
        var messages = started();
        assertEquals("[PlugMan] ", messages.plain(MessageKey.PREFIX));
        assertEquals(1, backups().size());
        var backup = backups().getFirst();
        assertTrue(backup.getFileName().toString().matches("messages-\\d{8}-\\d{6}"));
        assertEquals("prefix: '&7old'\n", Files.readString(backup.resolve("messages.yml")));
        assertTrue(Files.exists(backup.resolve("messages_de.yml")));
        assertTrue(Files.exists(backup.resolve("messages").resolve("messages_es.yml")));
        assertTrue(Files.exists(folder.resolve("other.yml")));
        assertEquals(List.of(MessageKey.MIGRATE_MESSAGES), log.stream().map(Reason::key).toList());

        var written = Files.readAllBytes(folder.resolve("messages.yml"));
        log.clear();
        started().reload();
        assertEquals(List.of(), log);
        assertEquals(1, backups().size());
        org.junit.jupiter.api.Assertions.assertArrayEquals(written, Files.readAllBytes(folder.resolve("messages.yml")));
    }

    @Test
    void anInterruptedReplacementIsFinished() throws IOException {
        Files.createDirectories(folder.resolve("backup").resolve("messages-earlier"));
        Files.createDirectory(folder.resolve("messages"));
        started();
        assertFalse(Files.exists(folder.resolve("messages")));
        assertTrue(Files.exists(folder.resolve("messages.yml")));
    }

    @Test
    void aBrokenOldFileIsMovedToo() throws IOException {
        Files.writeString(folder.resolve("messages.yml"), "prefix: [\n");
        started();
        assertEquals("prefix: [\n", Files.readString(backups().getFirst().resolve("messages.yml")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"error: [\n", "a: b: c\n"})
    void aBrokenFileWithTheMarkerStays(String broken) throws IOException {
        var messages = with(broken);
        assertEquals("서버가 종료되는 중입니다.", messages.plain(MessageKey.ERROR_STOPPING));
        assertEquals(List.of(MessageKey.CONFIG_MESSAGES_BROKEN), log.stream().map(Reason::key).toList());
        assertEquals("messages-version: 101\n" + broken, Files.readString(folder.resolve("messages.yml")));
        assertEquals(List.of(), backups());
    }

    @Test
    void reloadKeepsTheLastGoodTexts() throws IOException {
        var messages = with("error:\n  stopping: '하나'\n");
        Files.writeString(folder.resolve("messages.yml"), "messages-version: 101\nerror:\n  stopping: 'a\n");
        assertEquals(Optional.of(MessageKey.CONFIG_MESSAGES_KEPT), messages.reload().map(Reason::key));
        assertEquals("하나", messages.plain(MessageKey.ERROR_STOPPING));
        Files.writeString(folder.resolve("messages.yml"), "messages-version: 101\nerror:\n  stopping: '둘'\n");
        assertEquals(Optional.empty(), messages.reload());
        assertEquals("둘", messages.plain(MessageKey.ERROR_STOPPING));
    }

    @Test
    void aFailedReplacementIsToldAndUsesTheBundledTexts() throws IOException {
        Files.createDirectory(folder.resolve("messages.yml.tmp"));
        var messages = started();
        assertEquals("서버가 종료되는 중입니다.", messages.plain(MessageKey.ERROR_STOPPING));
        assertEquals(List.of(MessageKey.MIGRATE_MESSAGES_FAILED, MessageKey.CONFIG_MESSAGES_BROKEN), log.stream().map(Reason::key).toList());
    }

    @Test
    void reasonsInsideReasonsAreResolved() {
        var messages = started();
        var skip = Reason.of(MessageKey.DRYRUN_SKIP, "A", Reason.of(MessageKey.DRYRUN_REFUSED, MessageKey.ERROR_STOPPING));
        assertEquals("건너뜀: A (실행 불가: 서버가 종료되는 중입니다.)", messages.plain(skip));
        assertEquals("&7건너뜀: A (&c실행 불가: 서버가 종료되는 중입니다.&7)", legacy(messages.get(skip)));
        var reason = Reason.of(MessageKey.DRYRUN_RISK, "end");
        for (var i = 0; i < 3; i++) reason = Reason.of(MessageKey.DRYRUN_RISK, reason);
        assertEquals("주의: 주의: 주의: 주의: end", messages.plain(reason));
        assertEquals("주의: 주의: 주의: 주의: dryrun.risk", messages.plain(Reason.of(MessageKey.DRYRUN_RISK, reason)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\uFEFFmessages-version: 101\n", "'messages-version': 101\n", "\"messages-version\" : 101\n",
        "{messages-version: 101}\n", "\uFEFF'messages-version': 101\nerror: [\n"})
    void theMarkerIsFoundInEveryForm(String text) throws IOException {
        Files.writeString(folder.resolve("messages.yml"), text);
        started();
        assertEquals(text, Files.readString(folder.resolve("messages.yml")));
        assertEquals(List.of(), backups());
    }

    @Test
    void aFileThatIsNotUtf8StaysAndIsTold() throws IOException {
        var bytes = "prefix: '\uAC00'\n".getBytes(java.nio.charset.Charset.forName("MS949"));
        Files.write(folder.resolve("messages.yml"), bytes);
        var messages = started();
        assertEquals("서버가 종료되는 중입니다.", messages.plain(MessageKey.ERROR_STOPPING));
        assertEquals(List.of(MessageKey.CONFIG_MESSAGES_BROKEN), log.stream().map(Reason::key).toList());
        org.junit.jupiter.api.Assertions.assertArrayEquals(bytes, Files.readAllBytes(folder.resolve("messages.yml")));
        assertEquals(List.of(), backups());
    }

    // ---- upgrade of a file with an older marker ----

    private static String resource(String path) throws IOException {
        try (var in = MessagesTest.class.getResourceAsStream(path)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static String jarFile() throws IOException {
        return resource("/messages.yml");
    }

    private static Map<String, String> flat(String text) throws YamlText.Broken {
        var all = new HashMap<String, String>();
        flat("", YamlText.parse(text), all);
        return all;
    }

    private static void flat(String path, Map<?, ?> section, Map<String, String> all) {
        section.forEach((key, value) -> {
            if (value instanceof Map<?, ?> inner) flat(path + key + ".", inner, all);
            else if (value instanceof String text) all.put(path + key, text);
        });
    }

    private static String edited(String text, String from, String to) {
        assertTrue(text.contains(from), from);
        return text.replace(from, to);
    }

    private List<Reason> upgrades() {
        return log.stream().filter(reason -> reason.key() == MessageKey.MIGRATE_MESSAGES_UPGRADED).toList();
    }

    @Test
    void anUneditedOldFileBecomesTheNewOne() throws IOException {
        var old = resource("/messages-100.yml");
        Files.writeString(folder.resolve("messages.yml"), old);
        var messages = started();
        assertEquals(jarFile(), Files.readString(folder.resolve("messages.yml")));
        assertEquals(1, backups().size());
        assertEquals(old, Files.readString(backups().getFirst().resolve("messages.yml")));
        assertEquals(List.of(Reason.of(MessageKey.MIGRATE_MESSAGES_UPGRADED, backups().getFirst().toString(), "0")), log);
        assertEquals("검사를 무시하고 실행 (--force)", messages.plain(MessageKey.GUI_OPT_FORCE));
        assertEquals("&f아직 결과가 없습니다.", legacy(messages.get(MessageKey.GUI_NO_RESULT)));
    }

    @Test
    void editedTextsStayAndTheRestIsNew() throws Exception {
        var old = resource("/messages-100.yml");
        old = edited(old, "    summary: '&7전체 {0}, &a켜짐 {1}&7, &c꺼짐 {2}&7, {3}/{4}쪽'\n", "    summary: '내 목록 {0}: \"x\" it''s #1'\n");
        old = edited(old, "  no-permission: '&c권한이 없습니다.'\n", "  no-permission: '&b안 돼요'\n");
        old = edited(old, "  'off': '함께 하지 않음'\n", "  'off': '안 함'\n");
        old = edited(old, "    'off': '{0} (꺼짐)'\n", "    'off': '{0} (꺼짐)'\n    extra-unknown: 'x'\n");
        Files.writeString(folder.resolve("messages.yml"), old);
        var messages = started();
        var expected = new HashMap<>(flat(jarFile()));
        expected.put("gui.list.summary", "내 목록 {0}: \"x\" it's #1");
        expected.put("error.no-permission", "&b안 돼요");
        expected.put("mode.off", "안 함");
        var written = Files.readString(folder.resolve("messages.yml"));
        assertEquals(expected, flat(written));
        assertEquals(101, YamlText.parse(written).get("messages-version"));
        assertEquals(1, upgrades().size());
        assertEquals(List.of(backups().getFirst().toString(), "3"), upgrades().getFirst().args());
        assertEquals(old, Files.readString(backups().getFirst().resolve("messages.yml")));
        assertEquals("[PlugMan] 안 돼요", plain(messages.line(MessageKey.ERROR_NO_PERMISSION)));
        assertEquals("검사를 무시하고 실행 (--force)", messages.plain(MessageKey.GUI_OPT_FORCE));
        assertEquals("플러그인 (꺼짐)", messages.plain(MessageKey.GUI_LIST_OFF, "플러그인"));
    }

    @Test
    void theMarkerOfAnOldFileMayBeAString() throws IOException {
        Files.writeString(folder.resolve("messages.yml"), "messages-version: '100'\nerror:\n  no-permission: '내 문장'\n");
        started();
        assertEquals(1, upgrades().size());
        assertEquals("messages-version: 101", Files.readString(folder.resolve("messages.yml")).lines().filter(line -> line.startsWith("messages-version")).findFirst().orElseThrow());
    }

    @Test
    void anUpgradedFileIsNotChangedAgain() throws IOException {
        Files.writeString(folder.resolve("messages.yml"), edited(resource("/messages-100.yml"), "  no-permission: '&c권한이 없습니다.'\n", "  no-permission: '&b안 돼요'\n"));
        var messages = started();
        var written = Files.readAllBytes(folder.resolve("messages.yml"));
        var backup = backups();
        log.clear();
        started();
        assertEquals(Optional.empty(), messages.reload());
        assertEquals(List.of(), log);
        assertEquals(backup, backups());
        org.junit.jupiter.api.Assertions.assertArrayEquals(written, Files.readAllBytes(folder.resolve("messages.yml")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"101", "999", "abc", "'12x'", "10.5", "true", "[1]"})
    void aMarkerThatIsNotOlderLeavesTheFile(String marker) throws IOException {
        var text = "messages-version: " + marker + "\nerror:\n  no-permission: '&b안 돼요'\n";
        Files.writeString(folder.resolve("messages.yml"), text);
        var messages = started();
        assertEquals(text, Files.readString(folder.resolve("messages.yml")));
        assertEquals(List.of(), log);
        assertEquals(List.of(), backups());
        assertEquals("[PlugMan] 안 돼요", plain(messages.line(MessageKey.ERROR_NO_PERMISSION)));
    }

    @Test
    void everyChangedDefaultListsItsOldText() throws Exception {
        var shipped = flat(resource("/messages-100.yml"));
        var now = flat(jarFile());
        var previous = YamlText.parse(resource("/kr/hirest/plugman/core/config/messages-previous.yml"));
        shipped.forEach((path, text) -> {
            if (now.containsKey(path) && !now.get(path).equals(text)) {
                assertTrue(previous.get(path) instanceof List<?> list && list.contains(text), path);
            }
        });
        previous.forEach((path, list) -> {
            assertTrue(now.containsKey(path.toString()), "no such key: " + path);
            assertFalse(((List<?>) list).contains(now.get(path.toString())), "the current default is listed: " + path);
        });
    }
}
