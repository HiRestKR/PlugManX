package kr.hirest.plugman.core.state;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * A plugin whose classes come from a loader of their own, compiled from source at test time. Hold an {@link Instance}
 * only as long as the test needs the plugin; {@link Instance#loader()} outlives it weakly.
 */
public final class PluginFixture {
    private static final String SOURCE = """
        package plug;

        import java.util.ArrayList;
        import java.util.HashMap;
        import java.util.List;
        import java.util.Map;
        import java.util.function.BiConsumer;
        import java.util.function.Function;
        import java.util.function.Supplier;
        import kr.hirest.plugman.core.state.StateVault;

        public final class Plugin implements Function<String, Object>, BiConsumer<StateVault.Writer, Object> {
            public static final class Data {
                public int n = 1;
            }

            public enum Mode { FAST, SLOW }

            @Override
            public Object apply(String what) {
                switch (what) {
                    case "data": return new Data();
                    case "enum": return Mode.FAST;
                    case "anonymous-map": return new HashMap<String, String>() {{ put("a", "b"); }};
                    case "lambda": { Supplier<String> supplier = () -> "x"; return supplier; }
                    case "nested": return List.of(Map.of("k", List.of(new Data())));
                    case "big-decimal": return new java.math.BigDecimal("1.5") { };
                    case "list-subclass": return new ArrayList<String>() { };
                    case "enum-key": return Map.of(Mode.FAST, 1);
                    case "plain": return new ArrayList<>(List.of("a", "b"));
                    default: throw new IllegalArgumentException(what);
                }
            }

            @Override
            public void accept(StateVault.Writer writer, Object value) {
                writer.put("k", value);
            }
        }
        """;

    private final Path classes;

    private PluginFixture(Path classes) {
        this.classes = classes;
    }

    /**
     * Compiles the plugin into the directory.
     */
    public static PluginFixture compile(Path directory) throws IOException, URISyntaxException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var core = Path.of(StateVault.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var source = new SimpleJavaFileObject(URI.create("string:///plug/Plugin.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return SOURCE;
            }
        };
        var options = List.of("-d", directory.toString(), "-classpath", core.toString(), "-proc:none");
        if (!compiler.getTask(null, null, diagnostics, options, null, List.of(source)).call())
            throw new IOException("the test plugin does not compile: "
                + diagnostics.getDiagnostics().stream().map(Diagnostic::toString).toList());
        return new PluginFixture(directory);
    }

    public Instance start() throws ReflectiveOperationException, IOException {
        return new Instance(classes);
    }

    public static final class Instance {
        private final URLClassLoader loader;
        private final Function<String, Object> maker;
        private final BiConsumer<StateVault.Writer, Object> saver;

        @SuppressWarnings("unchecked")
        private Instance(Path classes) throws ReflectiveOperationException, IOException {
            loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, PluginFixture.class.getClassLoader());
            var plugin = loader.loadClass("plug.Plugin").getDeclaredConstructor().newInstance();
            maker = (Function<String, Object>) plugin;
            saver = (BiConsumer<StateVault.Writer, Object>) plugin;
        }

        /**
         * An object of a class of this plugin: data, enum, anonymous-map, lambda, nested, big-decimal, list-subclass,
         * enum-key, or plain (an ArrayList of strings made by plugin code).
         */
        public Object make(String what) {
            return maker.apply(what);
        }

        /**
         * Puts the value under the key {@code k} from a method of the plugin, so that its frame is on the stack.
         */
        public void save(StateVault.Writer writer, Object value) {
            saver.accept(writer, value);
        }

        public WeakReference<ClassLoader> loader() {
            return new WeakReference<>(loader);
        }
    }
}
