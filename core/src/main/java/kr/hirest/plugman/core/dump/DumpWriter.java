package kr.hirest.plugman.core.dump;

import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.util.Files2;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Writes the plugin list to {@code versions.txt}, one {@code Name vVersion - Enabled} line per plugin as PlugMan 3
 * did: the enabled plugins first, then the disabled ones, each block sorted by name without regard to case. A
 * plugin that is not loaded is not listed. Any thread; the file is written on {@link Tasks#async}. A problem of any
 * kind, also a scheduler that refuses the task, fails the future and never reaches the caller.
 */
public final class DumpWriter {
    private final Path file;
    private final Tasks tasks;
    private final Object lock = new Object();

    /**
     * @param file normally {@code <data folder>/versions.txt}
     */
    public DumpWriter(Path file, Tasks tasks) {
        this.file = Objects.requireNonNull(file, "file");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
    }

    /**
     * @param plugins a snapshot; reading the live list is main thread work, so the caller takes it
     * @return the file; the future fails with the I/O exception when it cannot be written, and nothing of the old
     * file is lost then
     */
    public CompletableFuture<Path> write(List<PluginInfo> plugins) {
        var snapshot = List.copyOf(plugins);
        var done = new CompletableFuture<Path>();
        try {
            tasks.async(() -> {
                try {
                    synchronized (lock) {
                        Files2.writeUnique(file, text(snapshot));
                    }
                    done.complete(file);
                } catch (Throwable e) {
                    done.completeExceptionally(e);
                }
            });
        } catch (Throwable e) {
            done.completeExceptionally(e);
        }
        return done;
    }

    /**
     * The text of the file, {@code \n} line ends.
     */
    static String text(List<PluginInfo> plugins) {
        return block(plugins, PluginState.ENABLED, "Enabled") + block(plugins, PluginState.DISABLED, "Disabled");
    }

    private static String block(List<PluginInfo> plugins, PluginState state, String label) {
        return plugins.stream().filter(plugin -> plugin.state() == state)
            .map(plugin -> line(plugin) + " - " + label)
            .sorted(String.CASE_INSENSITIVE_ORDER)
            .map(line -> line + "\n")
            .collect(Collectors.joining());
    }

    /**
     * A colour code in front of a name (a section sign and one more character) and line breaks are taken out, so a
     * name cannot change the shape of the file.
     */
    private static String line(PluginInfo plugin) {
        var name = plugin.id().name() + " v" + plugin.version();
        return clean(name.startsWith("§") && name.length() > 2 ? name.substring(2) : name);
    }

    private static String clean(String text) {
        return text.replaceAll("[\\p{Cc}\\u2028\\u2029]", " ");
    }
}
