package kr.hirest.plugman.velocity.command;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import kr.hirest.plugman.core.command.CommandRouter;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * The command of the proxy console, {@code plugmanvelocity}. Players neither see nor run it, so it never hides a command of
 * the same name on a backend. What the console types as {@code plugman} or {@code plm} is the same command. Any thread.
 */
public final class ConsoleCommand implements SimpleCommand {
    public static final String LABEL = "plugmanvelocity";
    private static final List<String> SHORT = List.of("plugman", "plm");

    private final CommandRouter router;

    public ConsoleCommand(CommandRouter router) {
        this.router = Objects.requireNonNull(router, "router");
    }

    @Override
    public void execute(Invocation invocation) {
        if (hasPermission(invocation)) router.execute(new VelocityActor(invocation.source()), LABEL, invocation.arguments());
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        return hasPermission(invocation) ? router.suggest(new VelocityActor(invocation.source()), invocation.arguments()) : List.of();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source() instanceof ConsoleCommandSource;
    }

    /** The line to run instead when {@code line} is one of the short names; empty for every other command. */
    public static Optional<String> redirect(String line) {
        if (line == null) return Optional.empty();
        var typed = line.stripLeading();
        if (typed.startsWith("/")) typed = typed.substring(1);
        var end = typed.indexOf(' ');
        var root = end < 0 ? typed : typed.substring(0, end);
        if (!SHORT.contains(root.toLowerCase(Locale.ROOT))) return Optional.empty();
        return Optional.of(LABEL + typed.substring(root.length()));
    }
}
