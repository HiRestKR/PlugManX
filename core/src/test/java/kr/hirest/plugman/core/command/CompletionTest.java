package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompletionTest {
    @TempDir
    Path root;

    @org.junit.jupiter.api.AfterEach
    void closeCores() {
        CoreFixture.closeAll();
    }

    private CoreFixture f;
    private final TestActor admin = TestActor.admin();

    @BeforeEach
    void setUp() {
        f = CoreFixture.server(root, FakePlugin.of("Alpha").commands("alpha", "x:alpha"), FakePlugin.of("My Own Plugin"),
            FakePlugin.of("My Other"), FakePlugin.of("Guard"));
        f.platform.disabled(FakePlugin.of("Dead")).protect("Guard");
        f.platform.install(FakePlugin.of("Fresh"));
        f.start();
    }

    @AfterEach
    void clean() {
        f.platform.assertClean();
    }

    @Test
    void firstWordIsWhatTheActorMayRun() {
        assertEquals(List.of("reload", "reloadconfig", "reloadmode"), f.suggest(admin, "RELOAD"));
        assertEquals(List.of("info", "list"), f.suggest(TestActor.with("plugman.info", "plugman.list"), ""));
        assertEquals(List.of(), f.suggest(TestActor.with(), ""));
        assertEquals(Sub.values().length, f.suggest(admin).size());
    }

    @Test
    void guiAndDataAreOffered_onlyWhereTheyExist(@TempDir Path other) {
        assertEquals(List.of("gui"), f.suggest(admin, "gui"));
        assertEquals(List.of("--data", "--force"), f.suggest(admin, "reload", "Alpha", "-"));
        var v = CoreFixture.velocity(other, FakePlugin.of("P")).start();
        assertEquals(List.of(), v.suggest(admin, "gui"));
        assertEquals(List.of("--force"), v.suggest(admin, "reload", "P", "-"));
    }

    @Test
    void pluginsByState() {
        assertEquals(List.of("all", "Dead"), f.suggest(admin, "enable", ""));
        assertEquals(List.of("all", "Alpha", "My"), f.suggest(admin, "disable", ""));
        assertEquals(List.of("all", "Alpha", "Dead", "My"), f.suggest(admin, "reload", ""));
        assertEquals(List.of("Alpha", "Dead", "My"), f.suggest(admin, "unload", ""));
        assertEquals(List.of("Alpha", "Dead", "Guard", "My"), f.suggest(admin, "info", ""));
        assertEquals(List.of("Fresh"), f.suggest(admin, "load", ""));
        assertEquals(List.of("alpha"), f.suggest(admin, "lookup", ""));
        assertEquals(List.of("ALL", "LINKED", "OFF", "REQUIRED_ONLY"), f.suggest(admin, "reloadmode", ""));
        assertEquals(List.of("last", "leaks"), f.suggest(admin, "report", "l"));
        assertEquals(List.of("-v"), f.suggest(admin, "list", ""));
    }

    @Test
    void allNeedsItsPermission() {
        assertFalse(f.suggest(TestActor.with("plugman.reload"), "reload", "").contains("all"));
        assertTrue(f.suggest(TestActor.with("plugman.reload", "plugman.reload.all"), "reload", "").contains("all"));
        assertEquals(List.of(), f.suggest(TestActor.with("plugman.reload.all"), "reload", ""));
        assertTrue(f.suggest(TestActor.with("plugman.check", "plugman.check.all"), "check", "a").contains("all"));
    }

    @Test
    void namesWithSpacesComeWordByWord() {
        assertEquals(List.of("--data", "--force", "Other", "Own"), f.suggest(admin, "reload", "my", ""));
        assertEquals(List.of("Own"), f.suggest(admin, "reload", "--force", "My", "ow"));
        assertEquals(List.of("--data", "Plugin"), f.suggest(admin, "reload", "My", "--force", "Own", ""));
    }

    @Test
    void dryrunOffersOperationsThenTheirPlugins() {
        assertEquals(List.of("all", "Alpha"), f.suggest(admin, "dryrun", "a"));
        assertEquals(List.of("enable"), f.suggest(admin, "dryrun", "en"));
        assertTrue(f.suggest(admin, "dryrun", "enable", "").containsAll(List.of("Dead", "all")));
        assertTrue(f.suggest(admin, "dryrun", "load", "").contains("Fresh"));
        assertFalse(f.suggest(admin, "dryrun", "unload", "").contains("all"));
    }

    @Test
    void aSnapshotServesForASecondAndNothingRunsOnTheCaller() {
        f.suggest(admin, "info", "");
        f.platform.running(FakePlugin.of("Later"));
        assertFalse(f.core.router().suggest(admin, new String[]{"info", ""}).contains("Later"));
        assertEquals(0, f.tasks.mainQueued());
        f.platform.clock().advance(Duration.ofSeconds(1));
        for (var i = 0; i < 5; i++) assertFalse(f.core.router().suggest(admin, new String[]{"info", ""}).contains("Later"));
        assertEquals(1, f.tasks.mainQueued());
        f.tasks.runUntilIdle();
        assertTrue(f.core.router().suggest(admin, new String[]{"info", ""}).contains("Later"));
    }

    @Test
    void theFirstCallKnowsTheSubcommands() {
        assertEquals(List.of("info"), f.core.router().suggest(admin, new String[]{"inf"}));
        assertEquals(List.of(), f.core.router().suggest(admin, new String[]{"nothing", ""}));
    }
}
