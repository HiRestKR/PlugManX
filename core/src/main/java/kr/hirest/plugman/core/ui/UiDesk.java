package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.Actor;
import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.command.CommandRouter;
import kr.hirest.plugman.core.command.Viewers;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.platform.ScreenSink;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.LongFunction;

/**
 * Shows and closes screens, talks to players, and asks for their permissions. A player is looked up by UUID whenever one
 * is needed and never kept. Main thread unless said otherwise.
 */
final class UiDesk {
    private static final Logger LOG = LoggerFactory.getLogger(UiDesk.class);
    private static final String GUI = "plugman.gui";

    private final CommandEnv env;
    private final ScreenSink sink;
    private final Viewers viewers;
    private final UiSessions sessions;
    private final AtomicBoolean sweeping = new AtomicBoolean();
    private volatile boolean closed;

    UiDesk(CommandEnv env, ScreenSink sink, Viewers viewers) {
        this.env = env;
        this.sink = sink;
        this.viewers = viewers;
        sessions = new UiSessions(env.clock());
    }

    UiSessions sessions() {
        return sessions;
    }

    boolean closed() {
        return closed;
    }

    // ---- players ----

    /**
     * The player when online and allowed to see screens. Otherwise the screen is closed and the player told.
     */
    Optional<Actor> viewer(UUID player) {
        var found = viewers.find(player);
        if (found.isEmpty()) {
            sessions.remove(player);
            return found;
        }
        if (CommandRouter.may(found.get(), GUI)) return found;
        close(player);
        found.get().send(env.messages().line(MessageKey.ERROR_NO_PERMISSION));
        return Optional.empty();
    }

    /**
     * The permission of the command that does the same.
     */
    static boolean may(Actor actor, Op op, boolean all) {
        var permission = "plugman." + op.name().toLowerCase(Locale.ROOT);
        return CommandRouter.may(actor, permission) && (!all || CommandRouter.may(actor, permission + ".all"));
    }

    static boolean mayReport(Actor actor) {
        return CommandRouter.may(actor, "plugman.report");
    }

    /**
     * A chat line; nothing when the player is not online. Never throws.
     */
    void tell(UUID player, Component line) {
        try {
            viewers.find(player).ifPresent(actor -> actor.send(line));
        } catch (Throwable t) {
            LOG.warn("Cannot send a line to the player of a screen", t);
        }
    }

    // ---- screens ----

    /**
     * Shows a screen; the page and the search of the list stay.
     *
     * @param screen makes it for a serial
     * @return the serial
     */
    long show(UUID player, LongFunction<? extends Screen> screen) {
        var before = sessions.of(player);
        return show(player, screen, before.map(UiSessions.Session::page).orElse(0), before.map(UiSessions.Session::query).orElse(""));
    }

    long show(UUID player, LongFunction<? extends Screen> screen, int page, String query) {
        var made = screen.apply(sessions.next());
        if (closed) return made.serial();
        sessions.put(player, made, page, query);
        sink.show(player, made);
        sweep();
        return made.serial();
    }

    /**
     * Any thread.
     */
    void close(UUID player) {
        sessions.end(player);
        sink.close(player);
    }

    /**
     * Something broke: the screen is closed, the cause logged and the player told. Never throws.
     */
    void broken(UUID player, Throwable cause) {
        LOG.error("A screen failed", cause);
        try {
            close(player);
        } catch (Throwable t) {
            LOG.error("Cannot close a screen", t);
        }
        tell(player, env.messages().line(MessageKey.GUI_ERROR));
    }

    /**
     * Closes every screen; nothing is shown any more.
     */
    void end() {
        closed = true;
        for (var player : sessions.clear()) closeTold(player);
    }

    private void closeTold(UUID player) {
        try {
            sink.close(player);
        } catch (Throwable t) {
            LOG.error("Cannot close a screen", t);
        }
        tell(player, env.messages().line(MessageKey.GUI_CLOSED));
    }

    // ---- idle ----

    /**
     * One timer for all, at the end of the one that was not touched for the longest time.
     */
    private void sweep() {
        if (!sweeping.compareAndSet(false, true)) return;
        try {
            var wait = sessions.untilNext();
            if (wait.isEmpty()) sweeping.set(false);
            else env.platform().tasks().asyncLater(wait.get(), () -> main(this::expire));
        } catch (Throwable t) {
            sweeping.set(false);
            LOG.warn("Screens that nobody uses are not closed", t);
        }
    }

    private void expire() {
        if (closed) return;
        try {
            sessions.expire().forEach(this::closeTold);
        } finally {
            sweeping.set(false);
            sweep();
        }
    }

    // ---- threads ----

    /**
     * Runs the job on the main thread: at once when this is it, or when no task is taken any more. Any thread.
     */
    CompletableFuture<Void> main(Runnable job) {
        var done = new CompletableFuture<Void>();
        var tasks = env.platform().tasks();
        if (closed || tasks.onMain()) {
            run(job, done);
            return done;
        }
        try {
            tasks.main(() -> run(job, done));
        } catch (Throwable t) {
            LOG.debug("The server takes no task any more", t);
            run(job, done);
        }
        return done;
    }

    /**
     * Runs the job in a later task of the main thread; fails when no task is taken any more. Any thread.
     */
    CompletableFuture<Void> later(Runnable job) {
        var done = new CompletableFuture<Void>();
        try {
            env.platform().tasks().main(() -> run(job, done));
        } catch (Throwable t) {
            done.completeExceptionally(t);
        }
        return done;
    }

    private static void run(Runnable job, CompletableFuture<Void> done) {
        try {
            job.run();
            done.complete(null);
        } catch (Throwable t) {
            done.completeExceptionally(t);
        }
    }

    /**
     * Gives a value to the job on the main thread, if the player still sees what was there at {@code serial} and may. A
     * failure is answered with {@link #broken}. Any thread.
     */
    <T> CompletableFuture<Void> later(UUID player, long serial, CompletableFuture<T> value, BiConsumer<Actor, T> job) {
        var began = new AtomicBoolean();
        return value.thenCompose(made -> main(() -> {
            if (closed || !sessions.at(player, serial)) return;
            began.set(true);
            viewer(player).ifPresent(actor -> job.accept(actor, made));
        })).handle((done, error) -> error == null ? CompletableFuture.<Void>completedFuture(null) : main(() -> {
            if (!closed && (began.get() || sessions.at(player, serial))) broken(player, error);
            else LOG.warn("A screen that is gone failed", error);
        })).thenCompose(end -> end);
    }
}
