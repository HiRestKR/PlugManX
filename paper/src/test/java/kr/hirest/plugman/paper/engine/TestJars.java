package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.PluginInitializerManager;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Real plugin jars, compiled against the server on the test class path, and the server's plugin folder for them. */
final class TestJars {
    /** Set by the PluginLoader of the test plugins to the name of the thread it ran on. */
    static final String LOADER_RAN = "plugman.test.loader-ran";

    private static Map<String, byte[]> compiled;

    private TestJars() {
    }

    /** Class files of a plugin main class, a bootstrapper, a good and a failing PluginLoader. */
    static synchronized Map<String, byte[]> classes(Path work) throws IOException {
        if (compiled != null) return compiled;
        var sources = Map.of(
            "Main", "public class Main extends org.bukkit.plugin.java.JavaPlugin { }",
            "Boot", "public class Boot implements io.papermc.paper.plugin.bootstrap.PluginBootstrap {"
                + " public void bootstrap(io.papermc.paper.plugin.bootstrap.BootstrapContext c) { } }",
            "Good", "public class Good implements io.papermc.paper.plugin.loader.PluginLoader {"
                + " public void classloader(io.papermc.paper.plugin.loader.PluginClasspathBuilder b) {"
                + " System.setProperty(\"" + LOADER_RAN + "\", Thread.currentThread().getName()); } }",
            "Bad", "public class Bad implements io.papermc.paper.plugin.loader.PluginLoader {"
                + " static class Own extends RuntimeException { public String getMessage() { return \"no mirror\"; } }"
                + " public void classloader(io.papermc.paper.plugin.loader.PluginClasspathBuilder b) { throw new Own(); } }");
        var out = Files.createDirectories(work.resolve("classes"));
        var units = sources.entrySet().stream().map(e -> unit(e.getKey(), "package tp; " + e.getValue())).toList();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var options = List.of("-d", out.toString(), "-classpath", System.getProperty("java.class.path"), "-proc:none", "-nowarn");
        if (!ToolProvider.getSystemJavaCompiler().getTask(null, null, diagnostics, options, null, units).call()) {
            throw new IOException(diagnostics.getDiagnostics().toString());
        }
        var found = new LinkedHashMap<String, byte[]>();
        try (var files = Files.list(out.resolve("tp"))) {
            for (var file : files.toList()) found.put("tp/" + file.getFileName(), Files.readAllBytes(file));
        }
        return compiled = found;
    }

    /** A jar with all classes and this descriptor. */
    static Path jar(Path work, String file, String descriptor, String yml) throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        entries.put(descriptor, yml.getBytes(StandardCharsets.UTF_8));
        entries.putAll(classes(work));
        return zip(work.resolve(file), entries);
    }

    static Path zip(Path jar, Map<String, byte[]> entries) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return jar;
    }

    static String spigot(String name, String... more) {
        return "name: " + name + "\nversion: '1.0'\nmain: tp.Main\napi-version: '1.21'\n" + String.join("\n", more) + "\n";
    }

    static String paper(String name, String... more) {
        return spigot(name, more);
    }

    /** Sets the plugin folder of the server's start code, which the loader context asks for; returns the old one. */
    static Object pluginFolder(Object manager) throws ReflectiveOperationException {
        var field = PluginInitializerManager.class.getDeclaredField("impl");
        field.setAccessible(true);
        var old = field.get(null);
        field.set(null, manager);
        return old;
    }

    static Object manager(Path folder) throws ReflectiveOperationException {
        var constructor = PluginInitializerManager.class.getDeclaredConstructor(Path.class, Path.class);
        constructor.setAccessible(true);
        return constructor.newInstance(folder, null);
    }

    private static JavaFileObject unit(String name, String source) {
        return new SimpleJavaFileObject(URI.create("string:///tp/" + name + ".java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
    }
}
