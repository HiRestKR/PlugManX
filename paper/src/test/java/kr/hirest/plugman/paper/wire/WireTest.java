package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.command.HelpSurface;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.engine.EngineProblem;
import kr.hirest.plugman.paper.leak.HolderText;
import kr.hirest.plugman.paper.link.ClassIndex;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.help.GenericCommandHelpTopic;
import org.bukkit.help.HelpTopic;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WireTest {
    @TempDir
    Path folder;

    private final List<Runnable> async = new ArrayList<>();
    private boolean refuse;
    private final Tasks tasks = new Tasks() {
        @Override
        public void main(Runnable r) {
            throw new AssertionError();
        }

        @Override
        public void async(Runnable r) {
            if (refuse) throw new IllegalStateException("disabled");
            async.add(r);
        }

        @Override
        public void asyncLater(Duration d, Runnable r) {
            throw new AssertionError();
        }

        @Override
        public boolean onMain() {
            return true;
        }
    };

    @AfterEach
    void noCatalogue() {
        HolderText.catalogue(null);
    }

    private Path jar(String name, String... classes) throws IOException {
        var file = folder.resolve(name);
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var type : classes) {
                zip.putNextEntry(new ZipEntry(type));
                zip.write(1);
            }
        }
        return file;
    }

    // ---- class names ----

    @Test
    void theJarsOwnNamesAreKeptApartFromTheLibraries() throws Exception {
        var all = new ClassIndex();
        var indexes = new NameIndexes(all, tasks);
        var id = new PluginId("A");
        var library = jar("lib.jar", "lib/L.class");
        try (var jar = new JarFile(jar("a.jar", "a/A.class").toFile()); var libraries = new URLClassLoader(new URL[]{library.toUri().toURL()})) {
            indexes.loaded(id, jar, List.of("a.A", "a.B"), List.of(getClass().getClassLoader(), libraries));
            assertEquals(List.of(), List.copyOf(indexes.names(id)), "not yet known, and nobody waits");
            assertFalse(all.pending(id).isDone());
            async.removeFirst().run();
            assertEquals(List.of("a.A", "a.B"), List.copyOf(indexes.names(id)));
            var names = new ArrayList<String>();
            all.names(id).orElseThrow().forEach(names::add);
            assertEquals(List.of("a.A", "a.B", "lib.L"), names);
            indexes.running(id, jar, List.of(getClass().getClassLoader()));
            async.removeFirst().run();
            assertEquals(List.of("a.A"), List.copyOf(indexes.names(id)), "what the loader has open");
        }
        indexes.dropped(id);
        assertEquals(List.of(), List.copyOf(indexes.names(id)));
        assertTrue(all.names(id).isEmpty());
    }

    /** The library is looked at by the capture, not by the caller: it may be gone by then, or come later. */
    @Test
    void librariesAreLookedAtOffTheMainThread() throws Exception {
        var all = new ClassIndex();
        var indexes = new NameIndexes(all, tasks);
        var id = new PluginId("A");
        var late = folder.resolve("late.jar");
        try (var libraries = new URLClassLoader(new URL[]{late.toUri().toURL()})) {
            indexes.loaded(id, null, List.of("a.A"), List.of(getClass().getClassLoader(), libraries));
            jar("late.jar", "lib/L.class");
            async.removeFirst().run();
        }
        assertTrue(all.complete(id), "the main thread took the size of a file that was not there");
    }

    @Test
    void aCaptureOfAVersionThatIsGoneBringsNothingBackAndARefusedOneEnds() throws Exception {
        var all = new ClassIndex();
        var indexes = new NameIndexes(all, tasks);
        var id = new PluginId("A");
        indexes.loaded(id, null, List.of("a.Old"), List.of(getClass().getClassLoader()));
        indexes.dropped(id);
        async.removeFirst().run();
        assertEquals(List.of(), List.copyOf(indexes.names(id)));
        refuse = true;
        indexes.loaded(id, null, List.of("a.New"), List.of(getClass().getClassLoader()));
        assertTrue(all.pending(id).isDone(), "nobody waits for it");
    }

    // ---- loaders ----

    private Plugin plugin(String name, ClassLoader loader) {
        var plain = FakePlugins.plugin(name);
        return (Plugin) Proxy.newProxyInstance(loader, new Class<?>[]{Plugin.class}, (proxy, method, args) -> method.invoke(plain, args));
    }

    @Test
    void loadersAndTheirChildrenAreFoundWeaklyAndByTheParentChain() throws Exception {
        var mine = new Child(getClass().getClassLoader());
        var other = new Child(getClass().getClassLoader());
        var child = new Child(new Child(mine));
        var loaders = new PluginLoaders();
        loaders.refresh(List.of(plugin("Mine", mine), plugin("Other", other)),
            java.util.Arrays.asList(object(child), object(child), object(mine), "jdk", null, object(new Child(getClass().getClassLoader()))));
        assertSame(mine, loaders.loader(new PluginId("mine")).orElseThrow());
        assertEquals(List.of(child), List.copyOf(loaders.extra(new PluginId("Mine"))));
        assertEquals(List.of(), List.copyOf(loaders.extra(new PluginId("Other"))));
        assertTrue(loaders.loader(new PluginId("Gone")).isEmpty());
        assertEquals(Set.of(mine, other), loaders.all());
        loaders.refresh(List.of(), List.of());
        assertTrue(loaders.loader(new PluginId("Mine")).isEmpty());
    }

    /** Defines proxies, so objects of it have a class of their own. */
    private static final class Child extends ClassLoader {
        Child(ClassLoader parent) {
            super(parent);
        }
    }

    /** A proxy class is defined by the loader it is made with. */
    private static Object object(ClassLoader loader) {
        return new OwnClass(loader).make();
    }

    private record OwnClass(ClassLoader loader) {
        Object make() {
            return Proxy.newProxyInstance(loader, new Class<?>[]{Runnable.class}, (proxy, method, args) -> null);
        }
    }

    // ---- worlds ----

    @Test
    void aPluginThatGeneratesALoadedWorldIsAFinding() {
        var loader = new Child(getClass().getClassLoader());
        var generator = new GeneratorLoader().generator();
        var owner = plugin("Gen", generator.getClass().getClassLoader());
        var worlds = new WorldFindings();
        worlds.refresh(List.of(owner, plugin("Other", loader)), List.of(world("b", generator), world("a", generator), world("plain", null)));
        var found = worlds.of(info("Gen"));
        assertEquals(1, found.size());
        assertEquals(Feature.WORLD_GENERATOR, found.getFirst().feature());
        assertEquals(Support.FORCE_ONLY, found.getFirst().support());
        assertEquals("a, b", found.getFirst().evidence());
        assertEquals(List.of(), worlds.of(info("Other")));
    }

    public static final class Generator extends ChunkGenerator {
    }

    /** Defines the generator class itself and proxies for a plugin of the same loader. */
    private static final class GeneratorLoader extends ClassLoader {
        GeneratorLoader() {
            super(WireTest.class.getClassLoader());
        }

        ChunkGenerator generator() {
            try (var in = WireTest.class.getResourceAsStream("WireTest$Generator.class")) {
                var bytes = in.readAllBytes();
                return (ChunkGenerator) defineClass(Generator.class.getName(), bytes, 0, bytes.length).getDeclaredConstructor().newInstance();
            } catch (IOException | ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
    }

    private static World world(String name, ChunkGenerator generator) {
        return (World) Proxy.newProxyInstance(WireTest.class.getClassLoader(), new Class<?>[]{World.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> name;
            case "getGenerator" -> generator;
            case "getBiomeProvider" -> null;
            default -> throw new UnsupportedOperationException(method.toString());
        });
    }

    private static kr.hirest.plugman.core.model.PluginInfo info(String name) {
        return new kr.hirest.plugman.core.model.PluginInfo(new PluginId(name), "1", kr.hirest.plugman.core.model.PluginKind.PAPER,
            kr.hirest.plugman.core.model.PluginState.ENABLED, false, List.of(), "", Path.of("x.jar"), Set.of(), Set.of(), Set.of(), Set.of(), List.of());
    }

    // ---- help ----

    private static final class Topic extends HelpTopic {
        Topic(String name) {
            this.name = name;
        }

        @Override
        public boolean canSee(org.bukkit.command.CommandSender sender) {
            return true;
        }
    }

    @Test
    void topicsMadeInCodeComeBackWhereTheServerMadeNone() {
        var topics = new TreeMap<String, HelpTopic>();
        var help = (HelpSurface) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{HelpSurface.class}, (proxy, method, args) -> switch (method.getName()) {
            case "topics" -> topics;
            case "lock" -> topics;
            case "add" -> topics.put(((HelpTopic) args[0]).getName(), (HelpTopic) args[0]);
            default -> throw new UnsupportedOperationException(method.toString());
        });
        var keeper = new HelpTopicKeeper(help);
        var custom = new Topic("Guide");
        var replaced = new Topic("Index");
        topics.put("Guide", custom);
        topics.put("Index", replaced);
        topics.put("/x", new GenericCommandHelpTopic(new Command("x") {
            @Override
            public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
                return true;
            }
        }));
        var snapshot = keeper.snapshot();
        topics.clear();
        var made = new Topic("Index");
        topics.put("Index", made);
        keeper.restore(snapshot);
        keeper.restore(snapshot);
        assertSame(custom, topics.get("Guide"));
        assertSame(made, topics.get("Index"), "what the server made again stays");
        assertEquals(Set.of("Guide", "Index"), topics.keySet(), "command topics are the server's");
        assertThrows(IllegalArgumentException.class, () -> keeper.restore("x"));
    }

    // ---- reload ----

    @Test
    void aReloadThatMovedALabelSendsTheCommandsOnceMore() {
        for (var moved : List.of(true, false)) {
            var sent = new int[1];
            new ReloadListener(() -> moved, () -> sent[0]++).reloaded();
            assertEquals(moved ? 1 : 0, sent[0]);
        }
    }

    // ---- texts ----

    @Test
    void textsComeFromTheCatalogueWhereItFitsAndElseAreBuiltIn() {
        var texts = new CatalogueTexts(reason -> reason.key().path() + reason.args());
        for (var problem : EngineProblem.values()) {
            var args = java.util.Collections.nCopies(slots(problem.english(List.of("%1", "%2", "%3", "%4"))), "main class");
            var text = texts.engine().apply(problem, args);
            var known = MessageKey.byPath("engine." + problem.id());
            if (known.isEmpty()) assertEquals(problem.english(args), text);
            else assertTrue(text.startsWith("engine." + problem.id() + "["), "the key takes other arguments: " + text);
        }
        for (var problem : DataProblem.values()) {
            var args = java.util.Collections.nCopies(slots(problem.english(List.of("%1", "%2", "%3", "%4"))), "x");
            var known = MessageKey.byPath("engine." + problem.id());
            var text = texts.data().apply(problem, args);
            if (known.isEmpty()) assertEquals(problem.english(args), text);
            else assertTrue(text.startsWith("engine." + problem.id() + "["), "the key takes other arguments: " + text);
        }
        var role = texts.engine().apply(EngineProblem.MISSING_CLASS, List.of("main class", "tp.Main"));
        assertEquals(MessageKey.byPath("engine.role.main-class").isPresent(), role.contains("engine.role.main-class"), role);
    }

    private static int slots(String text) {
        var n = 0;
        for (var i = 1; i <= 4; i++) if (text.contains("%" + i)) n = i;
        return n;
    }

    @Test
    void holderTextsSplitTheirArgumentsBetweenBothParts() {
        var asked = new ArrayList<String>();
        HolderText.catalogue((text, where, args) -> {
            asked.add(text + " " + where + " " + args);
            return where ? null : "from the catalogue";
        });
        var holder = HolderText.NETTY.holder(true, "Steve", "handler", "tp.H");
        assertEquals("netty handler of Steve", holder.where(), "null means the built-in text");
        assertEquals("from the catalogue", holder.detail());
        assertEquals(List.of("NETTY true [Steve]", "NETTY false [handler, tp.H]"), asked);
        asked.clear();
        assertEquals("from the catalogue", HolderText.PART_LISTENER.text("tp.L"));
        HolderText.THREAD_CONTEXT.holder(true, "T");
        assertEquals(List.of("PART_LISTENER false [tp.L]", "THREAD_CONTEXT true [T]", "THREAD_CONTEXT false []"), asked);
    }

    @Test
    void everyHolderTextFitsItsKeyIfThereIsOne() {
        var texts = new HolderTexts(reason -> "key " + reason.key().path());
        var missing = new ArrayList<String>();
        HolderText.catalogue((text, where, args) -> {
            var found = texts.text(text, where, args);
            if (found == null) missing.add(text + " " + where + " " + args.size());
            return found;
        });
        for (var text : HolderText.values()) {
            var args = java.util.Collections.nCopies(Math.max(8, text.argumentNames().size()), "x").toArray();
            if (text.fragment()) text.text(args);
            else text.holder(true, args);
        }
        var catalogued = java.util.Arrays.stream(MessageKey.values()).anyMatch(key -> key.name().startsWith("HOLDER_"));
        if (catalogued) assertEquals(List.of(), missing);
        assertNull(texts.text(HolderText.NETTY, true, List.of("a", "b", "c", "d")), "a key with other arguments is not used");
    }

}
