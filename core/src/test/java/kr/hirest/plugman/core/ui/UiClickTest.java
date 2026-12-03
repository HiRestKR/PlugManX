package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CoreFixture;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.testkit.FakePlugin;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Serials, permissions, two players, idle screens, and what is kept.
 */
class UiClickTest {
    @TempDir
    Path root;
    private UiFixture x;

    @AfterEach
    void end() {
        if (x != null) {
            x.offMainAllowed = true;
            x.broken = null;
            x.f.core.close();
        }
        CoreFixture.closeAll();
    }

    private void start(FakePlugin... plugins) throws Exception {
        x = UiFixture.start(root, plugins);
    }

    @Test
    void aDoubleClickCountsOnce() throws Exception {
        start(FakePlugin.of("A"));
        x.preview("A", "끄기");
        var confirm = x.screen();
        x.ui.click(UiFixture.ONE, confirm.serial(), 0, UiInputs.NONE);
        x.ui.click(UiFixture.ONE, confirm.serial(), 0, UiInputs.NONE);
        x.ui.click(UiFixture.ONE, confirm.serial(), 1, UiInputs.NONE);
        x.f.tasks.tick();
        assertEquals("작업 중", x.title());
        x.ui.click(UiFixture.ONE, confirm.serial(), 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        x.finish();
        assertInstanceOf(ResultScreen.class, x.screen());
        assertEquals(1, x.f.results.size());
    }

    @Test
    void theSecondHalfOfADoubleClickOnCloseOpensNothing() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        var list = x.screen();
        x.press("닫기");
        x.ui.click(UiFixture.ONE, list.serial(), UiFixture.index(list, "닫기"), UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertTrue(x.closed(UiFixture.ONE));
    }

    @Test
    void anOldScreenIsAnsweredWithTheList() throws Exception {
        start(UiFixture.many(17));
        x.open();
        var old = x.screen();
        x.press("다음");
        x.press("P16");
        for (var serial : List.of(old.serial(), 1L, Long.MAX_VALUE, -5L)) {
            x.ui.click(UiFixture.ONE, serial, 0, UiInputs.NONE);
            x.f.tasks.runUntilIdle();
            assertEquals(List.of("전체 17, 켜짐 17, 꺼짐 0, 2/2쪽", "화면이 오래되어 새로 열었습니다."), UiFixture.lines(x.screen(ListScreen.class)));
        }
        for (var index : List.of(-1, 1000)) {
            x.ui.click(UiFixture.ONE, x.screen().serial(), index, UiInputs.NONE);
            x.f.tasks.runUntilIdle();
            assertTrue(x.body().contains("화면이 오래되어"), "no such button");
        }
    }

    @Test
    void anOldRunButtonRunsNothing() throws Exception {
        start(FakePlugin.of("A"));
        x.preview("A", "끄기");
        var confirm = x.screen();
        x.press("취소");
        x.f.platform.clock().advance(Duration.ofSeconds(5));
        x.ui.click(UiFixture.ONE, confirm.serial(), 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertEquals(PluginState.ENABLED, x.f.platform.state("A"));
        assertTrue(x.body().contains("화면이 오래되어"));
    }

    @Test
    void aPlayerWhoStillSeesAClickedScreenGetsANewOneLater() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        var list = x.screen();
        x.press("A");
        x.f.platform.clock().advance(UiSessions.DOUBLE_CLICK);
        x.ui.click(UiFixture.ONE, list.serial(), 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertTrue(x.body().contains("화면이 오래되어"));
    }

    @Test
    void twoPlayersDoNotMeet() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.join(UiFixture.TWO, "plugman.gui", "plugman.disable");
        x.open(UiFixture.ONE);
        x.open(UiFixture.TWO);
        x.press("A");
        x.press(UiFixture.TWO, "B", UiInputs.NONE);
        assertEquals(List.of("끄기", "뒤로"), UiFixture.labels(x.screen(UiFixture.TWO)));
        x.press("다시 불러오기");
        x.press(UiFixture.TWO, "끄기", UiInputs.NONE);
        var stolen = x.screen(UiFixture.ONE);
        assertNotEquals(stolen.serial(), x.screen(UiFixture.TWO).serial());
        x.ui.click(UiFixture.TWO, stolen.serial(), 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertEquals(List.of(), x.f.results, "the screen of somebody else is an old one");
        assertInstanceOf(ListScreen.class, x.screen(UiFixture.TWO));
        x.press(UiFixture.TWO, "B", UiInputs.NONE);
        x.press(UiFixture.TWO, "끄기", UiInputs.NONE);
        x.send(UiFixture.ONE, "실행", UiInputs.NONE);
        x.send(UiFixture.TWO, "실행", UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        x.finish();
        assertInstanceOf(ResultScreen.class, x.screen(UiFixture.ONE));
        // the first operation changed what the second one was confirmed for
        assertTrue(UiFixture.lines(x.screen(UiFixture.TWO)).getFirst().matches("껐습니다: B|상황이 바뀌어 다시 계산했습니다\\."));
    }

    @Test
    void theScreenPermissionIsLost() throws Exception {
        start(FakePlugin.of("A"));
        for (var label : List.of("새로 고침", "A", "닫기")) {
            x.join(UiFixture.ONE, "plugman.admin");
            x.open();
            x.chat.get(UiFixture.ONE).clear();
            x.join(UiFixture.ONE, "plugman.reload");
            x.press(label);
            assertTrue(x.closed(UiFixture.ONE), label);
            assertEquals("[PlugMan] 권한이 없습니다.", x.chat());
        }
        x.chat.get(UiFixture.ONE).clear();
        x.ui.click(UiFixture.ONE, 4, 4, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertTrue(x.closed(UiFixture.ONE), "a forged click opens nothing");
    }

    @Test
    void thePermissionOfAnOperationIsLost() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        x.press("A");
        x.join(UiFixture.ONE, "plugman.gui");
        x.send(UiFixture.ONE, "끄기", UiInputs.NONE);
        x.f.tasks.tick();
        assertTrue(x.body().contains("권한이 없습니다."), "nothing is planned: " + x.body());
        assertInstanceOf(ListScreen.class, x.screen());

        x.join(UiFixture.ONE, "plugman.gui", "plugman.disable", "plugman.report");
        x.preview("A", "끄기");
        x.join(UiFixture.ONE, "plugman.gui", "plugman.unload");
        x.press("실행");
        assertTrue(x.body().contains("권한이 없습니다."), x.body());
        assertEquals(PluginState.ENABLED, x.f.platform.state("A"));

        x.join(UiFixture.ONE, "plugman.gui", "plugman.report");
        x.open();
        x.press("A");
        x.join(UiFixture.ONE, "plugman.gui");
        x.press("마지막 결과");
        assertTrue(x.body().contains("권한이 없습니다."), x.body());

        x.join(UiFixture.ONE, "plugman.gui", "plugman.disable");
        x.open();
        x.press("A");
        x.send(UiFixture.ONE, "끄기", UiInputs.NONE);
        x.f.tasks.tick();
        x.join(UiFixture.ONE, "plugman.gui");
        x.f.tasks.runUntilIdle();
        assertTrue(x.body().contains("권한이 없습니다."), "lost while planning: " + x.body());
        assertEquals(List.of(), x.f.results);
    }

    @Test
    void whoeverLeftSeesNothing() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        x.press("A");
        x.send(UiFixture.ONE, "다시 불러오기", UiInputs.NONE);
        x.f.tasks.tick();
        var shown = x.screen();
        x.online.remove(UiFixture.ONE);
        x.ui.quit(UiFixture.ONE);
        x.f.tasks.runUntilIdle();
        assertEquals(shown, x.screen(), "nothing new");
        x.ui.click(UiFixture.ONE, shown.serial(), 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertEquals(shown, x.screen());
    }

    @Test
    void anIdleScreenIsClosed() throws Exception {
        start(FakePlugin.of("A"));
        x.join(UiFixture.TWO, "plugman.gui");
        x.open();
        x.open(UiFixture.TWO);
        x.f.tasks.advance(Duration.ofMinutes(10));
        x.press(UiFixture.TWO, "새로 고침", UiInputs.NONE);
        x.f.tasks.advance(Duration.ofMinutes(5).plusSeconds(5));
        assertTrue(x.closed(UiFixture.ONE));
        assertFalse(x.closed(UiFixture.TWO));
        assertEquals("[PlugMan] 화면을 닫았습니다. /plugman gui로 다시 여세요.", x.chat());
        x.f.tasks.advance(Duration.ofMinutes(11));
        assertTrue(x.closed(UiFixture.TWO));
        x.open();
        x.press("A");
        assertInstanceOf(DetailScreen.class, x.screen());
    }

    @Test
    void aBrokenClickIsAnsweredByClosing() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        var screen = x.screen();
        x.broken = new IllegalStateException("broken");
        x.press("A");
        assertTrue(x.closed(UiFixture.ONE));
        x.broken = null;
        x.f.platform.clock().advance(Duration.ofSeconds(5));
        x.ui.click(UiFixture.ONE, screen.serial(), 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertInstanceOf(ListScreen.class, x.screen());
        x.f.tasks.rejecting(true);
        x.ui.click(UiFixture.ONE, x.screen().serial(), 0, UiInputs.NONE);
        assertTrue(x.closed(UiFixture.ONE), "no task is taken");
        x.f.tasks.rejecting(false);
    }

    @Test
    void aClickThatNothingAnswersClosesTheScreen() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        var sessions = (UiSessions) UiFixture.field(UiFixture.field(x.ui, "desk"), "sessions");
        var text = Component.text("text");
        var orphan = new NoticeScreen(sessions.next(), text, List.of(text), UiButton.of(text, new UiAction.Result("", "")));
        sessions.put(UiFixture.ONE, orphan, 0, "");
        x.ui.click(UiFixture.ONE, orphan.serial(), 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertTrue(x.closed(UiFixture.ONE));
    }

    @Test
    void onlyOneClickWaitsForTheMainThread() throws Exception {
        start(FakePlugin.of("A"));
        for (var i = 0; i < 50; i++) x.ui.click(UiFixture.ONE, i, 0, UiInputs.NONE);
        assertEquals(1, x.f.tasks.mainQueued());
        x.f.tasks.runUntilIdle();
        assertInstanceOf(ListScreen.class, x.screen());
    }

    @Test
    void serialsOfAnEndedPlugManXNeverFit() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        x.f.platform.clock().advance(Duration.ofSeconds(1));
        var later = new UiSessions(x.f.platform.clock());
        assertTrue(later.next() > x.screen().serial());
    }

    @Test
    void nothingForeignIsKept() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.preview("A", "다시 불러오기");
        x.press("실행");
        x.finish();
        assertFalse(x.actors.isEmpty());
        for (var actor : List.copyOf(x.actors)) assertTrue(cleared(actor), "a player is kept");
        x.preview("B", "다시 불러오기");
        var desk = UiFixture.field(x.ui, "desk");
        var runs = (Map<?, ?>) UiFixture.field(UiFixture.field(x.ui, "runs"), "runs");
        assertTrue(runs.isEmpty());
        var sessions = UiFixture.field(UiFixture.field(desk, "sessions"), "sessions");
        walk(sessions, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean cleared(WeakReference<?> reference) throws InterruptedException {
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && reference.get() != null; ) {
            System.gc();
            Thread.sleep(20);
        }
        return reference.get() == null;
    }

    /**
     * Everything a session reaches is JDK data, a text, or a record of the model and the screens.
     */
    private static void walk(Object value, Set<Object> seen) throws Exception {
        if (value == null || !seen.add(value)) return;
        var type = value.getClass();
        assertFalse(type.isHidden() || value instanceof Class || value instanceof ClassLoader || value instanceof PluginInfo, type.getName());
        if (value instanceof Map<?, ?> map) {
            walk(List.copyOf(map.keySet()), seen);
            walk(List.copyOf(map.values()), seen);
        } else if (value instanceof Collection<?> all) {
            for (var one : all) walk(one, seen);
        } else if (value instanceof Optional<?> optional) {
            walk(optional.orElse(null), seen);
        } else if (type.getName().startsWith("kr.hirest.plugman.core.")) {
            assertTrue(type.isEnum() || type.isRecord() && (type.getName().contains(".ui.") || type.getName().contains(".model.")), type.getName());
            if (type.isEnum()) return;
            for (var part : type.getDeclaredFields()) {
                if (Modifier.isStatic(part.getModifiers()) || part.getType().isPrimitive()) continue;
                part.setAccessible(true);
                walk(part.get(value), seen);
            }
        } else {
            assertTrue(value instanceof Path || type.getName().matches("(java\\.(lang|util|time)|net\\.kyori\\.adventure\\.text)\\..*"), type.getName());
        }
    }
}
