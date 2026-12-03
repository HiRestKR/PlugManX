package kr.hirest.plugman.paper.api;

import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plugins that were compiled against the API of PlugManX 3.2.1 keep working. The two sources of that API are in
 * {@code src/test/resources/api321}, taken from {@code upstream/master} (plugman-bukkit, package
 * bukkit.com.rylinaux.plugman.api) with four mechanical changes so that they compile without an annotation processor and without the 3.2.1 main
 * class: the processor import and the {@code @UtilityClass} annotation are deleted, the {@code PlugManBukkit.getInstance() == null}
 * test becomes {@code false} (it is a runtime test and does not change a signature), and the inner class DummyUnload becomes
 * static (what that processor does). They are compiled here to class files; then a small client is compiled against those classes and
 * run against the classes of this build.
 */
class ApiCompatTest {
    private static final String CLIENT = """
        package compat;

        import bukkit.com.rylinaux.plugman.api.GentleUnload;
        import bukkit.com.rylinaux.plugman.api.PlugManAPI;
        import java.util.ArrayList;
        import java.util.List;
        import java.util.Map;
        import java.util.function.BiFunction;
        import org.bukkit.plugin.Plugin;

        public final class Client implements BiFunction<Plugin, Plugin, List<Object>> {
            @Override
            public List<Object> apply(Plugin plugin, Plugin other) {
                List<Object> out = new ArrayList<>();
                out.add(PlugManAPI.pleaseAddMeToGentleUnload(null, () -> true));
                out.add(PlugManAPI.pleaseAddMeToGentleUnload(plugin, null));
                out.add(PlugManAPI.pleaseAddMeToGentleUnload(plugin, () -> true));
                out.add(PlugManAPI.pleaseAddMeToGentleUnload(plugin, () -> true));
                Map<Plugin, GentleUnload> copy = PlugManAPI.getGentleUnloads();
                out.add(copy.size());
                copy.clear();
                out.add(PlugManAPI.getGentleUnloads().size());
                out.add(PlugManAPI.getGentleUnloads().get(plugin).askingForGentleUnload());
                out.add(PlugManAPI.iDoNotWantToBeUnOrReloaded((Plugin) null));
                out.add(PlugManAPI.iDoNotWantToBeUnOrReloaded(other));
                out.add(PlugManAPI.getGentleUnloads().get(other).askingForGentleUnload());
                return out;
            }
        }
        """;

    @TempDir
    static Path work;
    static Path old;
    static Path client;

    @BeforeAll
    static void compile() throws IOException {
        old = Files.createDirectory(work.resolve("old"));
        client = Files.createDirectory(work.resolve("client"));
        var sources = new ArrayList<JavaFileObject>();
        for (var name : List.of("PlugManAPI", "GentleUnload")) sources.add(source(name, read("/api321/" + name + ".java.txt")));
        javac(old, System.getProperty("java.class.path"), sources);
        javac(client, old + java.io.File.pathSeparator + System.getProperty("java.class.path"), List.of(source("compat.Client", CLIENT)));
    }

    @AfterEach
    void reset() {
        PlugManBridge.setOn(false);
        PlugManBridge.retainOnly(List.of());
    }

    private static String read(String resource) throws IOException {
        try (var in = ApiCompatTest.class.getResourceAsStream(resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static JavaFileObject source(String name, String text) {
        var path = name.contains(".") ? name.replace('.', '/') : "bukkit/com/rylinaux/plugman/api/" + name;
        return new SimpleJavaFileObject(URI.create("string:///" + path + ".java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        };
    }

    private static void javac(Path out, String classpath, List<JavaFileObject> sources) throws IOException {
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var options = List.of("-d", out.toString(), "-classpath", classpath, "-proc:none");
        if (!ToolProvider.getSystemJavaCompiler().getTask(null, null, diagnostics, options, null, sources).call())
            throw new IOException("does not compile: " + diagnostics.getDiagnostics().stream().map(Diagnostic::toString).toList());
    }

    /** Loads the 3.2.1 classes themselves, apart from the ones of this build. */
    private static final class OldLoader extends URLClassLoader {
        OldLoader() throws IOException {
            super(new URL[]{old.toUri().toURL()}, ApiCompatTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("bukkit.com.rylinaux.plugman.api.")) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                var loaded = findLoadedClass(name);
                return loaded != null ? loaded : findClass(name);
            }
        }
    }

    private static boolean visible(int modifiers) {
        return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
    }

    @Test
    void everyPublicAndProtectedMemberOf321StillExistsWithTheSameDescriptor() throws Exception {
        try (var loader = new OldLoader()) {
            for (var name : List.of("PlugManAPI", "GentleUnload")) {
                var then = loader.loadClass("bukkit.com.rylinaux.plugman.api." + name);
                var now = Class.forName("bukkit.com.rylinaux.plugman.api." + name);
                assertTrue(then != now, "the old classes are loaded apart");
                var available = new TreeSet<String>();
                for (var method : now.getDeclaredMethods()) available.add(method.toGenericString());
                var missing = new ArrayList<String>();
                for (var method : then.getDeclaredMethods()) {
                    if (visible(method.getModifiers()) && !available.contains(method.toGenericString())) missing.add(method.toGenericString());
                }
                assertEquals(List.of(), missing, name);
                for (var field : then.getDeclaredFields()) {
                    if (visible(field.getModifiers())) assertEquals(field.toGenericString(), now.getDeclaredField(field.getName()).toGenericString());
                }
                assertEquals(Modifier.isInterface(then.getModifiers()), Modifier.isInterface(now.getModifiers()), name);
                assertTrue(Modifier.isPublic(now.getModifiers()), name);
            }
            var utility = Class.forName("bukkit.com.rylinaux.plugman.api.PlugManAPI");
            assertTrue(Modifier.isFinal(utility.getModifiers()), "a utility class is final, as in 3.2.1");
            for (var constructor : utility.getDeclaredConstructors()) assertTrue(Modifier.isPrivate(constructor.getModifiers()));
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void aClassCompiledAgainst321RunsAgainstThisBuild() throws Exception {
        try (var loader = new URLClassLoader(new URL[]{client.toUri().toURL()}, ApiCompatTest.class.getClassLoader())) {
            var instance = (BiFunction<Plugin, Plugin, List<Object>>) loader.loadClass("compat.Client").getDeclaredConstructor().newInstance();
            PlugManBridge.setOn(true);
            var plugin = FakePlugins.plugin("Compat");
            var other = FakePlugins.plugin("Protected");
            var results = instance.apply(plugin, other);
            assertEquals(List.of(false, false, true, false, 1, 1, true, false, true, false), results);
            PlugManBridge.pluginDisabled(plugin);
            PlugManBridge.pluginDisabled(other);
            assertTrue(PlugManAPI.getGentleUnloads().isEmpty());
        }
    }
}
