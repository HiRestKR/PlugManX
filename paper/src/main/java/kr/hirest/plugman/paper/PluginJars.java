package kr.hirest.plugman.paper;

import java.net.URISyntaxException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Optional;

/** The jar a plugin runs from: the first address of its class loader, which both kinds of plugin loader are made with. Any thread. */
public final class PluginJars {
    private PluginJars() {
    }

    public static Optional<Path> of(Object plugin) {
        if (!(plugin.getClass().getClassLoader() instanceof URLClassLoader loader) || loader.getURLs().length == 0) return Optional.empty();
        try {
            return Optional.of(Path.of(loader.getURLs()[0].toURI()));
        } catch (URISyntaxException | RuntimeException noFile) {
            return Optional.empty();
        }
    }
}
