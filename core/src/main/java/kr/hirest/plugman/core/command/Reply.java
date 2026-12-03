package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.function.Consumer;

/**
 * Answers one command. Any thread; nothing here throws. The first line that cannot be sent is logged, after that the
 * actor counts as gone and only the console gets what is meant for both.
 */
final class Reply {
    private static final Logger LOG = LoggerFactory.getLogger(Reply.class);

    private final Actor actor;
    private final boolean console;
    private final Messages messages;
    private final Consumer<Component> consoleSink;
    private boolean gone;

    /**
     * @param consoleSink prints a line to the console
     */
    Reply(Actor actor, Messages messages, Consumer<Component> consoleSink) {
        this.actor = actor;
        this.console = actor.isConsole();
        this.messages = messages;
        this.consoleSink = consoleSink;
    }

    void line(MessageKey key, Object... args) {
        send(messages.line(key, args));
    }

    void line(Reason reason) {
        send(messages.line(reason));
    }

    /**
     * Lines of a longer text, without the prefix.
     */
    void body(List<Component> lines) {
        lines.forEach(this::send);
    }

    void body(MessageKey key, Object... args) {
        send(messages.get(key, args));
    }

    /**
     * To the actor and to the console, once when the actor is the console.
     */
    void both(Component line) {
        send(line);
        if (console) return;
        try {
            consoleSink.accept(line);
        } catch (Throwable t) {
            LOG.warn("Cannot print a line to the console", t);
        }
    }

    /**
     * A command broke: the cause goes to the log, the actor gets error.internal.
     */
    void failed(Throwable t) {
        LOG.error("A command failed", t);
        line(MessageKey.ERROR_INTERNAL, text(t));
    }

    /**
     * What {@link Messages#line} does for a text that is already made.
     */
    static Component prefixed(Messages messages, Component line) {
        return Component.textOfChildren(messages.get(MessageKey.PREFIX), line);
    }

    static String text(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    void send(Component line) {
        synchronized (this) {
            if (gone) return;
        }
        try {
            actor.send(line);
        } catch (Throwable t) {
            synchronized (this) {
                if (gone) return;
                gone = true;
            }
            LOG.warn("Cannot send the answer of a command to {}; the rest goes to the console only", name(), t);
        }
    }

    private String name() {
        try {
            return actor.name();
        } catch (Throwable t) {
            return "a sender that is gone (" + text(t) + ")";
        }
    }
}
