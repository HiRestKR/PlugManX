package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.config.Config;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.dump.DumpWriter;
import kr.hirest.plugman.core.leak.LeakTracker;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.PluginFiles;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.report.ReportText;
import kr.hirest.plugman.core.report.Reports;
import kr.hirest.plugman.core.update.UpdateCheck;
import kr.hirest.plugman.core.wire.Launcher;
import net.kyori.adventure.text.Component;

import java.nio.file.Path;
import java.time.InstantSource;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Everything the commands are wired to.
 *
 * @param serverFolder paths are shown relative to it
 * @param resultLine   prints a PLUGMAN-RESULT line, on any thread
 * @param closed       whether PlugManX ends
 * @param console      prints a line to the console, on any thread
 */
public record CommandEnv(Platform platform, CommandProfile profile, Config config, Messages messages, PluginFiles files,
                         Launcher launcher, Reports reports, ReportText reportText, LeakTracker leaks,
                         UpdateCheck updates, DumpWriter dump, Path serverFolder, Consumer<Component> console,
                         Consumer<String> resultLine, InstantSource clock, LongSupplier nanos, BooleanSupplier closed) {
    private static final Pattern STORED_JAR = Pattern.compile("([0-9a-f]{8})[0-9a-f]{56}(?:-[0-9a-f]{8})?\\.jar");

    /**
     * The same with another profile.
     */
    public CommandEnv with(CommandProfile other) {
        return new CommandEnv(platform, other, config, messages, files, launcher, reports, reportText, leaks, updates, dump, serverFolder,
            console, resultLine, clock, nanos, closed);
    }

    /**
     * Runs the job later on the main thread. Whatever goes wrong is answered with error.internal.
     */
    void main(Reply reply, Runnable job) {
        try {
            platform.tasks().main(guarded(reply, job));
        } catch (Throwable t) {
            reply.failed(t);
        }
    }

    void async(Reply reply, Runnable job) {
        try {
            platform.tasks().async(guarded(reply, job));
        } catch (Throwable t) {
            reply.failed(t);
        }
    }

    /**
     * Gives the value of a future to the job, on the thread that completes it.
     */
    <T> void then(Reply reply, CompletableFuture<T> future, Consumer<T> job) {
        future.whenComplete((value, error) -> {
            if (error != null) reply.failed(error);
            else guarded(reply, () -> job.accept(value)).run();
        });
    }

    private static Runnable guarded(Reply reply, Runnable job) {
        return () -> {
            try {
                job.run();
            } catch (Throwable t) {
                reply.failed(t);
            }
        };
    }

    /**
     * The line of the help for a command, without colours.
     */
    Reason usage(Sub sub) {
        return Reason.of(MessageKey.ERROR_USAGE, messages.plain(sub.help(), profile.label()));
    }

    /**
     * Relative to the server folder with {@code /}; a file outside it by its name alone.
     */
    public String shown(Path file) {
        var root = serverFolder.toAbsolutePath().normalize();
        var path = file.toAbsolutePath().normalize();
        var shown = path.startsWith(root) && !path.equals(root) ? root.relativize(path) : path.getFileName();
        return shown == null ? "" : shown.toString().replace('\\', '/');
    }

    /**
     * The "file" line of a plugin.
     *
     * @param key  {@link MessageKey#INFO_JAR}, or {@link MessageKey#INFO_JAR_STORED} when the plugin runs from the jar store
     * @param text what stands for {0}
     */
    public record JarLine(MessageKey key, String text) {
    }

    /**
     * The file a plugin runs from. A stored jar ({@code jars/<sha256>.jar}, also a load copy of it in
     * {@code jars/loads/<session>/<sha256>-<8 hex>.jar}) is shown by the first 8 digits of its hash, because the path
     * holds 64 digits that mean nothing; any other file by {@link #shown}.
     */
    public JarLine jarLine(Path jar) {
        var store = platform.dataDirectory().toAbsolutePath().normalize().resolve("jars");
        var path = jar.toAbsolutePath().normalize();
        var name = path.getFileName();
        if (name != null && path.startsWith(store) && !path.equals(store)) {
            var stored = STORED_JAR.matcher(name.toString());
            if (stored.matches()) return new JarLine(MessageKey.INFO_JAR_STORED, stored.group(1) + "….jar");
        }
        return new JarLine(MessageKey.INFO_JAR, shown(jar));
    }
}
