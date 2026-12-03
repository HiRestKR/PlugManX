package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandRouterTest {
    private static final String DENIED = "[PlugMan] 권한이 없습니다.";
    private static final Map<Sub, String> COMMANDS = Arrays.stream(Sub.values()).collect(Collectors.toMap(sub -> sub, sub -> switch (sub.words()) {
        case NONE, OPTIONAL -> sub.word();
        case COMMAND -> "lookup a";
        case PLUGIN, PLUGIN_OR_ALL, FILE, DRYRUN -> sub.word() + " A";
    }));
    @TempDir
    Path root;

    @org.junit.jupiter.api.AfterEach
    void closeCores() {
        CoreFixture.closeAll();
    }

    private CoreFixture f;

    @BeforeEach
    void setUp() {
        f = CoreFixture.server(root, FakePlugin.of("A").commands("a")).start();
    }

    @AfterEach
    void clean() {
        f.platform.assertClean();
    }

    @Test
    void permissionMatrix() {
        COMMANDS.forEach((sub, command) -> {
            assertEquals(DENIED, f.ask(TestActor.with(), command), command);
            var others = EnumSet.complementOf(EnumSet.of(sub)).stream().map(Sub::permission).toArray(String[]::new);
            assertEquals(DENIED, f.ask(TestActor.with(others), command), command);
            for (var actor : List.of(TestActor.with(sub.permission()), TestActor.admin(), TestActor.console())) {
                var answer = f.ask(actor, command);
                assertFalse(answer.isEmpty() && sub != Sub.GUI || answer.contains(DENIED), command + ": " + answer);
            }
        });
        assertEquals(DENIED, f.ask(TestActor.with(), ""));
    }

    @Test
    void allNeedsBothPermissions() {
        for (var sub : Sub.values()) {
            if (sub.allPermission().isEmpty()) continue;
            for (var word : List.of("all", "*", "ALL")) {
                var command = sub.word() + " " + word;
                assertEquals(DENIED, f.ask(TestActor.with(sub.permission()), command), command);
                assertEquals(DENIED, f.ask(TestActor.with(sub.allPermission().get()), command), command);
                for (var actor : List.of(TestActor.with(sub.permission(), sub.allPermission().get()), TestActor.admin(), TestActor.console()))
                    assertFalse(f.ask(actor, command).contains(DENIED), command);
            }
        }
    }

    @Test
    void everyCommandHasUnknownFlagsAndEveryOneNeedsItsName() {
        for (var sub : Sub.values()) {
            assertTrue(f.ask(sub.word() + " x --nope").contains("없는 옵션입니다: --nope"), sub.word());
            var bare = f.ask(TestActor.console(), sub.word());
            assertEquals(sub.words() != Sub.Words.NONE && sub.words() != Sub.Words.OPTIONAL, bare.contains("적으세요."), sub.word());
        }
    }

    @Test
    void rootIsForWhoeverMayUseHelp() {
        assertFalse(CommandRouter.canUse(TestActor.with("plugman.reload")));
        assertTrue(CommandRouter.canUse(TestActor.with("plugman.help")));
        assertTrue(CommandRouter.canUse(TestActor.admin()));
        assertTrue(CommandRouter.canUse(TestActor.console()));
    }

    @Test
    void unknownWordsAndFlags() {
        assertEquals("[PlugMan] 없는 명령입니다: foo", f.ask("foo"));
        assertTrue(f.ask("list extra").startsWith("[PlugMan] 없는 명령입니다: extra\n[PlugMan] 사용법: /plugman list"));
        assertTrue(f.ask("list --wide").startsWith("[PlugMan] 없는 옵션입니다: --wide\n[PlugMan] 사용법: "));
        assertTrue(f.ask("info A --force").startsWith("[PlugMan] 없는 옵션입니다: --force"));
        assertTrue(f.ask("info").startsWith("[PlugMan] 플러그인 이름을 적으세요.\n[PlugMan] 사용법: /plugman info"));
        assertTrue(f.ask("LIST -V").contains("A (1.0)"));
    }

    @Test
    void aBrokenServerCallIsAnsweredAndLogged() {
        f.core.router().execute(TestActor.admin(), "plugman", new String[]{"list"});
        var real = f.platform;
        var broken = (kr.hirest.plugman.core.platform.Platform) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{kr.hirest.plugman.core.platform.Platform.class}, (proxy, method, args) -> {
                if (method.getName().equals("plugins")) throw new IllegalStateException("list is gone");
                return method.invoke(real, args);
            });
        CoreFixture.closeAll();
        f.startOn(broken);
        assertTrue(f.core.ready() != null);
        assertEquals("[PlugMan] 내부 오류가 났습니다. 콘솔을 확인하세요. (IllegalStateException: list is gone)", f.ask("list"));
        assertTrue(f.core.ready().isDone(), "a start step that fails must not block the operations for good");
    }

    @Test
    void anActorThatLeftBreaksNothing() {
        var actor = TestActor.admin();
        f.run(actor, "list");
        actor.leave();
        f.tasks.runUntilIdle();
        f.run(actor, "help");
        assertEquals(2, actor.refused(), "one line per command is tried");
    }

    @Test
    void noActorIsKept() throws Exception {
        var actor = new Object() {
            TestActor value = TestActor.admin();
        };
        for (var command : COMMANDS.values()) f.run(actor.value, command);
        f.run(actor.value, "report leaks");
        f.core.router().suggest(actor.value, new String[]{"info", ""});
        f.tasks.runUntilIdle();
        var reference = new WeakReference<>(actor.value);
        actor.value = null;
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && reference.get() != null; ) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(reference.get());
    }

    @Test
    void afterCloseEveryCommandSaysStopping() throws Exception {
        f.tasks.callMain(() -> {
            f.core.close();
            f.core.close();
            return null;
        });
        assertEquals("[PlugMan] 서버가 종료되는 중입니다.", f.ask("list"));
        assertEquals("[PlugMan] 서버가 종료되는 중입니다.", f.ask(""));
        assertEquals(List.of(), f.core.router().suggest(TestActor.admin(), new String[]{""}));
    }
}
