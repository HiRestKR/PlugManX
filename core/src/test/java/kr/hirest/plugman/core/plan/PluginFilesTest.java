package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static kr.hirest.plugman.core.plan.PlanTestKit.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginFilesTest {
    @TempDir
    Path root;
    private FakePlatform platform;
    private PluginFiles files;
    private Path plugins;
    private Path update;

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        files = new PluginFiles(platform);
        plugins = platform.pluginsDirectory();
        update = platform.updateDirectory().orElseThrow();
    }

    private static Reason reason(MessageKey key, String... args) {
        return new Reason(key, List.of(args));
    }

    private static List<String> names(List<JarFileInfo> scanned) {
        return scanned.stream().map(file -> (file.update() ? "update/" : "") + file.fileName()).toList();
    }

    private static Path garbage(Path file) throws IOException {
        return Files.writeString(file, "this is not a zip file");
    }

    private Path running(String name) {
        return platform.jar(name);
    }

    private int descriptorReads() {
        return platform.log().lines("descriptor").size();
    }

    // ---- scan ----

    @Test
    void scanListsTheTopLevelOfBothFoldersOnly() throws Exception {
        platform.install(FakePlugin.of("A"));
        platform.install(FakePlugin.of("B"));
        platform.installUpdate(FakePlugin.of("A").version("2.0"));
        Files.createDirectories(plugins.resolve("sub"));
        FakePlugin.of("Hidden").write(plugins.resolve("sub").resolve("Hidden.jar"));
        Files.createDirectory(plugins.resolve("dir.jar"));
        Files.writeString(plugins.resolve("readme.txt"), "text");
        assertEquals(List.of("A.jar", "B.jar", "update/A.jar"), names(files.scan()));
        platform.assertClean();
    }

    @Test
    void scanNeverThrowsForABrokenFileAndSaysWhy() throws Exception {
        platform.install(FakePlugin.of("A"));
        garbage(plugins.resolve("junk.jar"));
        Files.write(plugins.resolve("empty.jar"), new byte[0]);
        var scanned = files.scan();
        assertEquals(List.of("A.jar", "empty.jar", "junk.jar"), names(scanned));
        assertTrue(scanned.get(0).usable());
        for (var broken : scanned.subList(1, 3)) {
            assertEquals(java.util.Optional.empty(), broken.descriptor());
            assertEquals(reason(MessageKey.REASON_DAMAGED), broken.problem().orElseThrow());
        }
    }

    @Test
    void aJarThatNeedsANewerJavaIsKnownButNotUsable() {
        platform.install(FakePlugin.of("New").classVersion(70));
        var file = files.scan().get(0);
        assertEquals(id("New"), file.id().orElseThrow());
        assertEquals(reason(MessageKey.REASON_CLASS_VERSION, "70", "69"), file.problem().orElseThrow());
        assertTrue(!file.usable());
    }

    @Test
    void scanWorksWithoutAnUpdateFolderAndWithAMissingOne() throws Exception {
        platform.install(FakePlugin.of("A"));
        Files.delete(update);
        assertEquals(List.of("A.jar"), names(files.scan()));
        var velocity = FakePlatform.velocity(root.resolve("v"));
        velocity.install(FakePlugin.of("V"));
        assertEquals(List.of("V.jar"), names(new PluginFiles(velocity).scan()));
    }

    @Test
    void descriptorsAreReadAgainOnlyWhenTheFileChanged() throws Exception {
        platform.install(FakePlugin.of("A"));
        platform.install(FakePlugin.of("B"));
        files.scan();
        assertEquals(2, descriptorReads());
        files.scan();
        assertEquals(2, descriptorReads());
        var jar = plugins.resolve("B.jar");
        FakePlugin.of("B").version("1.1-longer").write(jar);
        Files.setLastModifiedTime(jar, FileTime.fromMillis(Files.getLastModifiedTime(jar).toMillis() + 60_000));
        var again = files.scan();
        assertEquals(3, descriptorReads());
        assertEquals("1.1-longer", again.get(1).descriptor().orElseThrow().version());
        platform.assertClean();
    }

    @Test
    void aJarThatIsInvalidForAReasonOfItsOwnKeepsTheParsersTextAndIsReadOnce() throws Exception {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var inspector = new kr.hirest.plugman.core.platform.JarInspector() {
            @Override
            public kr.hirest.plugman.core.platform.JarDescriptor descriptor(Path jar) throws IOException {
                reads.incrementAndGet();
                throw new kr.hirest.plugman.core.platform.InvalidPluginException("name is not defined");
            }

            @Override
            public List<kr.hirest.plugman.core.model.FeatureFinding> inspect(Path jar, kr.hirest.plugman.core.model.Op op,
                                                                             java.util.Optional<kr.hirest.plugman.core.model.PluginInfo> running) {
                throw new UnsupportedOperationException();
            }
        };
        var wrapped = (kr.hirest.plugman.core.platform.Platform) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[] {kr.hirest.plugman.core.platform.Platform.class}, (proxy, method, args) -> {
                if (method.getName().equals("inspector")) return inspector;
                try {
                    return method.invoke(platform, args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        Files.writeString(plugins.resolve("bad.jar"), "x");
        var own = new PluginFiles(wrapped);
        assertEquals(reason(MessageKey.REASON_BAD_DESCRIPTOR, "name is not defined"), own.scan().get(0).problem().orElseThrow());
        own.scan();
        assertEquals(1, reads.get(), "a property of the jar is cached by its stamp");
    }

    // ---- choose ----

    @Test
    void chooseTakesTheFileWhoseDescriptorHasTheName() throws Exception {
        platform.running(FakePlugin.of("A"));
        FakePlugin.of("Other").write(plugins.resolve("something.jar"));
        var found = assertInstanceOf(Choice.Found.class, files.choose(files.scan(), id("a"), running("A")));
        assertEquals("A.jar", found.file().fileName());
        assertTrue(!found.file().update());
    }

    @Test
    void chooseRefusesDuplicatesAndListsThem() {
        platform.running(FakePlugin.of("A"));
        FakePlugin.of("A").version("2.0").write(plugins.resolve("A-copy.jar"));
        var refused = assertInstanceOf(Choice.Refused.class, files.choose(files.scan(), id("A"), running("A")));
        assertEquals(reason(MessageKey.REFUSED_DUPLICATE_JAR, "A-copy.jar, A.jar"), refused.reason());
    }

    @Test
    void chooseRefusesWhenThereIsNoFile() throws Exception {
        platform.running(FakePlugin.of("A"));
        Files.delete(running("A"));
        var refused = assertInstanceOf(Choice.Refused.class, files.choose(files.scan(), id("A"), running("A")));
        assertEquals(reason(MessageKey.REFUSED_JAR_MISSING, "A"), refused.reason());
    }

    @Test
    void chooseSaysNameMismatchWhenTheRunningFileNowHoldsAnotherPlugin() {
        platform.running(FakePlugin.of("A"));
        FakePlugin.of("Other").write(running("A"));
        var refused = assertInstanceOf(Choice.Refused.class, files.choose(files.scan(), id("A"), running("A")));
        assertEquals(reason(MessageKey.REFUSED_NAME_MISMATCH, "A", "Other"), refused.reason());
    }

    @Test
    void chooseSaysInvalidWhenTheRunningFileIsBroken() throws Exception {
        platform.running(FakePlugin.of("A"));
        garbage(running("A"));
        var invalid = assertInstanceOf(Choice.Invalid.class, files.choose(files.scan(), id("A"), running("A")));
        assertEquals(reason(MessageKey.REASON_DAMAGED), invalid.problem());
        assertEquals("A.jar", invalid.file().fileName());
    }

    @Test
    void chooseSaysInvalidForAClassVersionThatIsTooNew() {
        platform.running(FakePlugin.of("A"));
        FakePlugin.of("A").classVersion(71).write(running("A"));
        var invalid = assertInstanceOf(Choice.Invalid.class, files.choose(files.scan(), id("A"), running("A")));
        assertEquals(reason(MessageKey.REASON_CLASS_VERSION, "71", "69"), invalid.problem());
    }

    // ---- choose: update folder ----

    @Test
    void anUpdateJarWinsAndIsFlagged() {
        platform.running(FakePlugin.of("A"), FakePlugin.of("B"));
        FakePlugin.of("A").version("3.0").write(update.resolve("A-3.0.jar"));
        var found = assertInstanceOf(Choice.Found.class, files.choose(files.scan(), id("A"), running("A")));
        assertTrue(found.file().update());
        assertEquals("A-3.0.jar", found.file().fileName());
        assertEquals("3.0", found.file().descriptor().orElseThrow().version());
        var other = assertInstanceOf(Choice.Found.class, files.choose(files.scan(), id("B"), running("B")));
        assertTrue(!other.file().update(), "an update jar of A does not touch B");
    }

    @Test
    void twoUpdateJarsForOnePluginAreDuplicates() {
        platform.running(FakePlugin.of("A"));
        platform.installUpdate(FakePlugin.of("A").version("2.0"));
        FakePlugin.of("A").version("2.1").write(update.resolve("A-2.1.jar"));
        var refused = assertInstanceOf(Choice.Refused.class, files.choose(files.scan(), id("A"), running("A")));
        assertEquals(reason(MessageKey.REFUSED_DUPLICATE_JAR, "A-2.1.jar, A.jar"), refused.reason());
    }

    @Test
    void aBrokenUpdateJarWithTheFileNameOfTheRunningJarIsInvalidNotIgnored() throws Exception {
        platform.running(FakePlugin.of("A"));
        garbage(update.resolve("A.jar"));
        var invalid = assertInstanceOf(Choice.Invalid.class, files.choose(files.scan(), id("A"), running("A")));
        assertTrue(invalid.file().update());
        assertEquals(reason(MessageKey.REASON_DAMAGED), invalid.problem());
    }

    @Test
    void anUpdateJarWithTheRightFileNameButAnotherPluginIsANameMismatch() {
        platform.running(FakePlugin.of("A"));
        FakePlugin.of("B").write(update.resolve("A.jar"));
        var refused = assertInstanceOf(Choice.Refused.class, files.choose(files.scan(), id("A"), running("A")));
        assertEquals(reason(MessageKey.REFUSED_NAME_MISMATCH, "A", "B"), refused.reason());
    }

    // ---- find (load) ----

    @Test
    void findLooksUpByFileNameOrByPluginName() {
        FakePlugin.of("Foo").write(plugins.resolve("renamed.jar"));
        var scanned = files.scan();
        for (var wanted : List.of("renamed.jar", "RENAMED", "plugins/renamed.jar", "C:\\x\\renamed.jar", "Foo", "foo", " Foo ")) {
            var found = assertInstanceOf(Choice.Found.class, files.find(scanned, wanted), wanted);
            assertEquals("renamed.jar", found.file().fileName(), wanted);
        }
    }

    @Test
    void findRefusesUnknownDuplicateAndBrokenFiles() throws Exception {
        FakePlugin.of("Foo").write(plugins.resolve("one.jar"));
        FakePlugin.of("Foo").version("2").write(plugins.resolve("two.jar"));
        garbage(plugins.resolve("junk.jar"));
        platform.installUpdate(FakePlugin.of("OnlyUpdate"));
        var scanned = files.scan();
        assertEquals(reason(MessageKey.REFUSED_DUPLICATE_JAR, "one.jar, two.jar"),
            assertInstanceOf(Choice.Refused.class, files.find(scanned, "Foo")).reason());
        assertEquals(reason(MessageKey.LOAD_CANNOT_FIND, "Nope"), assertInstanceOf(Choice.Refused.class, files.find(scanned, "Nope")).reason());
        assertEquals(reason(MessageKey.LOAD_CANNOT_FIND, "OnlyUpdate"),
            assertInstanceOf(Choice.Refused.class, files.find(scanned, "OnlyUpdate")).reason(), "the update folder is not for new plugins");
        assertEquals(reason(MessageKey.REASON_DAMAGED), assertInstanceOf(Choice.Invalid.class, files.find(scanned, "junk")).problem());
        assertEquals(reason(MessageKey.LOAD_CANNOT_FIND, ""), assertInstanceOf(Choice.Refused.class, files.find(scanned, "  ")).reason());
    }

    // ---- loadable names ----

    @Test
    void loadableNamesAreCachedAndNeedNoIoOnTheMainThread() throws Exception {
        platform.install(FakePlugin.of("Zeta"));
        FakePlugin.of("Alpha").write(plugins.resolve("file-name.jar"));
        garbage(plugins.resolve("junk.jar"));
        platform.installUpdate(FakePlugin.of("Updated"));
        assertEquals(List.of(), files.loadableNames(), "nothing is known before the first scan");
        files.scan();
        var reads = descriptorReads();
        var names = platform.tasks().callMain(files::loadableNames);
        assertEquals(List.of("Alpha", "junk", "Zeta"), names);
        assertEquals(reads, descriptorReads());
        files.noteLoaded(List.of(new PluginId("zeta")));
        assertEquals(List.of("Alpha", "junk"), platform.tasks().callMain(files::loadableNames));
        platform.assertClean();
    }

    @Test
    void refreshScansOnAnAsyncTask() {
        platform.install(FakePlugin.of("A"));
        files.refresh();
        assertEquals(List.of(), files.loadableNames());
        platform.tasks().runAsync();
        assertEquals(List.of("A"), files.loadableNames());
        platform.assertClean();
    }

    // ---- stamp (fingerprint part) ----

    @Test
    void aMovedUpdateJarKeepsItsStampAndAChangedOneDoesNot() throws Exception {
        platform.running(FakePlugin.of("A"));
        platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var inUpdate = assertInstanceOf(Choice.Found.class, files.choose(files.scan(), id("A"), running("A"))).file();
        assertEquals(JarStamp.of(inUpdate.path()), inUpdate.stamp());
        Files.move(inUpdate.path(), plugins.resolve("A.jar"), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertEquals(inUpdate.stamp(), JarStamp.of(plugins.resolve("A.jar")), "the folder is not part of the stamp");
        FakePlugin.of("A").version("2.0-changed").write(plugins.resolve("A.jar"));
        assertTrue(!inUpdate.stamp().equals(JarStamp.of(plugins.resolve("A.jar"))));
    }

    @Test
    void aMissingJarHasAStampThatMatchesNothingReal() {
        var stamp = JarStamp.of(plugins.resolve("Gone.jar"));
        assertEquals(new JarStamp("Gone.jar", -1, -1), stamp);
        assertEquals("Gone.jar|-1|-1", stamp.text());
    }
}
